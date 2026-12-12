package com.shadow.bot

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AgendaTest {
    private val day = LocalDate.of(2026, 12, 12)
    private val start = day.atStartOfDay(AgendaPage.zone).toInstant().toEpochMilli()
    private val response = """{"entryId":"losna","date":"$day","timeZone":"Asia/Shanghai","hasMore":false,
        "items":[{"id":"same","kind":"reminder","title":"准备材料","nextAt":$start},
        {"id":"same","kind":"commitment","title":"核对回执","nextAt":${start + 86_399_999L}}]}"""

    @Test fun readsOnlyThisContactAndRendersShanghaiClockAcrossDeviceZones() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/proxy/"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(response))
            val page = api.agenda("losna")
            assertEquals("/proxy/losna/agent/api/agenda?entryId=losna", server.takeRequest().path)
            assertEquals(listOf(AgendaKind.Reminder, AgendaKind.Commitment), page.items.map { it.kind })
            assertEquals(listOf("00:00", "23:59"), page.items.map { it.time })
            assertTrue(page.discussion(page.items.last()).contains("北京时间 2026-12-12 23:59"))
            assertThrows(IllegalArgumentException::class.java) { page.discussion(page.items.last().copy(id = "stale")) }
            Unit
        }
    }

    @Test fun rejectsDifferentContactDayProviderOrUnknownItemType() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpProductApi.fixture(server.url("/"))
            listOf(response.replace("losna", "other"), response.replace("Asia/Shanghai", "UTC"),
                response.replace("reminder", "task"), response.replace("$day", "2026-12-13"),
                response.replace("reminder", "commitment")).forEach { invalid ->
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(invalid))
                assertTrue(runCatching { api.agenda("losna") }.isFailure)
            }
        }
    }

    @Test fun quotedTextKeepsTheDraftAndDoesNotBreakEmojiOrOverrunTheComposer() {
        assertEquals("已有内容\n\n> 第一行\n> 第二行\n", SharedText.quote("已有内容", "第一行\r\n第二行"))
        val draft = "a".repeat(3992)
        assertEquals(draft + "\n\n> a…\n", SharedText.quote(draft, "a📆bc"))
        assertThrows(IllegalArgumentException::class.java) { SharedText.quote("a".repeat(4000), "原文") }
    }
}
