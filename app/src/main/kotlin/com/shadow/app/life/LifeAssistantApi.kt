package com.shadow.app.life

import com.shadow.life.ProductSession
import com.shadow.life.SessionRefresh
import com.shadow.life.ShadowApp
import com.shadow.life.fresh
import java.net.HttpURLConnection
import java.net.URL
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

internal class AssistantHttpError(val status: Int): IllegalStateException(when(status) {
    401,403 -> "当前生活会话没有此项助手权限。"
    404 -> "当前生活账号找不到这条助手记录。"
    409 -> "会话或资料已变化，请读取最新进度。"
    422 -> "生活服务未接受本次请求，请核对输入。"
    503 -> "生活助手运行服务暂不可用。"
    else -> "生活助手暂时无法完成请求（HTTP $status）。"
})
internal suspend fun assistantPost(app: ShadowApp,o: ProductSession,path: String,input: JSONObject,runHeader: Boolean=false) = withContext(Dispatchers.IO) {
    require(path.startsWith("/api/"))
    app.checkLifeAccount(o)
    val token=when(val s=app.sessions.fresh(o.accountId,app)) {
        is SessionRefresh.Ready -> s.value.accessToken; SessionRefresh.ReauthRequired -> error("生活账号需要重新登录。"); else -> error("暂时无法连接生活账号。")
    }
    app.checkLifeAccount(o)
    val c=URL(o.apiBase.trimEnd('/')+path).openConnection() as HttpURLConnection
    try {
        val bytes=input.toString().toByteArray()
        c.apply {
            instanceFollowRedirects=false; requestMethod="POST"; connectTimeout=12_000; readTimeout=35_000; doOutput=true
            setRequestProperty("Authorization","Bearer $token"); setRequestProperty("Content-Type","application/json; charset=utf-8");setFixedLengthStreamingMode(bytes.size)
        }
        c.outputStream.use { it.write(bytes) }
        val code=c.responseCode
        if(code !in 200..299) throw AssistantHttpError(code)
        val value=if(runHeader) JSONObject().put("id",assistantId(requireNotNull(c.getHeaderField("X-Shadow-Run-Id")) { "未收到运行编号，请从原会话核对。" }))
            else c.inputStream.use { it.readLifeJson(4*1024*1024) }
        app.checkLifeAccount(o)
        value
    } finally { c.disconnect() }
}

private val assistantStreamClient = lifeReadClient.newBuilder()
    .readTimeout(12, TimeUnit.SECONDS)
    .build()

internal fun assistantRunPages(app: ShadowApp, owner: ProductSession, runId: String, after: Int) = callbackFlow {
    val path = "/api/runs/${assistantId(runId)}/stream?after=$after&limit=100"
    val token = withContext(Dispatchers.IO) { app.lifeReadToken(owner) }
    val call = assistantStreamClient.newCall(Request.Builder().url(owner.apiBase.trimEnd('/') + path)
        .header("Accept", "text/event-stream").header("Authorization", "Bearer $token").build())
    val reader = launch(Dispatchers.IO) {
        try {
            var received = false
            call.execute().use { response ->
                app.checkLifeReadStatus(owner, path, response.code)
                requireNotNull(response.body).byteStream().readRunPages(checkActive = { ensureActive() }) { page ->
                    app.checkLifeAccount(owner)
                    received = true
                    if (trySendBlocking(page).isFailure) throw CancellationException("Run stream closed")
                }
            }
            if (!received) throw LifeConnectionUnavailable("服务端未返回运行进度。")
            close()
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            close(when (error) {
                is SSLException -> IllegalStateException("无法验证生活服务的安全连接。", error)
                is IOException -> LifeConnectionUnavailable("读取中断，请检查连接后重试。")
                else -> error
            })
        }
    }
    awaitClose {
        call.cancel()
        reader.cancel()
    }
}.buffer(1)

internal fun InputStream.readRunPages(checkActive: () -> Unit = {}, page: (JSONObject) -> Unit) {
    val reader = buffered()
    val line = ByteArrayOutputStream()
    var name: String? = null
    var id: Int? = null
    var payload: String? = null
    val maxFrameBytes = 12 * 1024 * 1024
    fun emitFrame(atEof: Boolean) {
        checkActive()
        if (name == "run.page") {
            val data = if (atEof) payload ?: return else requireNotNull(payload)
            val result: JSONObject
            val after: Int
            try {
                result = JSONObject(data)
                after = result.getInt("next_after")
            } catch (failure: JSONException) {
                if (atEof) return
                throw failure
            }
            if (atEof && id != after) return
            check(id == after) { "运行事件与续读位置不一致。" }
            page(result)
        }
        name = null
        id = null
        payload = null
    }
    fun readField(field: String) {
        when {
            field.isEmpty() -> emitFrame(atEof = false)
            field.startsWith("event:") -> name = field.substringAfter(':').trim()
            field.startsWith("id:") -> id = field.substringAfter(':').trim().toIntOrNull()
            field.startsWith("data:") -> {
                check(payload == null) { "运行事件包含重复内容。" }
                payload = field.substringAfter(':').removePrefix(" ")
            }
        }
    }
    while (true) {
        val byte = reader.read()
        if (byte == -1) break
        if (byte == 10) {
            readField(line.toString(Charsets.UTF_8.name()).removeSuffix("\r"))
            line.reset()
        } else {
            check(line.size() < maxFrameBytes) { "运行事件超出读取范围。" }
            line.write(byte)
        }
    }
    if (line.size() > 0) readField(line.toString(Charsets.UTF_8.name()).removeSuffix("\r"))
    emitFrame(atEof = true)
}
