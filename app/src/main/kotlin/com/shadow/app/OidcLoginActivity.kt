package com.shadow.app

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.shadow.auth.OidcConnections
import com.shadow.auth.strictAuthConfiguration
import com.shadow.bot.*
import kotlinx.coroutines.*
import net.openid.appauth.*
import java.util.UUID
import org.json.JSONObject

/** This Activity saves only an attempt ID; AppAuth owns its transient browser/PKCE state. */
class OidcLoginActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var service: AuthorizationService
    private lateinit var store: SecureStateStore
    private var message by mutableStateOf("正在打开统一登录…")
    private var loginFailed by mutableStateOf(false)
    private val foliant get() = intent.getBooleanExtra("foliant", false)
    private val domain get() = if (foliant) "foliant" else "losna"
    private val attemptFile get() = if (foliant) "foliant-login" else "oidc-login"
    private var attemptId = ""
    private val authorization = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        handleLoginResult(it.data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyShadowTheme()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        store = SecureStateStore(this); service = AuthorizationService(this, strictAuthConfiguration())
        setContent {
            BotTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(20.dp), contentAlignment = Alignment.Center) {
                        Column(Modifier.widthIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                            ShadowCard {
                                val mark = if (foliant) Mark.Investment else Mark.Assistant
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (loginFailed) MarkTile(mark) else BusyMark(mark, 36.dp)
                                    Text("统一登录", style = MaterialTheme.typography.titleLarge)
                                }
                                Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    color = if (loginFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (loginFailed) Button(onClick = ::beginLogin) { Text("重试") }
                                    FilledTonalButton(onClick = { cancelAttempt(); finish() }) { Text("返回") }
                                }
                            }
                        }
                    }
                }
            }
        }
        attemptId = savedInstanceState?.getString("attempt").orEmpty()
        if (savedInstanceState != null) {
            if (pending() == null) failed("登录已中断，请返回重新登录。")
            else message = "请在浏览器完成登录，完成后会自动返回。"
            return
        }
        beginLogin()
    }

    private fun beginLogin() {
        val nextAttempt = UUID.randomUUID().toString()
        if (!com.shadow.auth.BrowserLogin.begin(this, domain, nextAttempt)) {
            loginFailed = true
            message = "请先完成或取消正在进行的统一登录。"
            return
        }
        attemptId = nextAttempt
        loginFailed = false
        message = "正在打开统一登录…"
        scope.launch {
            try {
                val config = if (foliant) FoliantClient.config() else {
                    val base = HttpProductApi.normalizeBase(requireNotNull(intent.getStringExtra("base")))
                    val current = store.read()
                    require(current.pending.isEmpty() || current.session?.let { it.baseUrl == base && it.gateway == null } == true) { "请先处理原服务的待发记录。" }
                    NativeLoginConfig.parse(base, HttpProductApi.from(Session(base, emptyList())).nativeLoginConfig()).also {
                        val pinned = com.shadow.life.BuildConfig.SHADOW_OIDC_ISSUER
                        require(pinned.isBlank() || pinned == it.issuer) { "统一账号发行方不匹配。" }
                    }
                }
                AuthorizationServiceConfiguration.fetchFromIssuer(config.issuer.toUri(), { discovery, error ->
                    if (isFinishing || isDestroyed) return@fetchFromIssuer
                    try {
                        require(discovery != null && error == null) { "无法连接统一认证，请稍后重试。" }
                        val document = requireNotNull(discovery.discoveryDoc).docJson
                        require(document.getString("issuer") == config.issuer)
                        for (endpoint in listOf(discovery.authorizationEndpoint, requireNotNull(discovery.tokenEndpoint))) {
                            val parsed = java.net.URI(endpoint.toString()); val issuer = java.net.URI(config.issuer)
                            require(parsed.scheme == "https" && parsed.rawUserInfo == null && parsed.host == issuer.host && parsed.port == issuer.port && parsed.fragment == null)
                        }
                        require(document.optJSONArray("code_challenge_methods_supported")?.let { (0 until it.length()).any { i -> it.getString(i) == "S256" } } == true)
                        require(!document.optBoolean("require_pushed_authorization_requests")) { "当前认证要求暂不支持的登录方式。" }
                        val redirect = if (foliant) FoliantClient.redirect else OIDC_REDIRECT
                        val request = AuthorizationRequest.Builder(discovery, config.clientId, ResponseTypeValues.CODE, redirect.toUri())
                            .setScope(config.authorizationScope ?: if (foliant) FoliantClient.scope else "openid profile offline_access")
                            .setAdditionalParameters(mapOf("resource" to config.resource)).build()
                        check(request.codeVerifier != null && request.nonce != null && request.state != null)
                        check(com.shadow.auth.BrowserLogin.owns(this@OidcLoginActivity, domain, attemptId))
                        store.writePrivate(attemptFile, JSONObject().put("id", attemptId).put("created", System.currentTimeMillis())
                            .put("previous", (if (foliant) null else store.read().session?.id)).put("base", config.base).put("issuer", config.issuer)
                            .put("request", request.jsonSerializeString()).toString())
                        message = "请在浏览器完成登录，完成后会自动返回。"
                        authorization.launch(service.getAuthorizationRequestIntent(request))
                    } catch (failure: Exception) { failed((failure as? IllegalArgumentException)?.message ?: "无法开始统一登录，请稍后重试。") }
                }, OidcConnections)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { failed(when {
                error is ApiFailure && error.status in setOf(401, 404) -> "当前服务尚未启用统一登录，可返回使用口令连接。"
                error is IllegalArgumentException -> error.message ?: "登录地址无效。"
                else -> "统一认证暂不可用，请检查网络后重试。"
            }) }
        }
    }
    private fun pending(): JSONObject? = runCatching { validLoginAttempt(store.readPrivate(attemptFile), attemptId, System.currentTimeMillis()) }.getOrNull()
    private fun cancelAttempt() {
        com.shadow.auth.BrowserLogin.finish(this, domain, attemptId)
        bestEffort("Clear login attempt") {
            if (store.readPrivate(attemptFile)?.let(::JSONObject)?.optString("id") == attemptId) store.writePrivate(attemptFile, "{}")
        }
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("attempt", attemptId); super.onSaveInstanceState(outState) }
    private fun handleLoginResult(data: Intent?) {
        try {
            check(com.shadow.auth.BrowserLogin.owns(this@OidcLoginActivity, domain, attemptId))
            val attempt = pending() ?: error("Expired attempt")
            store.writePrivate(attemptFile, attempt.put("consumed", true).toString())
            val response = data?.let(AuthorizationResponse::fromIntent)
            if (response == null) { cancelAttempt(); setResult(RESULT_CANCELED); finish(); return }
            val expected = AuthorizationRequest.jsonDeserialize(attempt.getString("request"))
            validateLoginResponse(expected, response)
            val auth = AuthState(response, null)
            message = if (foliant) "正在连接投资账本…" else "正在连接伙伴…"
            service.performTokenRequest(response.createTokenExchangeRequest()) { tokens, error ->
                if (isFinishing || isDestroyed) return@performTokenRequest
                if (tokens == null || error != null || tokens.accessToken == null) { failed("登录凭据未能取得，请返回重试。"); return@performTokenRequest }
                auth.update(tokens, error)
                scope.launch {
                    try {
                        check(com.shadow.auth.BrowserLogin.owns(this@OidcLoginActivity, domain, attemptId))
                        val base = attempt.getString("base")
                        if (foliant) {
                            check(base == FoliantClient.base && attempt.getString("issuer") == com.shadow.life.BuildConfig.SHADOW_OIDC_ISSUER)
                            FoliantClient.admit(store, requireNotNull(tokens.accessToken), auth.jsonSerializeString(), attemptId)
                            setResult(RESULT_OK)
                            finish()
                            return@launch
                        }
                        val provisional = Session(base, emptyList(), OidcSession(attempt.getString("issuer"), "", expected.clientId, "", auth.jsonSerializeString()), UUID.randomUUID().toString())
                        val api = HttpProductApi.from(provisional, BearerTokens { requireNotNull(auth.accessToken) })
                        val identity = api.nativeIdentity()
                        check(identity.getString("issuer") == provisional.oidc!!.issuer && identity.getString("client_id") == expected.clientId && identity.getString("sub").isNotBlank())
                        val verified = provisional.copy(oidc = requireNotNull(provisional.oidc).copy(subject = identity.getString("sub"), name = identity.optString("name", "本人")))
                        store.read().withConnection(verified)
                        val session = enrollMobile(api, verified)
                        var keepData = false
                        store.update { current ->
                            check(store.readPrivate(attemptFile)?.let(::JSONObject)?.optString("id") == attemptId &&
                                com.shadow.auth.BrowserLogin.owns(this@OidcLoginActivity, domain, attemptId))
                            check((current.session?.id ?: "") == attempt.optString("previous", "")) { "连接已变更，请重新登录。" }
                            keepData = current.session?.canKeepData(session) == true
                            current.withConnection(session)
                        }
                        setResult(RESULT_OK)
                        val cleaned = runCatching { store.cleanConnectionFiles(cacheDir, changedAccount = !keepData) }.getOrDefault(false)
                        if (!cleaned) setResult(RESULT_OK, Intent().putExtra("cleanup-incomplete", true))
                        cancelAttempt()
                        finish()
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { failed(when {
                        error is ApiFailure && error.status == 403 -> "此账号未获准访问当前伙伴，请使用已绑定的本人账号。"
                        error is IllegalArgumentException -> error.message ?: "无法保存登录。"
                        else -> "登录尚未完成，请检查网络后重试。"
                    }) }
                }
            }
        } catch (_: Exception) { failed("登录请求已失效，请返回重新登录。") }
    }
    private fun failed(message: String) { cancelAttempt(); loginFailed = true; this.message = message }
    override fun onDestroy() { if (isFinishing) cancelAttempt(); scope.cancel(); service.dispose(); super.onDestroy() }
}
