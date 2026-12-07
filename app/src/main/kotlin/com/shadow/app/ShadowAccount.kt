package com.shadow.app

import android.content.Context
import android.util.Base64
import androidx.core.net.toUri
import com.shadow.app.life.captureUsesShadowSession
import com.shadow.auth.OidcConnections
import com.shadow.bot.ApiFailure
import com.shadow.bot.DeviceGrant
import com.shadow.bot.HttpProductApi
import com.shadow.bot.OidcSession
import com.shadow.bot.Session
import com.shadow.life.BuildConfig
import com.shadow.life.ProductSession
import com.shadow.life.SessionRefresh
import com.shadow.life.ShadowApp
import com.shadow.life.fresh
import org.json.JSONObject
import java.net.URI
import java.security.SecureRandom
import java.util.UUID

internal val shadowAccountConfigured: Boolean
    get() = BuildConfig.SHADOW_API_BASE.isNotBlank() && BuildConfig.SHADOW_OIDC_ISSUER.isNotBlank() &&
        BuildConfig.SHADOW_OIDC_CLIENT_ID.isNotBlank()

internal fun Context.shadowAccount(): ProductSession? = (applicationContext as? ShadowApp)?.sessions?.active()
    ?.takeIf(ProductSession::captureUsesShadowSession)

internal fun ProductSession.sameShadowAccount(other: ProductSession?): Boolean =
    other?.accountId == accountId && other.generation == generation && other.subjectId == subjectId

internal fun ProductSession.shadowApiOrigin(): String {
    val root = URI(BuildConfig.SHADOW_API_BASE.trimEnd('/'))
    check(captureUsesShadowSession() && root.scheme == "https" && root.host != null && root.rawUserInfo == null &&
        root.path.isEmpty() && root.query == null && root.fragment == null)
    return root.toString()
}

internal fun ProductSession.requireCurrent(context: Context) {
    if (!sameShadowAccount(context.shadowAccount())) throw ApiFailure(401, "Shadow 登录已切换，请重新打开。")
}

internal suspend fun ProductSession.shadowAccessToken(context: Context): String {
    requireCurrent(context)
    val app = context.applicationContext as ShadowApp
    val token = when (val result = app.sessions.fresh(accountId, app)) {
        is SessionRefresh.Ready -> result.value.accessToken
        SessionRefresh.ReauthRequired -> throw ApiFailure(401, "请登录 Shadow 后重试。")
        SessionRefresh.Retryable -> throw java.io.IOException("暂时无法刷新 Shadow 登录。")
    }
    requireCurrent(context)
    return token
}

internal fun Session.usesShadowAccount(): Boolean = oidc?.let {
    shadowAccountConfigured && it.issuer == BuildConfig.SHADOW_OIDC_ISSUER && it.clientId == BuildConfig.SHADOW_OIDC_CLIENT_ID
} == true && device != null

internal fun Session.belongsTo(owner: ProductSession?): Boolean = owner != null &&
    oidc?.let { it.issuer == owner.issuer && it.subject == owner.oidcSub } == true

internal fun Session.onShadowLosnaBase(base: String): Session {
    if (baseUrl == base) return this
    check(URI(base).rawPath == "/" && baseUrl == "${base}losna/dsh/") { "原助手连接使用了其他服务地址。" }
    return copy(baseUrl = base)
}

internal const val shadowDeviceAttempt = "shadow-losna-device"

internal suspend fun connectShadowLosna(context: Context, store: SecureStateStore, owner: ProductSession,
    previous: Session?, replaceDevice: Boolean = false): Session {
    val root = owner.shadowApiOrigin()
    val bearer = owner.shadowAccessToken(context)
    val replacedDevice = previous?.takeIf(Session::usesShadowAccount)?.device?.takeIf { replaceDevice || it.expiresAt <= System.currentTimeMillis() }
    val attempt = store.readPrivate(shadowDeviceAttempt)?.let(::JSONObject)
    val key = attempt?.takeIf { it.optString("account") == owner.accountId && it.optLong("generation") == owner.generation &&
        replacedDevice?.token?.endsWith("." + it.optString("key")) != true }?.getString("key") ?: run {
        val secret = ByteArray(32).also(SecureRandom()::nextBytes)
        Base64.encodeToString(secret, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).also {
            owner.requireCurrent(context)
            store.writePrivate(shadowDeviceAttempt,
                JSONObject().put("account", owner.accountId).put("generation", owner.generation).put("key", it).toString())
        }
    }
    val request = JSONObject().put("name", android.os.Build.MODEL.take(80).ifBlank { "Android" }).put("enrollment_key", key)
    val bytes = request.toString().toByteArray(Charsets.UTF_8)
    val connection = OidcConnections.openConnection("$root/api/life/losna/device".toUri())
    val reply = try {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer $bearer")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("X-Losna-Request", "1")
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
        val status = connection.responseCode
        if (status != 200) throw ApiFailure(status, when (status) {
            401 -> "请登录 Shadow 后重试。"
            403 -> "当前 Shadow 账号的助手设备登记未获准。"
            else -> "暂时无法连接助手，请重试。"
        })
        JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    } finally { connection.disconnect() }
    owner.requireCurrent(context)
    check(reply.getString("issuer") == owner.issuer && reply.getString("sub") == owner.oidcSub &&
        reply.getString("client_id") == BuildConfig.SHADOW_OIDC_CLIENT_ID)
    val base = HttpProductApi.normalizeBase(reply.getString("base_url"))
    check(base.trimEnd('/') != root)
    val grant = DeviceGrant(reply.getString("id"), reply.getString("token"), reply.getLong("expiresAt"))
    check(grant.id.matches(Regex("[a-f0-9]{32}")) && grant.token == "shadow_device.${grant.id}.$key" &&
        grant.expiresAt > System.currentTimeMillis())
    val identity = OidcSession(owner.issuer, owner.oidcSub, BuildConfig.SHADOW_OIDC_CLIENT_ID, reply.optString("name", "本人"), "")
    return Session(base, emptyList(), identity, UUID.randomUUID().toString(), grant)
}
