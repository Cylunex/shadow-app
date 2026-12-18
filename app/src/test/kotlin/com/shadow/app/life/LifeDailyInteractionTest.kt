package com.shadow.app.life

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LifeDailyInteractionTest {
    @Test fun morningUsesWakeDatesAndEachMeasuresOwnSampleCount() {
        val days = listOf(
            JSONObject("""{"wake_date":"2027-01-02","sleep":{"minutes":450},"checkin":{"energy_level":0}}"""),
            JSONObject("""{"wake_date":"2026-12-26","checkin":{"energy_level":8}}"""),
            JSONObject("""{"wake_date":"2026-12-27","checkin":{"sleep_quality":6}}"""),
            JSONObject("""{"wake_date":"2026-12-19","checkin":{"energy_level":9}}""")
        )
        val rows = morningAverages(days, LocalDate.parse("2027-01-02"))
        assertTrue(rows[0].contains("精力 4.0（2 天）"))
        assertTrue(rows[1].contains("睡眠 7小时30分（1 天）"))
        assertTrue(rows[1].contains("精力 0.0（1 天）"))
        assertTrue(rows[1].contains("睡眠质量 6.0（1 天）"))
        assertEquals("前 7 天 · 精力 8.0（1 天）", rows[2])
    }

    @Test fun dueUsesCalendarDaysOnlyForUnfinishedSteps() {
        val today = LocalDate.parse("2027-01-02")
        assertEquals("已逾期 2 天", projectDueLabel("open","2026-12-31",today))
        assertEquals("今天到期", projectDueLabel("planned","2027-01-02",today))
        assertEquals("还有 1 天", projectDueLabel("planned","2027-01-03",today))
        assertNull(projectDueLabel("completed","2026-12-31",today))
        assertNull(projectDueLabel("cancelled","2026-12-31",today))
    }

    @Test fun timeLeftAndMarkingReferOnlyToCurrentRevision() {
        val article = LifeArticle("资料", 2, "字".repeat(350) + " café".repeat(200), null,
            emptyList(), emptyList(), emptyList(), LibraryPosition(2,0.5,null))
        assertEquals("约 550 字词 · 预计 2 分钟 · 还需约 1 分钟", article.readingEstimate())
        assertEquals("约 550 字词 · 预计 2 分钟", article.copy(reading=LibraryPosition(1,0.5,null)).readingEstimate())
        assertNull(article.copy(text="— ___ 。。。").readingEstimate())
        for (progress in listOf(0,1)) {
            val request = LibraryEdit(LibraryAction.Position,2,wholeArticleProgress=progress)
            val edit = requireNotNull(LibraryEdit.restore(request.persisted()))
            val input = edit.command("library_example", article.copy(text=null)).input
            assertEquals("progress",input.getJSONObject("locator").getString("kind"))
            assertEquals(progress,input.getInt("progress"))
            assertEquals(if(progress == 0) "active" else "completed",input.getString("state"))
            assertThrows(IllegalArgumentException::class.java) { edit.command("library_example",article.copy(revision=3)) }
        }
    }

    @Test fun presetsExpireAtEightAndObserveTheNextLocalDaysOffset() {
        val zone = ZoneId.of("America/New_York")
        val presets = noticePresets(Instant.parse("2026-03-08T00:59:59Z"), zone)
        assertEquals(Instant.parse("2026-03-08T01:00:00Z"), presets["今晚 20:00"])
        assertEquals(Instant.parse("2026-03-08T13:00:00Z"), presets["明天 09:00"])
        assertFalse(noticePresets(Instant.parse("2026-03-08T01:00:00Z"),zone).containsKey("今晚 20:00"))
    }
}
