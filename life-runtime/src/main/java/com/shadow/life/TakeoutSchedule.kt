package com.shadow.life

import java.time.LocalDate
import java.time.LocalDateTime

typealias TakeoutRule = TakeoutContextDtoRule
typealias TakeoutPlatform = TakeoutContextDtoRulePlatformsEntry

val takeoutApps = mapOf(
    "com.sankuai.meituan" to TakeoutPlatform.Meituan,
    "com.sankuai.meituan.takeoutnew" to TakeoutPlatform.Meituan,
    "me.ele" to TakeoutPlatform.Eleme,
    "me.ele.mall" to TakeoutPlatform.Eleme,
    "com.taobao.taobao" to TakeoutPlatform.Taobao,
)

fun defaultTakeoutRule() = TakeoutRule(false, TakeoutPlatform.entries.toList(), 1200, 120,
    (1L..5L).toList(), true, emptyList(), emptyList())

// Overnight schedules finish by 06:00. Early morning belongs to the previous evening.
fun takeoutNight(now: LocalDateTime): LocalDate =
    now.toLocalDate().minusDays(if (now.hour < 6) 1 else 0)

private fun dates(year: Int, vararg ranges: IntRange): Set<LocalDate> =
    ranges.flatMapTo(mutableSetOf()) { days -> days.map { LocalDate.of(year, it / 100, it % 100) } }

// State Council holiday notices 国办发明电〔2025〕7号 and 〔2026〕10号.
// Only exceptions are listed. Other years fall back to the selected weekly schedule.
private val daysOff = dates(2026, 101..103, 215..223, 404..406, 501..505, 619..621, 925..927, 1001..1007) +
    dates(2027, 101..103, 205..213, 403..405, 501..505, 609..609, 915..915, 1001..1007)
private val extraDays = dates(2026, 104..104, 214..214, 228..228, 509..509, 920..920, 1010..1010) +
    dates(2027, 131..131, 214..214, 508..508, 926..926, 1009..1009)

fun TakeoutRule.isWorkNight(day: LocalDate): Boolean = when {
    day.toString() in restDates -> false
    day.toString() in workDates -> true
    chinaHolidays && day in daysOff -> false
    chinaHolidays && day in extraDays -> true
    else -> day.dayOfWeek.value.toLong() in weekdays
}

internal fun TakeoutRule.applies(pkg: String, now: LocalDateTime): Boolean {
    if (!enabled || takeoutApps[pkg] !in platforms) return false
    val minute = now.hour * 60 + now.minute
    val inWindow = when {
        endMinute > startMinute -> minute >= startMinute && minute < endMinute
        endMinute in 0L..360L -> minute >= startMinute || minute < endMinute
        else -> false
    }
    return inWindow && isWorkNight(takeoutNight(now))
}

internal const val ROUND_MS = 15 * 60_000L
internal const val MAX_ROUNDS = 2
internal const val MENU_DWELL_MS = 8_000L

// Shared across providers. No package, text, order or merchant is written to the round state.
internal data class TakeoutRounds(
    val night: String, val count: Int = 0, val lastAction: Long = 0, val paused: Boolean = false
) {
    fun suppressed(now: Long) = paused || count >= MAX_ROUNDS || (count > 0 && now - lastAction < ROUND_MS)

    fun shown(now: Long) = copy(count = count + 1, lastAction = now)
    fun continued(now: Long) = if (count > 0 && now - lastAction in 1L until ROUND_MS)
        copy(lastAction = now) else this
}
