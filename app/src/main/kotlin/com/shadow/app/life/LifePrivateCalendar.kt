package com.shadow.app.life

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.style.TextAlign

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

@Composable internal fun PrivateHistoryMonth(date: LocalDate, today: LocalDate, changeDate: (LocalDate) -> Unit) {
    val month = YearMonth.from(date)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { changeDate(date.minusMonths(1)) }) { Text("上个月") }
        Text("${month.year} 年 ${month.monthValue} 月", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        TextButton(onClick = { changeDate(minOf(date.plusMonths(1),today)) }, enabled = month < YearMonth.from(today)) { Text("下个月") }
    }
}

@Composable internal fun PrivateHistoryCalendar(page: ReviewPage, date: LocalDate, today: LocalDate, openRecord: (DayRecordTarget) -> Unit) {
    val month = YearMonth.from(date)
    var selected by rememberSaveable(month.toString()) { mutableStateOf<String?>(null) }
    var visible by rememberSaveable(month.toString(), selected) { mutableIntStateOf(20) }
    val byDay = remember(page.rows) { page.rows.groupBy { it.getString("occurred_on") } }
    val truncated = page.info.optBoolean("truncated")
    val count = page.info.getInt("total_count")
    Text("共 $count 次 · 有记录 ${page.info.getInt("recorded_days")} 天", style = MaterialTheme.typography.titleMedium)
    val days = remember(byDay) { byDay.keys.filter { day ->
        byDay.getValue(day).any { !it.getBoolean("explicit_denial") && it.getInt("done_count") > 0 }
    }.sorted() }
    if (!truncated && days.size > 1) {
        val span = ChronoUnit.DAYS.between(LocalDate.parse(days.first()), LocalDate.parse(days.last()))
        Text("有记录的日期平均相隔 ${"%.1f".format(span.toDouble() / (days.size - 1))} 天", style = MaterialTheme.typography.bodyMedium)
    }
    page.info.reviewText("latest_on")?.let { Text("本月最近一次 $it") }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row { listOf("一","二","三","四","五","六","日").forEach {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(it,style = MaterialTheme.typography.labelMedium) }
            } }
            val offset = month.atDay(1).dayOfWeek.value - 1
            repeat((offset + month.lengthOfMonth() + 6) / 7) { week ->
                Row {
                    repeat(7) { weekday ->
                        val day = week * 7 + weekday - offset + 1
                        if (day !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f)) else {
                            val on = month.atDay(day)
                            val key = on.toString()
                            val entries = byDay[key].orEmpty()
                            val sum = entries.filterNot { it.getBoolean("explicit_denial") }.sumOf { it.getInt("done_count") }
                            val mark = when {
                                sum > 0 -> "${sum}次"
                                entries.any { it.getBoolean("explicit_denial") } -> "无"
                                else -> ""
                            }
                            Surface(
                                Modifier.weight(1f).padding(1.dp)
                                    .clickable(enabled = on <= today,role = Role.Button) { selected = if (selected == key) null else key }
                                    .semantics { contentDescription = "${on}，${mark.ifEmpty { "没有记录" }}" },
                                shape = RoundedCornerShape(8.dp),
                                border = if (on == today) BorderStroke(1.dp, Mark.Health.ink) else null,
                                color = when { selected == key -> MaterialTheme.colorScheme.secondaryContainer
                                    sum > 0 -> MaterialTheme.colorScheme.primaryContainer
                                    mark.isNotEmpty() -> MaterialTheme.colorScheme.surfaceContainerHigh
                                    else -> MaterialTheme.colorScheme.surfaceContainerLow },
                            ) {
                                Column(Modifier.heightIn(min = 48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                    Text(day.toString(), style = MaterialTheme.typography.bodyMedium,
                                        color = if (on > today) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f)
                                        else LocalContentColor.current)
                                    if (mark.isNotEmpty()) Text(mark,style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Text("空白表示没有记录，“无”表示当天明确记为零次。",style = MaterialTheme.typography.bodySmall)
    if (truncated) Text("明细仅含最近 ${page.rows.size} 条，合计覆盖整月。")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(selected ?: "本月明细",Modifier.weight(1f),style = MaterialTheme.typography.titleMedium)
        if(selected != null) TextButton(onClick = { selected = null }) { Text("查看整月") }
    }
    val rows = selected?.let { byDay[it].orEmpty() } ?: page.rows
    if (rows.isEmpty()) ShadowEmptyState(Mark.Health, "所选范围没有记录。")
    rows.take(visible).forEach { row ->
        val details = listOfNotNull(if (row.getBoolean("explicit_denial")) "明确记录无" else "${row.getInt("done_count")} 次",
            row.reviewText("duration_minutes")?.let { "$it 分钟" },row.reviewText("note"))
        ReviewRow(row.getString("occurred_on"),details.joinToString(" · ")) {
            openRecord(DayRecordTarget("health","habit_log",row.getString("id"),null))
        }
    }
    if(visible < rows.size) TextButton(onClick = { visible += 20 }) { Text("更多明细") }
}
