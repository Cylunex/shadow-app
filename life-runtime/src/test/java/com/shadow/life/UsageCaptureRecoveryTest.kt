package com.shadow.life

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class UsageCaptureRecoveryTest {
    private val today = LocalDate.of(2026, 12, 10)

    @Test fun resumesAfterLastQueuedDayAndBoundsHistoryToSevenDays() {
        assertEquals(today.minusDays(3), usageCaptureStart(today, today.minusDays(4).toEpochDay(), backfill = false))
        assertEquals(today.minusDays(6), usageCaptureStart(today, today.minusDays(30).toEpochDay(), backfill = false))
        assertEquals(today, usageCaptureStart(today, today.plusDays(1).toEpochDay(), backfill = false))
    }

    @Test fun manualBackfillCanRevisitDaysAlreadyQueued() {
        assertEquals(today.minusDays(6), usageCaptureStart(today, today.minusDays(1).toEpochDay(), backfill = true))
    }
}
