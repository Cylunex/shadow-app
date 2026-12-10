package com.shadow.life
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
class AppUsageIntervalsTest {
 @Test fun clipsCrossMidnightAndDropsUnclosedOrUnobservedIntervals(){
   val events=listOf(AppUsageEvent(5,"browser",true),AppUsageEvent(15,"browser"),AppUsageEvent(18,"other",true),AppUsageEvent(19,"missing"))
   assertEquals(listOf(AppUsageInterval("browser",10,15)),appUsageIntervals(events,10,20))
 }
 @Test fun screenOffClosesEachVisibleAppAndDoesNotInventExclusiveTime(){
   val events=listOf(AppUsageEvent(1,"a",true),AppUsageEvent(2,"b",true),AppUsageEvent(3,"a",true),AppUsageEvent(5,"",screenOff=true))
   assertEquals(listOf(AppUsageInterval("a",1,5),AppUsageInterval("b",2,5)),appUsageIntervals(events,0,10))
 }
 @Test fun observedSessionIsSplitAtLocalMidnightAfterItCloses() {
   val zone = ZoneId.of("Asia/Shanghai")
   val midnight = LocalDate.of(2026, 12, 10).atStartOfDay(zone).toInstant().toEpochMilli()
   val start = midnight - 600_000
   val end = midnight + 600_000
   val events = listOf(AppUsageEvent(start, "browser", true), AppUsageEvent(end, "browser"))
   assertEquals(emptyList<AppUsageInterval>(), appUsageIntervals(events, start, midnight))
   val complete = appUsageIntervals(events, start, end + 1).single()
   assertEquals(listOf(AppUsageInterval("browser", start, midnight), AppUsageInterval("browser", midnight, end)),
     complete.splitByLocalDay(zone))
 }

 @Test fun takesTheCompletionOnAPollBoundaryExactlyOnce() {
   val events = listOf(AppUsageEvent(1, "reader", true), AppUsageEvent(10, "reader"))
   assertEquals(emptyList<AppUsageInterval>(), appUsageIntervals(events, 0, 10, closedSince = 0))
   assertEquals(listOf(AppUsageInterval("reader", 1, 10)), appUsageIntervals(events, 0, 20, closedSince = 10))
   assertEquals(emptyList<AppUsageInterval>(), appUsageIntervals(events, 0, 30, closedSince = 20))
 }

 @Test fun switchingActivitiesInsideOnePackageDoesNotEndItsForegroundSession() {
   val events = listOf(
     AppUsageEvent(1, "reader", true, activity = "List"),
     AppUsageEvent(2, "reader", true, activity = "Book"),
     AppUsageEvent(3, "reader", activity = "List"),
     AppUsageEvent(4, "reader", activity = "Book"),
   )
   assertEquals(listOf(AppUsageInterval("reader", 1, 4)), appUsageIntervals(events, 0, 5))
 }
}
