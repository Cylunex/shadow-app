package com.shadow.bot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EcosystemTest {
    private val meal = EcosystemProject("life", "Life", "生活记录", "饮食", "生活", "近期餐食")
    private val directoryJson = """[{"id":"life","name":"Life","title":"生活记录","description":"饮食","category":"生活","preview":"近期餐食"}]"""
    private fun handshake(projects: String? = null) = JSONObject().put("protocolVersion", 1).put("generation", "host").put("memoryEpoch", 3)
        .put("capabilities", JSONObject().put("chat", true)).put("conversations", JSONArray())
        .also { if (projects != null) it.put("projects", JSONArray(projects)) }.toString()
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun records(items: String) = """{"projectId":"life","title":"近期餐食","items":$items}"""

    @Test fun handshakeFiltersBrokenOptionalEntriesAndKeepsLegacyAndEmptyDirectoryDistinct() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            val projects = JSONArray(directoryJson).put(JSONObject().put("id", "../life").put("name", "ignored"))
                .put(JSONObject().put("id", "life").put("name", "duplicate"))
                .put(JSONObject().put("id", "notes").put("name", "笔记")).put(3)
            server.enqueue(json(handshake(projects.toString())))
            val result = api.handshake()
            assertEquals(listOf(meal, EcosystemProject("notes", "笔记", "", "", "", null)), result.projects)
            server.enqueue(json(handshake())); assertNull(api.handshake().projects)
            server.enqueue(json(handshake("[]"))); assertEquals(emptyList<EcosystemProject>(), api.handshake().projects)
        }
    }

    @Test fun scopedProjectPreviewRejectsWrongSourceAndDoesNotReadWithdrawnDirectory() = runBlocking {
        MockWebServer().use { server ->
            val store = object : StateStore {
                private var data = SavedState()
                override fun read() = data
                override fun write(state: SavedState) { data = state }
            }
            val repo = BotRepository(HttpProductApi.fixture(server.url("/prefix/")), store)
            server.enqueue(json(handshake(directoryJson))); repo.refresh()
            val directory = requireNotNull(repo.state.value.projectDirectory)
            assertEquals(listOf(meal), directory.projects)
            server.enqueue(json(records("""[{"title":"合成餐食","detail":"日期 · 午餐"}]""")))
            assertEquals(ProjectRecord("合成餐食", "日期 · 午餐"), repo.readProjectPreview(directory, meal).items.single())
            server.takeRequest()
            val read = server.takeRequest()
            assertEquals("GET", read.method)
            assertEquals("/prefix/losna/agent/api/project-preview/life", read.path)
            server.enqueue(json(records("[]").replace("\"life\"", "\"novel\"")))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.readProjectPreview(directory, meal) } }
            server.enqueue(json(records("[]") + " ".repeat(65 * 1024)))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.readProjectPreview(directory, meal) } }
            server.enqueue(json(records("[]")))
            assertEquals(emptyList<ProjectRecord>(), repo.readProjectPreview(directory, meal).items)
            server.enqueue(json(handshake())); repo.refresh()
            assertNull(repo.state.value.projectDirectory)
            assertThrows(IllegalStateException::class.java) { runBlocking { repo.readProjectPreview(directory, meal) } }
            val replacement = BotRepository(HttpProductApi.fixture(server.url("/prefix/")), store)
            server.enqueue(json(handshake(directoryJson))); replacement.refresh()
            assertNotEquals(directory, replacement.state.value.projectDirectory)
            assertThrows(IllegalStateException::class.java) { runBlocking { replacement.readProjectPreview(directory, meal) } }
            assertEquals(7, server.requestCount)
        }
    }

    @Test fun authorizationLossClearsProjectCatalogAndInvalidRecordsAreRejected() = runBlocking {
        MockWebServer().use { server ->
            val store = object : StateStore {
                override fun read() = SavedState()
                override fun write(state: SavedState) = Unit
            }
            val repo = BotRepository(HttpProductApi.fixture(server.url("/")), store)
            server.enqueue(json(handshake(directoryJson))); repo.refresh()
            val directory = requireNotNull(repo.state.value.projectDirectory)
            server.enqueue(MockResponse().setResponseCode(401))
            assertThrows(ApiFailure::class.java) { runBlocking { repo.readProjectPreview(directory, meal) } }
            assertNull(repo.state.value.projectDirectory); assertTrue(repo.state.value.needsLogin)
        }
        val rows = JSONArray().apply { repeat(7) { put(JSONObject().put("title", "某餐食")) } }
        for (invalid in listOf(rows.toString(), """[{"title":{}}]""", """[{"title":"某餐食","detail":[]}]""")) {
            assertThrows(IllegalArgumentException::class.java) { parseProjectPreview(meal, JSONObject(records(invalid))) }
        }
    }

    @Test fun deniedProjectDoesNotSignOutAnAuthorizedAssistant() = runBlocking {
        MockWebServer().use { server ->
            val session = Session(server.url("/v1/").toString(), emptyList(), id = "test", gateway = GatewayAccess("test-token"))
            val store = object : StateStore {
                override fun read() = SavedState(session)
                override fun write(state: SavedState) = Unit
            }
            val repo = BotRepository(HttpProductApi.fixture(session), store)
            server.enqueue(json(handshake(directoryJson)))
            repo.refresh()
            val directory = requireNotNull(repo.state.value.projectDirectory)
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(json(handshake(directoryJson)))
            assertEquals(403, assertThrows(ApiFailure::class.java) { runBlocking { repo.readProjectPreview(directory, meal) } }.status)
            assertTrue(repo.state.value.connected)
            assertFalse(repo.state.value.needsLogin)
            assertTrue("chat" in repo.state.value.capabilities)
        }
    }

    @Test fun aSlowDomainReadDoesNotBlockAWithdrawalOrReturnOldRecords() = runBlocking {
        MockWebServer().use { server ->
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val api = object : ProductApi by HttpProductApi.fixture(server.url("/")) {
                override suspend fun projectPreview(project: EcosystemProject): ProjectPreview {
                    started.complete(Unit)
                    finish.await()
                    return ProjectPreview(project.id, "近期餐食", listOf(ProjectRecord("已撤回", "")))
                }
            }
            val repo = BotRepository(api, object : StateStore {
                override fun read() = SavedState()
                override fun write(state: SavedState) = Unit
            })
            server.enqueue(json(handshake(directoryJson)))
            repo.refresh()
            val directory = requireNotNull(repo.state.value.projectDirectory)
            val preview = async { runCatching { repo.readProjectPreview(directory, meal) } }
            started.await()
            server.enqueue(json(handshake("[]")))
            try { withTimeout(3000) { repo.refresh() } } finally { finish.complete(Unit) }
            assertTrue(preview.await().exceptionOrNull() is IllegalStateException)
        }
    }
}
