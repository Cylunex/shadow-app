package com.shadow.life

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class UsageCaptureRecoveryTest {
    private val today = LocalDate.of(2026, 12, 10)
    private val zone = ZoneOffset.UTC
    private fun time(days: Long) = today.plusDays(days).atStartOfDay(zone).toInstant()

    @Test fun looksBeforeTheLastPassForSessionsThatOnlyJustEnded() {
        assertEquals(today.minusDays(1), usageCaptureStart(today, zone, time(0), backfill = false, hadDailyCheckpoint = true))
        assertEquals(today.minusDays(4), usageCaptureStart(today, zone, time(-3), backfill = false, hadDailyCheckpoint = true))
        assertEquals(today.minusDays(6), usageCaptureStart(today, zone, time(-30), backfill = false, hadDailyCheckpoint = true))
    }

    @Test fun manualBackfillCanRevisitDaysAlreadyQueued() {
        assertEquals(today.minusDays(6), usageCaptureStart(today, zone, time(0), backfill = true, hadDailyCheckpoint = false))
    }

    @Test fun packageCategoriesAreLookedUpOncePerPassWithoutChangingIntervalIds() {
        val intervals = List(201) { i ->
            AppUsageInterval(if (i % 2 == 0) "reader" else "other", i.toLong(), i + 1L)
        }
        val lookups = mutableListOf<String>()
        val batches = intervals.asSequence().usageRows(zone) {
            lookups.add(it)
            if (it == "reader") "news" else "unknown"
        }.chunked(100).toList()
        assertEquals(listOf(100, 100, 1), batches.map { it.size })
        assertEquals(listOf("reader", "other"), lookups)
        assertEquals("usage_03fb7066a7589d392c69b70b4991ecabadef08dfd2acc2333b549e1d472fd785",
            batches.first().first().getString("source_id"))
        assertEquals(201, batches.flatten().map { it.getString("source_id") }.distinct().size)
        assertEquals("news", batches.last().single().getString("app_category"))
        val next = intervals.asSequence().usageRows(zone) { "video" }.first()
        assertEquals("video", next.getString("app_category"))
        assertEquals(batches.first().first().getString("source_id"), next.getString("source_id"))
    }

    @Test fun legacyCheckpointRevisitsMissingMidnightSegmentsWithoutReplayingCompleteDays() {
        assertEquals(today.minusDays(1), usageCaptureStart(today, zone, null, backfill = false, hadDailyCheckpoint = false))
        assertEquals(today.minusDays(6), usageCaptureStart(today, zone, null, backfill = false, hadDailyCheckpoint = true))
        val midnight = time(0).toEpochMilli()
        val interval = AppUsageInterval("reader", midnight - 600_000, midnight)
        val legacyDay = today.minusDays(1).toEpochDay()
        assertEquals(true, couldBeMissingFromDailyCapture(interval, zone, today, legacyDay, midnight + 600_000))
        assertEquals(false, couldBeMissingFromDailyCapture(interval.copy(end = midnight - 100), zone, today, legacyDay, null))
        assertEquals(false, couldBeMissingFromDailyCapture(interval.copy(start = midnight, end = midnight + 600_000), zone, today, legacyDay, midnight + 600_000))
    }
}
