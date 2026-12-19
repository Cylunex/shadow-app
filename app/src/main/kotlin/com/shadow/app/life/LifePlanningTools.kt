package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowFilterChip
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal fun budgetPace(period: YearMonth?, today: LocalDate, limit: BigDecimal, spent: BigDecimal, code: String): String? {
    if (YearMonth.from(today) != period || spent >= limit) return null
    val days = today.lengthOfMonth()
    val left = days - today.dayOfMonth + 1
    val daily = (limit - spent).divide(left.toBigDecimal(), 6, RoundingMode.DOWN)
    val allowance = if (daily.signum() == 0) "< 0.000001" else daily.stripTrailingZeros().toPlainString()
    val ahead = spent - (limit * today.dayOfMonth.toBigDecimal()).divide(days.toBigDecimal(), 6, RoundingMode.DOWN)
    return "含今天还剩 $left 天 · 日均可用 $allowance $code" +
        if (ahead.signum() > 0) "\n按全月均摊，截至今天多用 ${ahead.stripTrailingZeros().toPlainString()} $code" else ""
}

internal data class CardSchedule(val first: LocalDate, val days: Long, val slots: Long, val unused: Long, val last: LocalDate?)

internal fun cardSchedule(today: LocalDate, start: LocalDate, end: LocalDate, units: Int, weekdays: Set<Int>): CardSchedule? {
    val first = maxOf(start,today)
    if (end < first || units <= 0) return null
    val days = end.toEpochDay() - first.toEpochDay() + 1
    val offsets = (0..6).filter { (first.dayOfWeek.value - 1 + it) % 7 + 1 in weekdays }
    val slots = days / 7 * offsets.size + offsets.count { it < days % 7 }
    val last = if (slots < units) null else first.plusDays((units-1) / offsets.size * 7L + offsets[(units-1) % offsets.size])
    return CardSchedule(first,days,slots,maxOf(0L,units - slots),last)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun CardSchedulePanel(card: JSONObject, asOf: String?) {
    if (card.reviewText("balance_status") != "active" || asOf == null) return
    val end = card.reviewText("expires_on")?.let(LocalDate::parse) ?: return
    val today = Instant.parse(asOf).atZone(ZoneId.of(card.getString("time_zone"))).toLocalDate()
    val id = card.getString("id")
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    var selected by rememberSaveable(id) { mutableIntStateOf(0) }
    val weekdays = (1..7).filter { selected and (1 shl it) != 0 }.toSet()
    val plan = cardSchedule(today, LocalDate.parse(card.getString("started_on")),end,card.getInt("remaining_units"),weekdays) ?: return
    val unit = card.getString("unit_label")
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "收起试排" else "试排使用日 · 有效期内还剩 ${plan.days} 天")
    }
    if (!expanded) return
    DataCaption("从 ${plan.first} 至 $end，含首尾两天。按每天用 1 $unit 试算，不扣次数。")
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (day in 1..7) {
            ShadowFilterChip(day in weekdays, { selected = selected xor (1 shl day) }, { Text("周${"一二三四五六日"[day-1]}") })
        }
    }
    Text(if (weekdays.isEmpty()) "选择每周能去的日子。" else "可安排 ${plan.slots} 天 · " +
        (plan.last?.let { "预计 $it 用完" } ?: "到期仍剩 ${plan.unused} $unit"))
}

internal data class OccurrenceDue(val group:String, val label:String? = null)

internal fun occurrenceDue(row:JSONObject, plan:JSONObject?, asOf:String?):OccurrenceDue {
    if (row.reviewText("state") in setOf("handled","dismissed")) return OccurrenceDue("closed")
    when (plan?.reviewText("state")) {
        "active" -> Unit
        "paused" -> return OccurrenceDue("inactive","计划已暂停")
        "ended" -> return OccurrenceDue("inactive","计划已结束")
        else -> return OccurrenceDue("inactive")
    }
    val zone = plan.reviewText("time_zone") ?: return OccurrenceDue("open")
    val today = Instant.parse(asOf ?: return OccurrenceDue("open")).atZone(ZoneId.of(zone)).toLocalDate()
    val days = LocalDate.parse(row.getString("effective_due_on")).toEpochDay() - today.toEpochDay()
    return when {
        days < 0 -> OccurrenceDue("overdue","已逾期 ${-days} 天")
        days == 0L -> OccurrenceDue("open","今天到期")
        else -> OccurrenceDue("open","还有 $days 天")
    }
}
