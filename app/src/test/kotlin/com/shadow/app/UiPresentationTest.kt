package com.shadow.app

import com.shadow.bot.Work
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class UiPresentationTest {
    @Test fun sitesOpenOnlyWhenTheWholeNoteIsAWebAddress() {
        assertEquals("example.com", personalSiteAddress(" https://example.com/shelf?q=book ")?.host)
        assertEquals(8070, personalSiteAddress("http://example.com:8070/")?.port)
        for (value in listOf("一段带 https://example.com 的笔记", "javascript:alert(1)", "intent://open", "https://name:secret@example.com",
            "//example.com", "https://", "https://example.com:99999/", "https://example.com\nhttps://example.org")) {
            assertNull(personalSiteAddress(value))
        }
    }
    private val zone = ZoneId.of("Asia/Shanghai")
    @Test fun recordAmountsUseTheSourceCurrencyAndKeepItsPrecision() {
        assertEquals("¥1,234.5", recordAmountText("1234.50", "CNY"))
        val reading = lifeReading(Indicator.Spending, com.shadow.app.life.HomeCard("", metrics = listOf("净支出" to "0.001000 KWD")))
        assertEquals("0.001", reading.value)
        assertEquals("KWD", reading.unit)
        assertEquals("¥0.0015", recordAmountText("0.0015 CNY", null))
        assertEquals("52.3 USD", recordAmountText("52.30 USD", "CNY"))
        assertEquals("52.3", recordAmountText("52.30", null))
        assertEquals("未提供", recordAmountText("未提供", "CNY"))
    }

    private fun at(value: String) = Instant.parse(value).toEpochMilli()

    @Test fun deeplyNestedMarkdownStillShowsItsText() {
        val nested = (1..90).fold("保留正文") { inner, depth ->
            if (depth % 2 == 0) "**前 $inner 后**" else "*前 $inner 后*"
        }
        val rendered = markdownText(nested).text
        assertTrue("保留正文" in rendered)
        assertFalse("**" in rendered)
    }

    @Test fun markdownPreservesCodeAndOnlyLinksToValidatedWebAddresses() {
        val rendered = markdownText("""
            ## 标题

            **粗体** 与 `行内代码`

            3. 第一项
            4. 第二项

            > 引用

            | 项目 | 状态 |
            | --- | --- |
            | 原计划 | ~~取消~~ |

            ```kotlin
            val marks = "**原文**"
            ```

            [正常](https://example.com/file) [异常](javascript:alert%281%29)
        """.trimIndent())
        assertTrue(rendered.text.contains("标题\n\n粗体 与 行内代码"))
        assertTrue(rendered.text.contains("3. 第一项\n4. 第二项"))
        assertTrue(rendered.text.contains("│ 引用"))
        assertTrue(rendered.text.contains("项目  状态\n原计划  取消"))
        assertTrue(rendered.spanStyles.any { it.item.textDecoration == androidx.compose.ui.text.style.TextDecoration.LineThrough })
        assertTrue(rendered.text.contains("val marks = \"**原文**\""))
        val links = rendered.getLinkAnnotations(0, rendered.length)
        assertEquals(listOf("https://example.com/file"), links.map { (it.item as androidx.compose.ui.text.LinkAnnotation.Url).url })
    }

    @Test fun compactMarketValuesKeepSignAndSwitchUnitsAtTheRoundedBoundary() {
        assertEquals("9,999.99", "9999.99".toBigDecimal().compactInvestmentAmount())
        assertEquals("+1.00万", "9999.999".toBigDecimal().compactInvestmentAmount(signed = true))
        assertEquals("-1.00亿", "-99999999.00".toBigDecimal().compactInvestmentAmount(signed = true))
        assertEquals("0.00", "-0.004".toBigDecimal().compactInvestmentAmount(signed = true))
    }

    @Test fun timestampsAndDurationsHaveReadablePrecision() {
        val stamp = "2025-12-31T16:00:59.123Z"
        assertEquals("2026-01-01 00:00", localTimestampLabel(stamp, zone))
        assertEquals("2026-01-01 00:00", localTimestampLabel(at(stamp), zone))
        assertEquals("2025-12-31", localTimestampLabel("2025-12-31", zone))
        assertEquals("2025-12-31 16:00", localTimestampLabel("2025-12-31T16:00", zone))
        assertNull(localTimestampLabel(0L, zone))
        assertNull(localTimestampLabel("invalid", zone))
        assertEquals("7小时43分", com.shadow.app.life.durationLabel("462.50"))
        assertEquals("8小时", com.shadow.app.life.durationLabel("480"))
        assertEquals("0分", com.shadow.app.life.durationLabel("0"))
        assertNull(com.shadow.app.life.durationLabel("-5"))
        assertEquals("0.00", "0.004".toBigDecimal().signedInvestmentAmount())
        assertEquals(0, "-0.004".toBigDecimal().roundedChange().signum())
        assertEquals(1, "0.00005".toBigDecimal().movePointRight(2).roundedChange().signum())
    }

    @Test fun contactTimesUseLocalCalendarDay() {
        val now = at("2026-11-06T00:00:00Z")
        assertEquals("07:59", contactTime(at("2026-11-05T23:59:00Z"), now, zone))
        assertEquals("昨天", contactTime(at("2026-11-05T15:59:00Z"), now, zone))
        assertEquals("11月4日", contactTime(at("2026-11-04T00:00:00Z"), now, zone))
        assertEquals("2025年11月4日", contactTime(at("2025-11-04T00:00:00Z"), now, zone))
        assertEquals("", contactTime(0, now, zone))
    }

    @Test fun yesterdaySurvivesYearBoundaryAndDaylightSavingTime() {
        assertEquals("昨天", dayLabel(at("2025-12-31T15:59:00Z"), at("2025-12-31T16:00:00Z"), zone))
        val ny = ZoneId.of("America/New_York")
        assertEquals("昨天", dayLabel(at("2026-11-01T04:30:00Z"), at("2026-11-02T05:30:00Z"), ny))
    }

    @Test fun stoppedAndReplacedWorksAreNotOngoing() {
        fun work(state: String) = Work("w", "entry", "goal", state, "", "")
        listOf("completed", "cancelled", "failed", "excluded", "interrupted", "superseded").forEach { assertFalse(it, work(it).isOngoing()) }
        listOf("queued", "running", "waiting").forEach { assertTrue(it, work(it).isOngoing()) }
        assertTrue(work("waiting").copy(paused = true).isOngoing())
    }
    @Test fun withdrawnAttachmentPreviewDoesNotSurviveAReplacementSnapshot() {
        val attachment = com.shadow.bot.Attachment("upload-original", "note.txt", "text/plain", 1, "a".repeat(64), "assetv_original")
        val state = ScreenState(bot = com.shadow.bot.BotState(selected = "one", messages = listOf(com.shadow.bot.Message("m", "user", "", 1, attachments = listOf(attachment)))))
        assertTrue(visibleAttachment(state, attachment, "one"))
        assertFalse(visibleAttachment(state, attachment, "two"))
        assertFalse(visibleAttachment(state, attachment.copy(sha256 = "b".repeat(64)), "one"))
        assertFalse(visibleAttachment(state.copy(bot = state.bot.copy(messages = emptyList())), attachment, "one"))
    }

    @Test fun searchAttachmentIsBoundToItsContextEvenIfChatHasTheSameFile() {
        val file = com.shadow.bot.Attachment("upload-original", "note.txt", "text/plain", 1, "a".repeat(64), "assetv_original")
        val msg = com.shadow.bot.Message("m", "user", "", 1, attachments = listOf(file))
        val page = com.shadow.bot.MessageContextPage(
            generation = "session", entryId = "one", epoch = 1, anchor = com.shadow.bot.MessageRef("m", "user"),
            items = listOf(msg), before = null, after = null
        )
        val state = ScreenState(destination = Destination.AttachmentPreview, attachmentOrigin = Destination.MessageContext,
            bot = com.shadow.bot.BotState(selected = "one", messageContext = page))
        assertTrue(visibleAttachment(state, file, "one"))
        assertFalse(visibleAttachment(state.copy(bot = state.bot.copy(messages = listOf(msg), messageContext = null)), file, "one"))
        assertFalse(visibleAttachment(state.copy(bot = state.bot.copy(needsLogin = true)), file, "one"))
        assertFalse(visibleAttachment(state.copy(bot = state.bot.copy(messageContext = page.copy(entryId = "other"))), file, "one"))
    }

    @Test fun agendaPrioritizesOpenWorkWithinTheSelectedPartner() {
        fun work(id: String, state: String) = Work(id, "entry", "goal", state, "", "")
        val rows = listOf(work("a","completed"), work("b","completed"), work("c","cancelled"),
            work("d","waiting"), work("x","running").copy(entryId = "other"), work("e","queued"))
        assertEquals(listOf("d","e","a"), agendaWorks(rows, "entry").map { it.id })
    }

    @Test fun speechChunkingKeepsOriginalTextAndUnicodeBoundaries() {
        val text = "一起读书。".repeat(1000) + "🙂".repeat(1000)
        val chunks = speechChunks(text, 121)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 121 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
    }
    @Test fun backgroundChecksDoNotNotifyReadRepliesOwnMessagesOrOldWork() {
        val item = com.shadow.bot.InboxItem("entry", "private text", 1, 0, "new-reply", "assistant", 20)
        assertEquals("message", notificationKind(item, "old", 10, "old", 10))
        assertNull(notificationKind(item, "old", 10, "new-reply", 20))
        assertNull(notificationKind(item.copy(messageRole = "user", workSequence = 10), "old", 10, "old", 10))
        assertEquals("work", notificationKind(item.copy(messageRole = "user"), "old", 10, "old", 10))
        assertNull(notificationKind(item, "new-reply", 20, "old", 10))
    }
    @Test fun searchHighlightIsLiteralCaseInsensitiveAndBounded() {
        val style = androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        val text = "A.* a.* 中文🙂"
        val result = highlightedMessage(text, "a.*", style)
        assertEquals(text, result.text)
        assertEquals(listOf(0 to 3, 4 to 7), result.spanStyles.map { it.start to it.end })
        assertTrue(highlightedMessage(text, "", style).spanStyles.isEmpty())
        assertEquals(500, highlightedMessage("a".repeat(1000), "a", style).spanStyles.size)
    }

}
