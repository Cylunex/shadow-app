package com.shadow.life

import java.time.Instant
import java.time.ZoneId

data class AppUsageEvent(
    val at: Long, val packageName: String, val resumed: Boolean = false, val screenOff: Boolean = false,
    val activity: String? = null,
)
data class AppUsageInterval(val packageName: String, val start: Long, val end: Long)

private class ActiveUsage(val start: Long) {
    val activities = mutableSetOf<String?>()
}

/** Report completed foreground intervals for each package in the observation window. */
fun appUsageIntervals(events: List<AppUsageEvent>, from: Long, untilExclusive: Long, closedSince: Long = from): List<AppUsageInterval> {
    val open = mutableMapOf<String, ActiveUsage>()
    val result = mutableListOf<AppUsageInterval>()
    fun record(packageName: String, session: ActiveUsage, end: Long) {
        val start = maxOf(session.start, from)
        if (end >= closedSince && end - start in 1..86_400_000) result.add(AppUsageInterval(packageName, start, end))
    }
    for (event in events.sortedBy { it.at }) {
        if (event.at >= untilExclusive) break
        when {
            event.screenOff -> {
                open.forEach { (name, session) -> record(name, session, event.at) }
                open.clear()
            }
            event.packageName.isEmpty() -> Unit
            event.resumed -> open.getOrPut(event.packageName) { ActiveUsage(event.at) }.activities.add(event.activity)
            else -> {
                val session = open[event.packageName] ?: continue
                if (session.activities.remove(event.activity) && session.activities.isEmpty()) {
                    open.remove(event.packageName)
                    record(event.packageName, session, event.at)
                }
            }
        }
    }
    return result.distinct()
}

/** Split a completed interval at local midnight, including 23- and 25-hour days. */
fun AppUsageInterval.splitByLocalDay(zone: ZoneId): List<AppUsageInterval> = buildList {
    var startOfPart = start
    while (startOfPart < end) {
        val midnight = Instant.ofEpochMilli(startOfPart).atZone(zone).toLocalDate().plusDays(1)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val endOfPart = minOf(end, midnight)
        add(copy(start = startOfPart, end = endOfPart))
        startOfPart = endOfPart
    }
}
