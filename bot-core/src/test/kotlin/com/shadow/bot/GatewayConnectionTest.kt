package com.shadow.bot

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GatewayConnectionTest {
    private val root = "https://example.com/bridge/v1/"
    private val access = GatewayAccess("synthetic-access", "owner-one")
    private fun hello(account: String?) = MockResponse().setHeader("Content-Type", "application/json")
        .setHeader("Set-Cookie", "dsh-auth-fake=ignored; Path=/")
        .setBody(JSONObject().put("protocolVersion", 1).put("generation", "host").put("conversations", org.json.JSONArray())
            .put("capabilities", JSONObject().put("chat", true).put("deviceSessions", false)).put("accountId", account).toString())

    @Test fun restoresExactGatewayRootAndCredentialForReadsAndIdempotentWrites() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val base = server.url("/bridge/v1/").toString()
            val fresh = Session(base, emptyList(), gateway = access.copy(accountId = null))
            server.enqueue(hello("owner-one"))
            val session = HttpProductApi.fixture(fresh).verifyGateway()
            val auth = server.takeRequest()
            assertEquals("/bridge/v1/handshake", auth.path)
            assertEquals("Bearer synthetic-access", auth.getHeader("Authorization"))
            assertEquals(access, session.gateway)
            assertTrue(session.cookies.isEmpty())
            val restored = StateCodec.decode(StateCodec.encode(SavedState(session))).session!!
            val api = HttpProductApi.fixture(restored)
            server.enqueue(hello("owner-one"))
            assertEquals(setOf("chat"), api.handshake().capabilities)
            assertNull(server.takeRequest().getHeader("Cookie"))
            val message = PendingCommand("stable-id", "losna", "hello", 1)
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setResponseCode(404)) // The gateway has no receipt for this request yet.
            val failure = assertThrows(ApiFailure::class.java) { runBlocking { api.send(message, "host") } }
            assertEquals(503, failure.status)
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"accepted":true,"sourceId":"original"}"""))
            assertEquals("original", api.send(message, "host"))
            repeat(2) { attempt ->
                if (attempt == 1) {
                    val lookup = server.takeRequest()
                    assertEquals("GET", lookup.method)
                    assertEquals("/bridge/v1/receipt?entryId=losna&requestId=stable-id", lookup.path)
                    assertEquals("Bearer synthetic-access", lookup.getHeader("Authorization"))
                    assertNull(lookup.getHeader("Cookie"))
                }
                val write = server.takeRequest()
                assertEquals("/bridge/v1/commands", write.path)
                assertEquals("Bearer synthetic-access", write.getHeader("Authorization"))
                assertNull(write.getHeader("Cookie"))
                assertEquals("stable-id", JSONObject(write.body.readUtf8()).getString("id"))
            }
            server.enqueue(hello("other-owner"))
            assertEquals(403, assertThrows(ApiFailure::class.java) { runBlocking { api.handshake() } }.status)
            server.enqueue(hello(null))
            assertEquals(403, assertThrows(ApiFailure::class.java) { runBlocking { api.handshake() } }.status)
        }
    }

    @Test fun gatewayNeverFollowsRedirectOrAttemptsDshLogin() = runBlocking<Unit> {
        MockWebServer().use { origin ->
            MockWebServer().use { destination ->
                val api = HttpProductApi.fixture(Session(origin.url("/v1/").toString(), emptyList(), gateway = access))
                origin.enqueue(MockResponse().setResponseCode(307).setHeader("Location", destination.url("/collect")))
                assertEquals(307, assertThrows(ApiFailure::class.java) { runBlocking { api.verifyGateway() } }.status)
                assertThrows(IllegalStateException::class.java) { runBlocking { api.login("do-not-send") } }
                assertEquals(1, origin.requestCount)
                assertEquals(0, destination.requestCount)
            }
        }
    }

    @Test fun independentConnectionsOnlyReuseVerifiedOwnerData() {
        val session = Session(root, emptyList(), id = "first", gateway = access)
        val restored = session.copy(id = "new", gateway = access.copy(token = "rotated"))
        assertFalse(session.sameConnection(restored))
        assertFalse(session.sameConnection(session.copy(gateway = access.copy(accountId = "another-owner"))))
        assertTrue(session.sameConnection(session.copy(gateway = access.copy(token = "renewed"))))
        val pending = PendingCommand("stable", "assistant", "retry", 1)
        val saved = SavedState(session, pending = listOf(pending), drafts = mapOf("assistant" to "draft"))
        assertEquals(saved.copy(session = restored), saved.withConnection(restored))
        val cookie = Session(root, listOf("synthetic-cookie"))
        val unified = Session(root, emptyList(), oidc = OidcSession("issuer", "owner", "client", "name", "state"))
        for (other in listOf(cookie, unified, session.copy(baseUrl = "https://example.com/another/"),
            session.copy(gateway = access.copy(accountId = "other")), session.copy(gateway = access.copy(accountId = null)))) {
            assertFalse(other.canKeepData(session))
            assertFalse(session.canKeepData(other))
            assertThrows(IllegalArgumentException::class.java) { saved.withConnection(other) }
            assertThrows(IllegalArgumentException::class.java) { saved.copy(pending = emptyList()).withConnection(other) }
            assertEquals(SavedState(session = other), SavedState(session = session).withConnection(other))
        }
        val anonymous = session.copy(gateway = GatewayAccess("synthetic"))
        assertTrue(anonymous.sameAccount(anonymous.copy(id = "new")))
        assertFalse(anonymous.sameAccount(anonymous.copy(gateway = GatewayAccess("different"))))
        assertThrows(IllegalArgumentException::class.java) { session.copy(cookies = listOf("forbidden")) }
        assertThrows(IllegalArgumentException::class.java) { GatewayAccess("broken\nauthorization") }
        val old = JSONObject(StateCodec.encode(SavedState(cookie))).put("version", 7).toString()
        assertEquals(cookie, StateCodec.decode(old).session)
    }
}
