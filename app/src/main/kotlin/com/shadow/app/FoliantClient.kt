package com.shadow.app

import android.content.Context
import androidx.core.net.toUri
import com.shadow.auth.OidcConnections
import com.shadow.bot.ApiFailure
import com.shadow.bot.NativeLoginConfig
import com.shadow.life.BuildConfig
import com.shadow.life.ProductSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.InputStream
import java.net.URI
import java.time.LocalDate
import java.util.UUID

internal data class FoliantGrant(val generation: String, val ledger: String, val mobileViews: Set<String>? = null)

internal const val FOLIANT_TRADE_FILTERS = "trade-filters"
internal val foliantTradeCursor = Regex("v1[.]-?[0-9]{1,18}[.][1-9][0-9]{0,18}")

internal fun foliantTradePagePath(cursor: String?, start: LocalDate?, end: LocalDate?, direction: String?): String {
    val params = listOfNotNull(
        cursor?.let { "cursor=$it" }, start?.let { "start_on=$it" },
        end?.let { "end_on=$it" }, direction?.let { "direction=$it" },
    )
    return if (params.isEmpty()) "trades" else params.joinToString("&", prefix = "trades?")
}

internal fun validFoliantTradePagePath(path: String): Boolean {
    if (path == "trades") return true
    if (!path.startsWith("trades?")) return false
    val seen = mutableSetOf<String>()
    return path.substringAfter('?').split('&').all { parameter ->
        val name = parameter.substringBefore('=')
        val value = parameter.substringAfter('=', "")
        seen.add(name) && when (name) {
            "cursor" -> foliantTradeCursor.matches(value)
            "start_on", "end_on" -> value.length == 10 && runCatching { LocalDate.parse(value) }.isSuccess
            "direction" -> value == "buy" || value == "sell"
            else -> false
        }
    }
}

internal fun JSONObject.foliantMobileViews(): Set<String> = optJSONArray("mobile_views")?.let { views ->
    (0 until views.length()).mapNotNull { views.opt(it) as? String }.toSet()
}.orEmpty()

internal object FoliantClient {
    private val changes = MutableStateFlow(0L)
    val identityChanges = changes.asStateFlow()
    private val ledgerChanges = MutableStateFlow(0)
    val ledgerRevision = ledgerChanges.asStateFlow()
    fun ledgerChanged() { ledgerChanges.update { it + 1 } }
    const val redirect = "com.shadow.app:/foliant/oauth2redirect"
    const val scope = "openid profile offline_access portfolio.read"
    private const val occurrenceScope = "portfolio.fund.occurrence.write"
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
        if (!useSharedAccount) return@withContext legacyGrant(context)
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
                FoliantGrant(UUID.randomUUID().toString(), ledger, me.foliantMobileViews()).also { sharedGrant = account to it }
            }
        }
    }

    private suspend fun legacyGrant(context: Context): FoliantGrant? {
        val store = SecureStateStore(context)
        val saved = grant(store) ?: return null
        val generation = saved.getString("generation")
        val ledger = saved.getString("ledger")
        if (saved.has("mobile_views")) return FoliantGrant(generation, ledger, saved.foliantMobileViews())
        val views = try {
            withGrant(context, generation, clearOnForbidden = false) { token, _, root ->
                get("me", token, root)
            }.also { me ->
                check(me.optString("source_scope") == ledger && me.optString("sub") == saved.getString("sub"))
            }.foliantMobileViews()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return grant(store)?.takeIf { it.getString("generation") == generation }?.let { FoliantGrant(generation, ledger) }
        }
        return mutex.withLock {
            val current = grant(store)?.takeIf { it.getString("generation") == generation } ?: return@withLock null
            store.writePrivate(file, current.put("mobile_views", JSONArray(views.toList())).toString())
            FoliantGrant(generation, ledger, views)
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
        val fundScope = value.folioText("fund_occurrence_scope")
        check(fundScope == null || fundScope == occurrenceScope) { "定投授权配置不匹配。" }
        return NativeLoginConfig(api, issuer, client, resource, fundScope?.let { "$scope $it" })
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
                .put("sub", me.getString("sub")).put("ledger", ledger).put("auth", auth)
                .put("mobile_views", JSONArray(me.foliantMobileViews().toList())).toString())
            changes.value++
        }
    }

    suspend fun read(context: Context, path: String, generation: String, query: String = ""): JSONObject =
        withGrant(context, generation, clearOnForbidden = path != COMBINED_ASSET_PATH) { bearer, ledger, root -> request(path, bearer, query, ledger, root) }

    suspend fun resolveOccurrence(context: Context, generation: String, decision: FundOccurrenceDecision): JSONObject =
        withGrant(context, generation, clearOnForbidden = false) { bearer, ledger, root ->
            request("fund-occurrences/${decision.occurrenceId}/action", bearer, ledger = ledger, root = root,
                body = decision.body, requestKey = decision.requestKey)
        }.also { ledgerChanged() }

    private suspend fun withGrant(context: Context, generation: String, clearOnForbidden: Boolean,
        send: suspend (String, String, String) -> JSONObject): JSONObject = withContext(Dispatchers.IO) {
        if (useSharedAccount) {
            val owner = context.shadowAccount() ?: throw ApiFailure(401, "请登录 Shadow 后查看投资账本。")
            val current = activeGrant(context)?.takeIf { it.generation == generation }
                ?: throw ApiFailure(401, "Shadow 登录已切换，请重新打开投资账本。")
            try {
                return@withContext send(owner.shadowAccessToken(context), current.ledger, sharedRoot(owner)).also {
                    owner.requireCurrent(context)
                }
            } catch (error: ApiFailure) {
                if (error.status == 401 || clearOnForbidden && error.status == 403) mutex.withLock {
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
            send(bearer, ledger, "$base/api/mobile/v1").also {
                if (grant(store)?.getString("generation") != generation) throw ApiFailure(401, "投资账号已切换。")
            }
        } catch (denied: ApiFailure) {
            if (denied.status == 401 || clearOnForbidden && denied.status == 403) mutex.withLock {
                if (grant(store)?.getString("generation") == generation) {
                    store.writePrivate(file, "{}")
                    changes.value++
                }
            }
            throw denied
        }
    }

    private suspend fun get(path: String, bearer: String? = null, root: String = "$base/api/mobile/v1"): JSONObject =
        request(path, bearer, root = root)

    private suspend fun request(path: String, bearer: String?, query: String = "", ledger: String? = null, root: String,
        body: JSONObject? = null, requestKey: String? = null): JSONObject = withContext(Dispatchers.IO) {
        val uri = URI(root)
        require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null && uri.query == null && uri.fragment == null)
        if (body == null) {
            require(path in setOf("config", "me", "portfolio", "portfolio/combined", "snapshots", "funds", "fund-plans", "intraday", "market-briefing") ||
                validFoliantTradePagePath(path) || validDatedHistoryPath(path) || validFoliantResearchPath(path) || path.matches(Regex("funds/[0-9]{6}/history|trades/[1-9][0-9]{0,18}")))
        } else {
            require(path.matches(Regex("fund-occurrences/[a-f0-9]{64}/action")) && bearer != null && ledger != null &&
                requestKey?.matches(Regex("dca_[a-f0-9]{32}")) == true)
        }
        require(query.length <= 120 && (query.isEmpty() || path.substringBefore('?') == "trades"))
        val address = "$root/$path".toUri().buildUpon().apply { if (query.isNotBlank()) appendQueryParameter("q", query.trim()) }.build()
        val connection = OidcConnections.openConnection(address)
        try {
            connection.setRequestProperty("Accept", "application/json")
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                require(bytes.size <= 4096)
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("X-Foliant-Source", ledger)
                connection.setRequestProperty("Idempotency-Key", requestKey)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val sourceMatches = ledger == null || connection.getHeaderField("X-Foliant-Source") == ledger
            if (status != 200) {
                val detail = if (body != null && sourceMatches && status in setOf(404, 409, 422)) runCatching {
                    connection.errorStream?.use { input ->
                        input.readFoliantJson(2048).folioText("detail")
                    }
                }.getOrNull() else null
                throw ApiFailure(status, detail ?: when (status) {
                    401 -> if (useSharedAccount) "Shadow 登录未通过验证，请从账号页重新登录。" else "投资授权已过期，请重新登录。"
                    403 -> if (body != null) "当前投资授权不允许处理定投期次。" else "此身份未获本人账本读取权限。"
                    404 -> if (path.startsWith("trades/")) "找不到这笔投资记录。" else "当前投资服务尚未提供这一页。"
                    409 -> "这期定投已变化，请刷新后核对。"
                    422 -> if (validFoliantResearchPath(path)) "请核对复盘范围或选择本周及更早的日期。"
                        else "请核对成交金额、净值、份额和日期。"
                    else -> if (body == null) "暂时无法读取投资服务。" else "暂时无法确认处理结果，请刷新后核对这期定投。"
                })
            }
            if (!sourceMatches) throw ApiFailure(if (body == null) 403 else 401, "账本绑定已变化，请重新授权。")
            connection.inputStream.use { it.readFoliantJson(2_000_000) }
        } finally { connection.disconnect() }
    }
}

private fun InputStream.readFoliantJson(limit: Int): JSONObject {
    val bytes = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(minOf(8192, limit))
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(bytes.size() + count <= limit)
        bytes.write(buffer, 0, count)
    }
    return JSONObject(bytes.toString("UTF-8"))
}
