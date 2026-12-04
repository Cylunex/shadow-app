package com.shadow.app
import com.shadow.auth.strictAuthConfiguration

import android.content.Context
import com.shadow.bot.*
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationService
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun authenticatedApi(context: Context, store: StateStore, session: Session): HttpProductApi {
    val bearer = when {
        session.usesShadowAccount() -> BearerTokens {
            if (!session.belongsTo(context.shadowAccount())) throw ApiFailure(401, "请登录当前 Shadow 账号。")
            requireNotNull(session.device).token
        }
        session.oidc != null && session.device == null -> RefreshingBearerTokens(store, session) { raw -> freshTokens(context, raw) }
        else -> null
    }
    return HttpProductApi.from(session, bearer)
}

internal suspend fun freshTokens(context: Context, raw: String): FreshBearer {
    val state = runCatching { AuthState.jsonDeserialize(raw) }.getOrElse { throw ApiFailure(401, "请重新登录统一账号。") }
    val service = AuthorizationService(context.applicationContext, strictAuthConfiguration())
    try {
        return suspendCancellableCoroutine { continuation ->
            state.performActionWithFreshTokens(service) { token, _, error ->
                if (!continuation.isActive) return@performActionWithFreshTokens
                if (token == null || error != null) {
                    val permanent = error?.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR && error.error !in setOf("server_error", "temporarily_unavailable")
                    continuation.resumeWithException(if (permanent) ApiFailure(401, "统一登录已失效，请重新登录；待发记录已保留。")
                        else java.io.IOException("统一认证暂不可用，请稍后重试。"))
                } else continuation.resume(FreshBearer(token, state.jsonSerializeString()))
            }
        }
    } finally { service.dispose() }
}

/** Enrollment happens only as part of an explicit sign-in, never after a 401. */
internal suspend fun enrollMobile(api: HttpProductApi, session: Session): Session {
    if ("deviceSessions" !in api.handshake().capabilities) return session
    val grant = api.enrollDevice(android.os.Build.MODEL.take(80).ifBlank { "Android" })
    return session.copy(cookies = emptyList(), device = grant, oidc = session.oidc?.copy(authState = ""))
}
