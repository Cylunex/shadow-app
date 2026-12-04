package com.shadow.app

import android.content.Context
import androidx.core.net.toUri
import com.shadow.auth.OidcConnections
import com.shadow.bot.ApiFailure
import com.shadow.bot.NativeLoginConfig
import com.shadow.life.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.util.UUID

internal data class FoliantGrant(val generation: String, val ledger: String)

internal object FoliantClient {
    private val changes = MutableStateFlow(0L)
    val identityChanges = changes.asStateFlow()
    const val redirect = "com.shadow.app:/foliant/oauth2redirect"
    const val scope = "openid profile offline_access portfolio.read"
    private const val captureScope = "portfolio.trade.import"
    const val tradeScope = "$scope $captureScope"
    private const val file = "foliant-session"
    private val mutex = Mutex()
    val base get() = BuildConfig.FOLIANT_API_BASE.trimEnd('/')
    val configured get() = base.isNotBlank() && BuildConfig.SHADOW_OIDC_ISSUER.isNotBlank() &&
        BuildConfig.FOLIANT_OIDC_RESOURCE.isNotBlank() && BuildConfig.FOLIANT_OIDC_CLIENT_ID.isNotBlank()
    private val binding get() = listOf(base, BuildConfig.SHADOW_OIDC_ISSUER, BuildConfig.FOLIANT_OIDC_RESOURCE,
        BuildConfig.FOLIANT_OIDC_CLIENT_ID).joinToString("\n")

    private fun grant(store: SecureStateStore) = store.readPrivate(file)?.let(::JSONObject)
        ?.takeIf { configured && it.optString("binding") == binding && it.has("auth") }

    fun identity(store: SecureStateStore): String? = grant(store)?.getString("sub")

    fun ledgerScope(store: SecureStateStore): String? = grant(store)?.optString("ledger")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }

    fun activeGrant(store: SecureStateStore) = grant(store)?.let { FoliantGrant(it.getString("generation"), it.getString("ledger")) }

    fun captureGrant(store: SecureStateStore, issuer: String, subject: String) = grant(store)
        ?.takeIf { issuer == BuildConfig.SHADOW_OIDC_ISSUER && subject.isNotBlank() &&
            subject == it.getString("sub") && it.optBoolean("capture_trade_import") }
        ?.let { FoliantGrant(it.getString("generation"), it.getString("ledger")) }

    suspend fun logout(store: SecureStateStore) = withContext(Dispatchers.IO) {
        mutex.withLock { store.writePrivate(file, "{}"); changes.value++; store.writePrivate("foliant-login", "{}") }
    }

    suspend fun config(forTradeImport: Boolean = false): NativeLoginConfig {
        check(configured) { "此版本尚未配置投资服务。" }
        val config = request("config")
        if (forTradeImport && config.optString("capture_trade_scope") != captureScope)
            throw ApiFailure(404, "当前 Foliant 服务尚未开放成交导入。")
        return validateConfig(config, base, BuildConfig.SHADOW_OIDC_ISSUER,
            BuildConfig.FOLIANT_OIDC_CLIENT_ID, BuildConfig.FOLIANT_OIDC_RESOURCE)
    }

    internal fun validateConfig(value: JSONObject, api: String, issuer: String, client: String, resource: String): NativeLoginConfig {
        check(value.getString("issuer") == issuer && value.getString("client_id") == client &&
            value.getString("resource") == resource && value.getString("redirect_uri") == redirect &&
            value.getString("scope").split(" ").filter(String::isNotBlank).toSet() == scope.split(" ").toSet()) {
            "投资服务登录配置不匹配。"
        }
        return NativeLoginConfig(api, issuer, client, resource)
    }

    suspend fun admit(store: SecureStateStore, token: String, auth: String, attempt: String,
                      requireTradeImport: Boolean = false) = withContext(Dispatchers.IO) {
        val me = request("me", token)
        check(me.getString("issuer") == BuildConfig.SHADOW_OIDC_ISSUER && me.getString("client_id") == BuildConfig.FOLIANT_OIDC_CLIENT_ID &&
            me.getString("ledger") == "primary" && me.getString("sub").isNotBlank())
        val ledger = me.getString("source_scope")
        require(ledger.matches(Regex("[a-f0-9]{64}")))
        if (requireTradeImport && !me.optBoolean("capture_trade_import"))
            throw ApiFailure(403, "此账号未取得 Foliant 成交录入权限。")
        mutex.withLock {
            check(store.readPrivate("foliant-login")?.let(::JSONObject)?.optString("id") == attempt)
            store.writePrivate(file, JSONObject().put("binding", binding).put("generation", UUID.randomUUID().toString())
                .put("sub", me.getString("sub")).put("ledger", ledger).put("auth", auth)
                .put("capture_trade_import", me.optBoolean("capture_trade_import")).toString())
            changes.value++
        }
    }

    suspend fun read(context: Context, path: String, generation: String, query: String = ""): JSONObject =
        authenticatedRequest(context, generation) { bearer, ledger -> request(path, bearer, query, ledger) }

    suspend fun importCapturedTrades(context: Context, issuer: String, subject: String, active: FoliantGrant,
                                     key: String, body: JSONObject): JSONObject =
        authenticatedRequest(context, active.generation, revokeOnForbidden = false) { bearer, ledger ->
            check(captureGrant(SecureStateStore(context), issuer, subject) == active && ledger == active.ledger) {
                "生活账号和投资账本的授权已变化。"
            }
            request("trades/capture", bearer, ledger = ledger, importKey = key, body = body)
        }

    private suspend fun authenticatedRequest(context: Context, generation: String, revokeOnForbidden: Boolean = true,
                                             call: suspend (String, String) -> JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val store = SecureStateStore(context)
        try {
            val (bearer, ledger) = mutex.withLock {
                val saved = grant(store)?.takeIf { it.getString("generation") == generation } ?: throw ApiFailure(401, "请重新授权投资读取。")
                val fresh = freshTokens(context, saved.getString("auth"))
                if (fresh.authState != saved.getString("auth")) store.writePrivate(file, saved.put("auth", fresh.authState).toString())
                fresh.token to saved.getString("ledger")
            }
            call(bearer, ledger).also {
                if (grant(store)?.getString("generation") != generation) throw ApiFailure(401, "投资账号已切换。")
            }
        } catch (denied: ApiFailure) {
            if (denied.status == 401 || (denied.status == 403 && revokeOnForbidden)) mutex.withLock {
                if (grant(store)?.getString("generation") == generation) {
                    store.writePrivate(file, "{}")
                    changes.value++
                }
            }
            throw denied
        }
    }

    fun generation(store: SecureStateStore) = grant(store)?.getString("generation")

    private suspend fun request(path: String, bearer: String? = null, query: String = "", ledger: String? = null,
                                importKey: String? = null, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val root = URI(base)
        require(root.scheme == "https" && root.host != null && root.rawUserInfo == null && root.query == null && root.fragment == null)
        if (body != null) {
            require(path == "trades/capture" && bearer != null && ledger != null && importKey?.matches(Regex("ths_[a-f0-9]{64}")) == true)
        } else {
            require(path in setOf("config", "me", "portfolio", "trades", "snapshots", "funds", "fund-plans", "intraday", "market-briefing") ||
                path.matches(Regex("funds/[0-9]{6}/history|trades/[1-9][0-9]{0,18}|trades[?]cursor=v1[.]-?[0-9]{1,18}[.][1-9][0-9]{0,18}")))
        }
        require(query.length <= 120 && (query.isEmpty() || path.substringBefore('?') == "trades"))
        val address = "$base/api/mobile/v1/$path".toUri().buildUpon().apply { if (query.isNotBlank()) appendQueryParameter("q", query.trim()) }.build()
        val connection = OidcConnections.openConnection(address)
        try {
            connection.setRequestProperty("Accept", "application/json")
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                val encoded = body.toString().toByteArray(Charsets.UTF_8)
                require(encoded.size <= 96_000)
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("X-Foliant-Source", ledger)
                connection.setRequestProperty("Idempotency-Key", importKey)
                connection.setFixedLengthStreamingMode(encoded.size)
                connection.outputStream.use { it.write(encoded) }
            }
            val status = connection.responseCode
            if (body != null && status != 200) {
                val detail = if (status in setOf(409, 422)) runCatching {
                    connection.errorStream?.use { stream ->
                        val bytes = ByteArray(4096)
                        var size = 0
                        while (size < bytes.size) {
                            val read = stream.read(bytes, size, bytes.size - size)
                            if (read <= 0) break
                            size += read
                        }
                        JSONObject(String(bytes, 0, size, Charsets.UTF_8)).optString("detail").take(200)
                    }
                }.getOrNull() else null
                throw ApiFailure(status, when (status) {
                    401, 403 -> "成交授权不可用，请重新授权 Foliant。"
                    404 -> "当前 Foliant 服务尚未开放成交导入。"
                    409, 422 -> detail?.takeIf { it.isNotBlank() && !it.startsWith("[") } ?: "请核对采集的成交，再重试录入。"
                    else -> "暂未确认 Foliant 入账，可以重试。"
                })
            }
            if (status != 200) throw ApiFailure(status, when (status) {
                401 -> "投资授权已过期，请重新登录。"
                403 -> "此身份未获本人账本读取权限。"
                404 -> if (path.startsWith("trades/")) "找不到这笔投资记录。" else "当前投资服务尚未提供这一页。"
                else -> "暂时无法读取投资服务。"
            })
            if (ledger != null && connection.getHeaderField("X-Foliant-Source") != ledger)
                throw ApiFailure(403, "账本绑定已变化，请重新授权。")
            val bytes = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(bytes.size() + n <= 2_000_000)
                    bytes.write(buffer, 0, n)
                }
            }
            JSONObject(bytes.toString("UTF-8"))
        } finally { connection.disconnect() }
    }
}
