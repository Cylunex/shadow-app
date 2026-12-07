package com.shadow.app.life

import com.shadow.life.ProductSession
import com.shadow.life.SessionRefresh
import com.shadow.life.ShadowApp
import com.shadow.life.fresh
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun ShadowApp.checkLifeAccount(expected: ProductSession) {
    val active = sessions.active()
    check(active?.accountId == expected.accountId && active.subjectId == expected.subjectId &&
        active.apiBase == expected.apiBase && sessions.isCurrent(expected.generation, expected.accountId)) {
        "生活账号已切换，请重新打开。"
    }
}

internal class LifeConnectionUnavailable(message: String) : IllegalStateException(message)

internal class LifeHttpFailure(val status:Int, message:String):IllegalStateException(message)

internal suspend fun ShadowApp.lifeReadToken(session: ProductSession): String {
    checkLifeAccount(session)
    val fresh = when (val result = sessions.fresh(session.accountId, this)) {
        is SessionRefresh.Ready -> result.value
        SessionRefresh.Retryable -> throw LifeConnectionUnavailable("暂时无法连接生活服务，请稍后重试。")
        SessionRefresh.ReauthRequired -> {
            invalidateBrowseCache(session)
            error("生活账号需要重新登录。")
        }
    }
    checkLifeAccount(session)
    return fresh.accessToken
}

internal fun ShadowApp.checkLifeReadStatus(session: ProductSession, path: String, code: Int) {
    if (code == 401 || code == 403) invalidateBrowseCache(session)
    if (code == 404 || code == 410) readCache.forget(session, path)
    when (code) {
        in 200..299 -> Unit
        401 -> error("生活会话已失效，请重新登录。")
        403 -> throw LifeHttpFailure(code, "当前生活账号无权查看这条记录。")
        404 -> throw LifeHttpFailure(code, "这条生活记录已不存在。")
        408, 429, in 500..599 -> throw LifeHttpFailure(code, "生活服务暂时无法提供记录（HTTP $code）。")
        else -> error("生活服务暂时无法提供记录（HTTP $code）。")
    }
}

internal suspend fun <T> readLifeApi(
    app: ShadowApp, session: ProductSession, path: String, body: JSONObject? = null,
    onHeaders: ((length: Long, etag: String?) -> Unit)? = null, readTimeoutMillis: Int = 30_000,
    read: (InputStream) -> T
): T = withContext(Dispatchers.IO) {
    require(path.startsWith("/api/"))
    val token = app.lifeReadToken(session)
    val connection = URL(session.apiBase.trimEnd('/') + path).openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10_000
        connection.readTimeout = readTimeoutMillis
        connection.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        app.checkLifeReadStatus(session, path, connection.responseCode)
        onHeaders?.invoke(connection.contentLengthLong, connection.getHeaderField("ETag"))
        connection.inputStream.use(read).also { app.checkLifeAccount(session) }
    } catch (failure: javax.net.ssl.SSLException) {
        throw IllegalStateException("无法验证生活服务的安全连接。", failure)
    } catch (_: IOException) {
        throw LifeConnectionUnavailable("读取中断，请检查连接后重试。")
    } finally {
        connection.disconnect()
    }
}

internal fun InputStream.readLifeJson(maxBytes: Int = 4 * 1024 * 1024): JSONObject {
    val data = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(count <= maxBytes - data.size()) { "生活记录超出读取范围。" }
        data.write(buffer, 0, count)
    }
    return JSONObject(data.toString(Charsets.UTF_8.name()))
}
