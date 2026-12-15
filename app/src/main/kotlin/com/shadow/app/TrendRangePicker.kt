package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

internal const val MAX_TREND_DAYS = 1096
internal fun trendDays(start: LocalDate, end: LocalDate) = (end.toEpochDay() - start.toEpochDay() + 1).toInt()
internal fun calendarDays(end: LocalDate, months: Int) = trendDays(end.minusMonths(months.toLong()).plusDays(1), end)
private val months = mapOf(6 to "半年", 12 to "1 年", 24 to "2 年", 36 to "3 年")
internal fun shiftTrendDays(days: Int, from: LocalDate, to: LocalDate): Int =
    months.keys.firstOrNull { calendarDays(from, it) == days }?.let { calendarDays(to, it) } ?: days

internal fun rangeError(start: LocalDate, end: LocalDate): String? = when {
    start > end -> "开始日期不能晚于结束日期"
    start <= end.minusYears(3) -> "一次最多查看三年，请缩短范围"
    else -> null
}

@Composable internal fun TrendRangePicker(
    end: LocalDate, days: Int, modifier: Modifier = Modifier, includeDay: Boolean = false,
    extra: Map<Int, String> = emptyMap(), extraStart: LocalDate? = null,
    presetEnd: LocalDate = end, menuOnly: Boolean = false, latestAllowed: LocalDate? = null, onPick: (LocalDate, Int) -> Unit,
) {
    val quick = if (includeDay) listOf(1, 7, 30) else listOf(7, 30, 90)
    val start = extraStart ?: end.minusDays(days - 1L)
    val presets = buildMap {
        if (menuOnly) for (n in quick) put(n, "近 $n 天")
        if (includeDay) put(90, "90 天")
        months.forEach { (m, label) -> put(calendarDays(presetEnd, m), label) }
        putAll(extra)
    }
    val more = days !in quick || end != presetEnd
    val title = when {
        !more && menuOnly -> "近 $days 天"
        !more -> "更多"
        end != presetEnd -> "自定义"
        else -> presets[days] ?: "自定义"
    }
    var expanded by remember { mutableStateOf(false) }
    var custom by rememberSaveable { mutableStateOf(false) }
    Column(if (menuOnly) modifier else modifier.fillMaxWidth()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!menuOnly) for (n in quick) ShadowFilterChip(!more && n == days, { onPick(presetEnd, n) },
                label = { Text(if (n == 1) "当天" else "$n 天") })
            Box {
                ShadowFilterChip(more, { expanded = true }, label = {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(title)
                        Icon(Icons.Outlined.ArrowDropDown, "更多时间范围", Modifier.size(16.dp))
                    }
                })
                DropdownMenu(expanded, { expanded = false }) {
                    for ((n, label) in presets) DropdownMenuItem(text = { Text(label) }, onClick = {
                        expanded = false
                        onPick(presetEnd, n)
                    })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("自定义范围") }, onClick = { expanded = false; custom = true })
                }
            }
        }
        if (!menuOnly && start <= end) Text("$start 至 $end", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (custom) {
        var first by rememberSaveable { mutableStateOf(minOf(start, end)) }
        var last by rememberSaveable { mutableStateOf(end) }
        val error = if (latestAllowed != null && last > latestAllowed) "结束日期不能晚于 $latestAllowed" else rangeError(first, last)
        AlertDialog(onDismissRequest = { custom = false }, title = { Text("自定义范围") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ShadowDateField(first.toString(), "开始日期", clearable = false) { first = LocalDate.parse(it) }
                ShadowDateField(last.toString(), "结束日期", clearable = false) { last = LocalDate.parse(it) }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                else Text("共 ${trendDays(first, last)} 天，包含起止日期")
            }
        }, confirmButton = {
            TextButton(enabled = error == null, onClick = {
                custom = false
                onPick(last, trendDays(first, last))
            }) { Text("应用") }
        }, dismissButton = { TextButton({ custom = false }) { Text("取消") } })
    }
}
