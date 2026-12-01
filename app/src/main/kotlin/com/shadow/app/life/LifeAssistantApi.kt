package com.shadow.app.life

import com.shadow.life.ProductSession
import com.shadow.life.SessionRefresh
import com.shadow.life.ShadowApp
import com.shadow.life.fresh
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
