package com.shadow.app.life

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifePlanningToolsTest {
    @Test fun paceIncludesTodayOnlyForCurrentMonthAndPositiveBalance() {
        val month = YearMonth.parse("2024-02")
        val limit = 290.toBigDecimal()
        val label = budgetPace(month,month.atDay(28),limit,282.toBigDecimal(),"CNY")!!
        assertTrue(label.contains("2 天 · 日均可用 4 CNY"))
        assertTrue(label.contains("多用 2 CNY"))
        assertNull(budgetPace(month,month.plusMonths(1).atDay(1),limit,1.toBigDecimal(),"CNY"))
        assertNull(budgetPace(month,month.atDay(1),limit,limit,"CNY"))
    }
    @Test fun scheduleIncludesExpiryAndHonorsActivationAndPartialWeeks() {
        val first = LocalDate.parse("2026-12-12")
        val end = first.plusDays(8)
        assertEquals(CardSchedule(first,9,4,0,end),cardSchedule(first.minusDays(2),first,end,4,setOf(6,7)))
        assertEquals(1L,cardSchedule(first.plusDays(1),first,end,4,setOf(6,7))!!.unused)
        assertEquals(0L,cardSchedule(end,first,end,1,emptySet())!!.slots)
        assertNull(cardSchedule(end.plusDays(1),first,end,1,setOf(7)))
    }
    @Test fun confirmedSetsKeepTimeAndRepsSeparate() {
        val reps = JSONObject("""{"exercise":{"unit":"reps"},"sets":[{"done":true,"value":"10"},{"done":false,"value":"8"}]}""")
        val timed = JSONObject("""{"exercise":{"unit":"seconds"},"sets":[{"done":true,"value":"45"},{"done":false}]}""")
        assertEquals(TrainingTotals(2,2,10,45,1),trainingTotals(listOf(reps,timed)))
    }
}
