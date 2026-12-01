package com.shadow.app.life

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.shadow.life.ProductSession
import com.shadow.life.SessionRefresh
import com.shadow.life.ShadowApp
import com.shadow.life.fresh
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val IMPORT_MAX_BYTES = 20 * 1024 * 1024
internal fun importFileName(context: Context, uri: Uri): String {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请使用系统文件选择器选择账单。" }
    val name = context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    return requireNotNull(name?.substringAfterLast('/')?.takeIf { it.isNotBlank() && it.length <= 200 }) { "文件名无效，请重新选择。" }
}
internal fun importBytes(input: InputStream, limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val b = ByteArray(32 * 1024)
    while (true) {
        val n = input.read(b)
        if (n < 0) break
        require(n <= limit - out.size()) { "文件超过当前导入方式的大小限制。" }
        out.write(b,0,n)
    }
    require(out.size() > 0) { "所选文件为空。" }
    return out.toByteArray()
}
internal fun importTextContent(bytes: ByteArray): String {
    val utf16 = if (bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) Charsets.UTF_16LE
        else if (bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) Charsets.UTF_16BE else null
    val text = (utf16?.let(::listOf) ?: listOf(Charsets.UTF_8,Charset.forName("GB18030"))).firstNotNullOfOrNull { charset ->
        runCatching { charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF") }.getOrNull()
    }
    require(text != null && '\u0000' !in text && text.isNotBlank() && text.length <= 900_000) { "逐笔核对支持最多 90 万字的 CSV、JSON 或 Markdown 文本。其他文件请使用原件导入。" }
    return text
}
internal fun importHash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
internal fun importAssetVersion(json: JSONObject, sha: String, size: Int, mime: String = "application/octet-stream"): String {
    require(json.getString("protocol") == "shadow.asset" && json.getString("media_type") == mime &&
        json.getString("sha256") == sha && json.getLong("bytes") == size.toLong()) { "账单上传回执与本地原件不符，请重试。" }
    importId(json.getString("asset_id"))
    return importId(json.getString("asset_version_id"))
}
internal suspend fun uploadImportAsset(app: ShadowApp, owner: ProductSession, bytes: ByteArray, sha: String, mime: String = "application/octet-stream"): String = withContext(Dispatchers.IO) {
    app.checkLifeAccount(owner)
    val token = when (val result = app.sessions.fresh(owner.accountId,app)) {
        is SessionRefresh.Ready -> result.value.accessToken
        SessionRefresh.Retryable -> error("暂时无法连接生活服务，请稍后重新上传。")
        SessionRefresh.ReauthRequired -> error("生活账号需要重新登录。")
    }
    app.checkLifeAccount(owner)
    val connection = URL(owner.apiBase.trimEnd('/') + "/api/assets").openConnection() as HttpURLConnection
    try {
        connection.apply {
            instanceFollowRedirects = false
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 90_000
            doOutput = true
            setRequestProperty("Authorization","Bearer $token")
            setRequestProperty("Content-Type",mime)
            setFixedLengthStreamingMode(bytes.size)
        }
        connection.outputStream.use { it.write(bytes) }
        val code = connection.responseCode
        check(code in 200..299) { when (code) {
            401,403 -> "当前生活账号没有上传原件的权限，请检查登录和权限。"
            413 -> "服务端无法接收这么大的账单。"
            else -> "原件上传未完成（HTTP $code），可以重试。"
        } }
        val version = connection.inputStream.use { importAssetVersion(it.readLifeJson(64_000),sha,bytes.size,mime) }
        app.checkLifeAccount(owner)
        version
    } finally { connection.disconnect() }
}
