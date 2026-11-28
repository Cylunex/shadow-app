package com.shadow.app.life

import android.net.Uri
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import org.junit.Assert.assertTrue

internal fun testLifeSession(app: ShadowApp, name: String): ProductSession {
    val login = app.sessions.beginAttempt("test-state-$name", "test-nonce-$name")
    val base = "http://127.0.0.1:1"
    val config = AuthorizationServiceConfiguration(Uri.parse("$base/auth"), Uri.parse("$base/token"))
    val request = TokenRequest.Builder(config, "test-client").setGrantType("refresh_token").setRefreshToken("test-only").build()
    val token = TokenResponse.Builder(request).setTokenType("Bearer").setAccessToken("sample-token")
        .setAccessTokenExpirationTime(System.currentTimeMillis() + 3_600_000L).build()
    val auth = AuthState(config).apply { update(token, null) }
    val owner = ProductSession(name, name, base, auth.jsonSerializeString(), generation = login.generation)
    assertTrue(app.sessions.acceptLogin(login, owner))
    return owner
}
