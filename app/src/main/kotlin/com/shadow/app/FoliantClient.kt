package com.shadow.app

import android.content.Context
import androidx.core.net.toUri
import com.shadow.auth.OidcConnections
import com.shadow.bot.ApiFailure
import com.shadow.bot.NativeLoginConfig
import com.shadow.life.BuildConfig
import com.shadow.life.ProductSession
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
    private const val file = "foliant-session"
    private val mutex = Mutex()
    private var sharedGrant: Pair<Triple<String, String, Long>, FoliantGrant>? = null
    private var observedAccount: Triple<String, String, Long>? = null
    val base get() = BuildConfig.FOLIANT_API_BASE.trimEnd('/')
    val useSharedAccount get() = base.isNotBlank() && shadowAccountConfigured
    val configured get() = useSharedAccount || legacyConfigured
    private val legacyConfigured get() = base.isNotBlank() && BuildConfig.SHADOW_OIDC_ISSUER.isNotBlank() &&
        BuildConfig.FOLIANT_OIDC_RESOURCE.isNotBlank() && BuildConfig.FOLIANT_OIDC_CLIENT_ID.isNotBlank()
    private val binding get() = listOf(base, BuildConfig.SHADOW_OIDC_ISSUER, BuildConfig.FOLIANT_OIDC_RESOURCE,
        BuildConfig.FOLIANT_OIDC_CLIENT_ID).joinToString("\n")

    private fun grant(store: SecureStateStore) = store.readPrivate(file)?.let(::JSONObject)
        ?.takeIf { legacyConfigured && it.optString("binding") == binding && it.has("auth") }

    fun identity(store: SecureStateStore): String? = grant(store)?.getString("sub")

    suspend fun activeGrant(context: Context): FoliantGrant? = withContext(Dispatchers.IO) {
        if (!useSharedAccount) return@withContext grant(SecureStateStore(context))?.let {
            FoliantGrant(it.getString("generation"), it.getString("ledger"))
        }
        val owner = context.shadowAccount() ?: return@withContext null
        val account = Triple(owner.accountId, owner.subjectId, owner.generation)
        mutex.withLock {
            owner.requireCurrent(context)
            sharedGrant?.takeIf { it.first == account }?.second ?: run {
                val me = get("me", owner.shadowAccessToken(context), root = sharedRoot(owner))
                owner.requireCurrent(context)
                check(me.getString("issuer") == owner.issuer && me.getString("sub") == owner.oidcSub &&
                    me.getString("client_id") == BuildConfig.SHADOW_OIDC_CLIENT_ID && me.getString("ledger") == "primary")
                val ledger = me.getString("source_scope")
                require(ledger.matches(Regex("[a-f0-9]{64}")))
                FoliantGrant(UUID.randomUUID().toString(), ledger).also { sharedGrant = account to it }
            }
        }
    }

    private fun sharedRoot(owner: ProductSession) = owner.shadowApiOrigin() + "/api/life/foliant/v1"

    fun observeShadowAccount(owner: ProductSession?) {
        if (!useSharedAccount) return
        val observed = owner?.let { Triple(it.accountId, it.subjectId, it.generation) }
        if (observed != observedAccount) {
            observedAccount = observed
            changes.value++
        }
    }

    suspend fun logout(store: SecureStateStore) = withContext(Dispatchers.IO) {
        mutex.withLock { sharedGrant = null; store.writePrivate(file, "{}"); changes.value++; store.writePrivate("foliant-login", "{}") }
    }

    suspend fun config(): NativeLoginConfig {
        check(legacyConfigured) { "此版本尚未配置投资服务。" }
        return validateConfig(get("config"), base, BuildConfig.SHADOW_OIDC_ISSUER,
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

    suspend fun admit(store: SecureStateStore, token: String, auth: String, attempt: String) = withContext(Dispatchers.IO) {
        val me = get("me", token)
        check(me.getString("issuer") == BuildConfig.SHADOW_OIDC_ISSUER && me.getString("client_id") == BuildConfig.FOLIANT_OIDC_CLIENT_ID &&
            me.getString("ledger") == "primary" && me.getString("sub").isNotBlank())
        val ledger = me.getString("source_scope")
        require(ledger.matches(Regex("[a-f0-9]{64}")))
        mutex.withLock {
            check(store.readPrivate("foliant-login")?.let(::JSONObject)?.optString("id") == attempt)
            store.writePrivate(file, JSONObject().put("binding", binding).put("generation", UUID.randomUUID().toString())
                .put("sub", me.getString("sub")).put("ledger", ledger).put("auth", auth).toString())
            changes.value++
        }
    }

    suspend fun read(context: Context, path: String, generation: String, query: String = ""): JSONObject = withContext(Dispatchers.IO) {
        if (useSharedAccount) {
            val owner = context.shadowAccount() ?: throw ApiFailure(401, "请登录 Shadow 后查看投资账本。")
            val current = activeGrant(context)?.takeIf { it.generation == generation }
                ?: throw ApiFailure(401, "Shadow 登录已切换，请重新打开投资账本。")
            try {
                return@withContext get(path, owner.shadowAccessToken(context), query, current.ledger, sharedRoot(owner)).also {
                    owner.requireCurrent(context)
                }
            } catch (error: ApiFailure) {
                if (error.status in setOf(401, 403)) mutex.withLock {
                    if (sharedGrant?.second == current) sharedGrant = null
                }
                throw error
            }
        }
        val store = SecureStateStore(context)
        try {
            val (bearer, ledger) = mutex.withLock {
                val saved = grant(store)?.takeIf { it.getString("generation") == generation } ?: throw ApiFailure(401, "请重新授权投资读取。")
                val fresh = freshTokens(context, saved.getString("auth"))
                if (fresh.authState != saved.getString("auth")) store.writePrivate(file, saved.put("auth", fresh.authState).toString())
                fresh.token to saved.getString("ledger")
            }
            get(path, bearer, query, ledger).also {
                if (grant(store)?.getString("generation") != generation) throw ApiFailure(401, "投资账号已切换。")
            }
        } catch (denied: ApiFailure) {
            if (denied.status == 401 || denied.status == 403) mutex.withLock {
                if (grant(store)?.getString("generation") == generation) {
                    store.writePrivate(file, "{}")
                    changes.value++
                }
            }
            throw denied
        }
    }

    private suspend fun get(path: String, bearer: String? = null, query: String = "", ledger: String? = null,
        root: String = "$base/api/mobile/v1"): JSONObject = withContext(Dispatchers.IO) {
        val uri = URI(root)
        require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null && uri.query == null && uri.fragment == null)
        require(path in setOf("config", "me", "portfolio", "trades", "snapshots", "funds", "fund-plans", "intraday", "market-briefing") ||
            path.matches(Regex("funds/[0-9]{6}/history|trades/[1-9][0-9]{0,18}|trades[?]cursor=v1[.]-?[0-9]{1,18}[.][1-9][0-9]{0,18}")))
        require(query.length <= 120 && (query.isEmpty() || path.substringBefore('?') == "trades"))
        val address = "$root/$path".toUri().buildUpon().apply { if (query.isNotBlank()) appendQueryParameter("q", query.trim()) }.build()
        val connection = OidcConnections.openConnection(address)
        try {
            connection.setRequestProperty("Accept", "application/json")
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            val status = connection.responseCode
            if (status != 200) throw ApiFailure(status, when (status) {
                401 -> if (useSharedAccount) "Shadow 登录未通过验证，请从账号页重新登录。" else "投资授权已过期，请重新登录。"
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
