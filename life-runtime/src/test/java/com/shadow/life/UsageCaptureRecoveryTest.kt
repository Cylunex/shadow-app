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
