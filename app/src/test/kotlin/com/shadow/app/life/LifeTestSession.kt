package com.shadow.app.life

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import com.shadow.life.PendingCommand
import androidx.compose.ui.test.junit4.ComposeTestRule
import android.net.Uri
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread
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

internal fun withLifeTestServer(respond: (String) -> Pair<Int, String>, test: (String) -> Unit) {
    ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) try {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                    input.skipHttpHeaders()
                    val (status, payload) = respond(path)
                    val body = payload.toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 $status Result\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                    }
                }
            } catch (_: SocketException) {
                // A canceled request may close its socket while the response is being written.
            }
        }
        try { test("http://127.0.0.1:${server.localPort}") }
        finally { server.close(); worker.join(1_000) }
    }
}

internal fun java.io.BufferedReader.skipHttpHeaders() {
    while (!readLine().isNullOrEmpty()) {
        // Consume through the empty line, leaving the body untouched.
    }
}

/** Advance the Compose test clock while Room observes the user's submission. */
internal fun ComposeTestRule.awaitSubmittedCommand(app: ShadowApp, owner: ProductSession): PendingCommand {
    waitForIdle()
    return runBlocking {
        val command = async(Dispatchers.IO) {
            val submission = AndroidLifeJournalStore(app).submissions(owner).first { it.isNotEmpty() }.single()
            requireNotNull(app.database.commands().command(submission.commandId))
        }
        waitUntil(10_000) { command.isCompleted }
        command.await()
    }
}
