package com.shadow.bot

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NovelReaderTest {
    @Test fun theGatewayRouteAndReturnedIdentityStayBoundToTheOriginalChapterAndEdition() = runBlocking {
        val book = ResourceRef("novel.book", "book_1")
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            fun response(json: String) = server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(json))
            val index = """{"work":"book_1","version":"v1","offset":0,"total":1,"next":null,"items":[{"id":"chapter_1","title":"远航","readable":true}]}"""
            response(index)
            assertEquals("chapter_1", api.novelContents(book, null, 0).items.single().id)
            assertTrue(server.takeRequest().path!!.endsWith("/novel/contents?work=book_1&offset=0"))
            val row = JSONObject("""{"work":"book_1","version":"v1","chapter":"chapter_1","title":"远航","part":0,"parts":1,"text":"海🌙","previous":null,"next":null}""")
                .put("hash", "a".repeat(64))
            response(row.toString())
            assertEquals("海🌙", api.novelText(book, "v1", "chapter_1", 0, null).text)
            assertTrue(server.takeRequest().path!!.endsWith("/novel/chapter?work=book_1&version=v1&chapter=chapter_1&part=0"))
            for (key in listOf("work", "chapter", "version")) {
                val wrong = JSONObject(row.toString()).put(key, "wrong")
                assertThrows(IllegalArgumentException::class.java) { parseNovelText(book, "v1", "chapter_1", 0, null, wrong) }
            }
            assertThrows(IllegalArgumentException::class.java) { parseNovelText(book, "v1", "chapter_1", 0, "b".repeat(64), row) }
            assertThrows(IllegalArgumentException::class.java) { parseNovelContents(book, "other", 0, JSONObject(index)) }
        }
        Unit
    }
}
