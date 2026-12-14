package com.shadow.app.life

import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import java.net.ServerSocket
import java.net.SocketException
import java.net.InetAddress
import kotlin.concurrent.thread
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto","com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeBrowseCacheTest {
    @get:Rule val compose = createComposeRule()

    @Test fun collectionParsingRunsOffTheCallingThreadForLiveAndCachedResults() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val status = AtomicInteger(200)
        withLifeTestServer({ status.get() to """{"items":[{"id":"money_fixture","kind":"money_entry","title":"车费"}]}""" }) { server ->
            val owner = testLifeSession(app, "browse-parse").copy(apiBase = server)
            app.sessions.save(owner)
            val caller = Thread.currentThread()
            fun read() = runBlocking {
                readBrowseCollection(app, owner, LifeCollection.Money.path("", null)) {
                    assertNotSame(caller, Thread.currentThread())
                    LifeCollection.Money.page(it, "")
                }
            }
            val live = read()
            assertNull(live.cachedAt)
            assertEquals("车费", live.rows.single().title)
            status.set(503)
            val cached = read()
            assertNotNull(cached.cachedAt)
            assertEquals(live.rows, cached.rows)
        }
    }

    @Test fun journalOnlyRefreshesVisibleScreensAndRestoresPendingCountOnResume() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "journal-visible")
        val screen = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val latest = AtomicReference(JournalChanges())
        fun pending(): String {
            val id = journalCommandId(java.util.UUID.randomUUID().toString())
            val cap = "health.record_measurement"
            runBlocking {
                app.queue.enqueueCommand(owner, id, cap, JournalCommand(cap, JSONObject()).envelope(id).toString())
            }
            return id
        }
        fun commit(id: String) = runBlocking {
            val row = requireNotNull(app.database.commands().command(id))
            val receipt = JSONObject().put("protocol", "shadow.execution-result").put("command_id", id)
                .put("capability", "health.record_measurement").put("status", "committed").put("execution_id", "execution_queue")
            app.queue.commit(row, receipt.toString())
        }
        compose.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides screen) {
                latest.set(rememberJournalChanges(app, owner))
            }
        }
        val first = pending()
        compose.waitUntil(5000) { latest.get().queued == 1 }
        compose.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.CREATED }
        commit(first)
        val second = pending()
        pending()
        compose.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil(5000) { latest.get().queued == 2 }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(0, latest.get().revision) }
        commit(second)
        compose.waitUntil(5000) { latest.get().queued == 1 }
        compose.mainClock.advanceTimeBy(500)
        compose.waitUntil(5000) { latest.get().revision == 1 }
        compose.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.DESTROYED }
    }

    @Test fun visibleWindowDetectsLogoutAndAccountSwitchWithoutAResumeOrTokenRefreshLoop() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val owner = testLifeSession(app, "one-owner")
        var changes = 0
        compose.setContent { WatchLifeBrowseOwner(app) { changes++ } }
        compose.runOnIdle { app.sessions.save(owner.copy(tokenRevision = owner.tokenRevision + 1)) }
        compose.runOnIdle { assertEquals(0, changes); app.sessions.logoutAll() }
        // Owner reads happen on Dispatchers.IO, which can finish after Compose becomes idle.
        compose.waitUntil(5_000) { changes == 1 }
        compose.runOnIdle { assertEquals(1, changes); testLifeSession(app, "second-owner") }
        compose.waitUntil(5_000) { changes == 2 }
        compose.runOnIdle { assertEquals(2, changes) }
    }

    @Test fun serverReadOfflineRetryAndRevocationUseTheExactSessionAndPath() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val status = AtomicInteger(200)
        val path = "/api/meals?occurred_on=2026-11-19"
        val beforeReply = AtomicReference<(() -> Unit)?>(null)
        val worker = thread(isDaemon = true) {
            try {
                while (!server.isClosed) server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                    val code = if (headers.any { it.equals("Authorization: Bearer sample-token", true) }) status.get() else 401
                    beforeReply.getAndSet(null)?.invoke()
                    val body = """{"items":[{"id":"meal_cache_test"}]}"""
                    socket.getOutputStream().write("HTTP/1.1 $code Response\r\nConnection: close\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
                }
            } catch (error: SocketException) {
                if (!server.isClosed) throw error
            }
        }
        val owner = testLifeSession(app,"offline-browse").copy(apiBase = "http://127.0.0.1:${server.localPort}")
        app.sessions.save(owner)
        fun read() = runBlocking { readLifeBrowseJson(app,owner,path) }
        try {
            assertNull(read().cachedAt)
            val cache = app.readCache
            assertNotNull(cache.read(owner,path))
            for (temporary in listOf(408, 429, 503)) {
                status.set(temporary)
                val cached = read()
                assertNotNull(cached.cachedAt)
                assertEquals("meal_cache_test", cached.value.getJSONArray("items").getJSONObject(0).getString("id"))
                val live = assertThrows(LifeHttpFailure::class.java) {
                    runBlocking { readLifeBrowseJson(app, owner, path, allowCached = false) }
                }
                assertEquals(temporary, live.status)
                assertEquals(temporary, assertThrows(LifeHttpFailure::class.java) {
                    runBlocking { readLifeBrowseJson(app, owner, "/api/meals?occurred_on=2026-11-18") }
                }.status)
            }
            status.set(200)
            assertNull(cache.read(owner,"/api/meals?occurred_on=2026-11-18"))
            assertNull(cache.read(owner.copy(subjectId = "other"),path))
            assertNull(cache.read(owner.copy(generation = owner.generation + 1),path))
            beforeReply.set { cache.clear(owner) }
            assertThrows(IllegalStateException::class.java) { read() }
            assertNull(cache.read(owner, path))
            assertNull(read().cachedAt)
            val pending = cache.begin(owner, path)
            status.set(403)
            assertEquals(403, assertThrows(LifeHttpFailure::class.java) { read() }.status)
            cache.writeCurrent(pending, "{}")
            cache.finish(pending)
            assertNull(cache.read(owner,path))
            status.set(200)
            assertNull(read().cachedAt)
            val unaffected = cache.begin(owner, path)
            cache.forget(owner, "/api/health/daily/2026-11-18")
            assertTrue(unaffected.current)
            cache.finish(unaffected)
            status.set(404)
            assertThrows(LifeHttpFailure::class.java) { read() }
            assertNull(cache.read(owner,path))
            status.set(200)
            read()
        } finally { server.close(); worker.join(3000) }
        val copy = read()
        assertNotNull(copy.cachedAt)
        assertEquals("meal_cache_test",copy.value.getJSONArray("items").getJSONObject(0).getString("id"))
        testLifeSession(app,"second-person")
        assertThrows(IllegalStateException::class.java) { read() }
    }
}
