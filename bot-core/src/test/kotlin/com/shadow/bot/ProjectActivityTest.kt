package com.shadow.bot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProjectActivityTest {
    private val project = EcosystemProject("garden", "Garden", "私人创作", "", "", null)
    private val directory = ProjectDirectory("host", 2, listOf(project), projectActivity = true)
    private fun message() = JSONObject().put("id", "source").put("entryId", "writer").put("entryName", "写作伙伴")
        .put("role", "user").put("text", "项目中的原话").put("at", 0)
    private fun work() = JSONObject().put("id", "work").put("entryId", "reader").put("entryName", "阅读伙伴")
        .put("goal", "校对草稿").put("state", "completed").put("result", "已校对")
    private fun activity() = JSONObject().put("projectId", project.id).put("generation", directory.generation).put("epoch", 2)
        .put("messages", JSONArray().put(message())).put("works", JSONArray().put(work()))
    private fun handshake(enabled: Boolean) = JSONObject().put("protocolVersion", 1).put("generation", "host").put("memoryEpoch", 2)
        .put("conversations", JSONArray()).put("capabilities", JSONObject().put("projectActivity", enabled))
        .put("projects", JSONArray().put(JSONObject().put("id", project.id).put("name", project.name).put("title", project.title)))
    private fun response(row: JSONObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(row.toString())
    private val storage = object : StateStore { override fun read() = SavedState(); override fun write(state: SavedState) = Unit }

    @Test fun opensAProjectWithoutDomainApiAndKeepsEachPartnersIdentityAndResult() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val repo = BotRepository(HttpProductApi.fixture(server.url("/")), storage)
            server.enqueue(response(handshake(true)))
            repo.refresh()
            val dir = requireNotNull(repo.state.value.projectDirectory)
            assertTrue(dir.projectActivity)
            server.enqueue(response(activity()))
            val page = repo.readProjectActivity(dir, dir.projects.single())
            assertEquals("writer", page.messages.single().entryId)
            assertEquals("阅读伙伴", page.works.single().entryName)
            assertEquals("已校对", page.works.single().result)
            server.takeRequest()
            assertEquals("garden", server.takeRequest().requestUrl!!.queryParameter("projectId"))
            server.enqueue(response(handshake(false)))
            repo.refresh()
            assertThrows(IllegalStateException::class.java) { runBlocking { repo.readProjectActivity(dir, dir.projects.single()) } }
        }
    }

    @Test fun differentProjectGenerationEpochOrOverlongItemCannotEnterVisibleActivity() {
        val invalid = listOf(activity().put("projectId", "life"), activity().put("generation", "old"), activity().put("epoch", 3),
            activity().put("messages", JSONArray().put(message().put("role", "other"))),
            activity().put("works", JSONArray().put(work().put("result", "长".repeat(601)))),
            activity().put("messages", JSONArray().apply { repeat(21) { put(message()) } }))
        for (row in invalid) assertThrows(IllegalArgumentException::class.java) { parseProjectActivity(directory, project, row) }
        val empty = parseProjectActivity(directory, project, activity().put("messages", JSONArray()).put("works", JSONArray()))
        assertTrue(empty.messages.isEmpty() && empty.works.isEmpty())
        val older = activity().put("works", JSONArray().put(work().put("goal", "").put("state", "")))
        assertEquals("work", parseProjectActivity(directory, project, older).works.single().id)
    }

    @Test fun aWithdrawnProjectDoesNotPublishAnInflightRead() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val api = object : ProductApi by HttpProductApi.fixture(server.url("/")) {
                override suspend fun projectActivity(directory: ProjectDirectory, project: EcosystemProject): ProjectActivity {
                    started.complete(Unit); finish.await()
                    return parseProjectActivity(directory, project, activity())
                }
            }
            val repo = BotRepository(api, storage)
            server.enqueue(response(handshake(true))); repo.refresh()
            val dir = requireNotNull(repo.state.value.projectDirectory)
            val result = async { runCatching { repo.readProjectActivity(dir, dir.projects.single()) } }
            started.await()
            server.enqueue(response(handshake(true).put("projects", JSONArray())))
            try { repo.refresh() } finally { finish.complete(Unit) }
            assertTrue(result.await().exceptionOrNull() is IllegalStateException)
        }
    }
}
