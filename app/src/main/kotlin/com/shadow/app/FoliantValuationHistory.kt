package com.shadow.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.bot.ApiFailure
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate

private data class FoliantSnapshot(
    val day: LocalDate, val marketValue: BigDecimal?, val cost: BigDecimal?,
    val pnlRatio: BigDecimal?, val count: BigDecimal?, val valueChange: BigDecimal?,
) {
    val percent get() = pnlRatio?.movePointRight(2)?.setScale(2, RoundingMode.HALF_UP)?.stripTrailingZeros()?.toPlainString()?.let { "$it%" } ?: "—"
}

private fun snapshotHistory(data: JSONObject): List<FoliantSnapshot> {
    require(data.getString("currency") == "CNY")
    val records = data.getJSONArray("records")
    val history = List(records.length()) { index ->
        val row = records.getJSONObject(index)
        FoliantSnapshot(LocalDate.parse(row.getString("snap_date")), row.folioNumber("total_mv"),
            row.folioNumber("total_cost"), row.folioNumber("pnl_pct"),
            row.folioNumber("n_stocks"), row.folioNumber("daily_mv_change"))
    }
    require(history.zipWithNext().all { (older, newer) -> older.day < newer.day })
    return history
}

@Composable internal fun FoliantPerformanceView(read: suspend (String, String) -> JSONObject, onDenied: (ApiFailure) -> Unit) {
    var days by rememberSaveable { mutableIntStateOf(30) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val list = key(days) { rememberLazyListState() }
    BackHandler(selected != null) { selected = null }
    FoliantReadPage("snapshots", read, onDenied) { data, refresh ->
        val history = remember(data) { runCatching { snapshotHistory(data) }.getOrNull() }
        if (history == null || history.isEmpty()) {
            Column(Modifier.padding(16.dp)) {
                Text(if (history == null) "暂时无法解析这份估值记录。" else "还没有股票组合估值记录。")
                TextButton(onClick = refresh) { Text("刷新估值") }
            }
        } else if (selected != null) {
            val index = history.indexOfFirst { it.day.toString() == selected }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selected = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回估值历史") }
                    Text("单日估值", style = MaterialTheme.typography.titleLarge)
                } }
                if (index < 0) item { Text("所选日期已不在当前估值历史中。") }
                else {
                    val point = history[index]
                    item { SnapshotHeader(point) }
                    item { FolioMetrics("持仓成本（元）" to point.cost.investmentText(),
                        "持仓盈亏率" to point.percent, "持仓股票数" to point.count.investmentText(), changes = mapOf("持仓盈亏率" to point.pnlRatio)) }
                    if (index > 0 && point.valueChange != null) item {
                        InvestmentFact("快照记录的市值变动（元）", point.valueChange.investmentText(), investmentChangeColor(point.valueChange))
                        Text("${history[index - 1].day} 至 ${point.day}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else {
            val latest = history.last().day
            val visible = remember(history, days) {
                if (days == 0) history else history.dropWhile { it.day < latest.minusDays(days.toLong() - 1) }
            }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "latest") { SnapshotHeader(history.last()) }
                item(key = "range") {
                    Text("估值走势", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((period, label) in listOf(30 to "近30天", 90 to "近90天", 0 to "全部")) {
                            FilterChip(selected = days == period, onClick = { days = period }, label = { Text(label) })
                        }
                    }
                    DatedInvestmentChart(visible.map { it.day to it.marketValue }, "市值", " 元")
                }
                item(key = "header") {
                    Text("估值记录 · ${visible.size} 份", style = MaterialTheme.typography.titleMedium)
                }
                items(visible.asReversed(), key = { it.day.toString() }) { point ->
                    Card(onClick = { selected = point.day.toString() }, modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(point.day.toString(), style = MaterialTheme.typography.titleSmall)
                            Text("市值 ${point.marketValue.investmentText()} 元", style = MaterialTheme.typography.bodyLarge)
                            Text("持仓盈亏率 ${point.percent}", style = MaterialTheme.typography.labelMedium, color = investmentChangeColor(point.pnlRatio))
                        }
                    }
                }
                item(key = "refresh") { TextButton(onClick = refresh) { Text("刷新估值") } }
            }
        }
    }
}

@Composable private fun SnapshotHeader(point: FoliantSnapshot) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("股票组合市值（元）", style = MaterialTheme.typography.labelLarge)
            Text(point.marketValue.investmentText(), style = MaterialTheme.typography.headlineMedium)
            Text("估值日期 · ${point.day}", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable internal fun DatedInvestmentChart(points: List<Pair<LocalDate, BigDecimal?>>, label: String, unit: String) {
    val values = points.mapNotNull { it.second }
    if (values.isEmpty()) { Text("所选区间没有可绘制的${label}。"); return }
    val low = values.minOrNull()!!
    val high = values.maxOrNull()!!
    val span = high - low
    val first = points.first().first.toEpochDay()
    val last = points.last().first.toEpochDay()
    val color = Mark.Investment.ink
    val grid = MaterialTheme.colorScheme.outlineVariant
    val hasGaps = points.any { it.second == null } || points.zipWithNext().any { (a, b) -> b.first.toEpochDay() - a.first.toEpochDay() > 1 }
    val gapNote = if (hasGaps) "未记录的日期留白。" else ""
    val description = "${label}趋势，${points.first().first} 至 ${points.last().first}，最低 ${low.investmentText()}${unit}，最高 ${high.investmentText()}${unit}。$gapNote"
    Text("区间最高 ${high.investmentText()}${unit}", style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(4.dp).semantics { contentDescription = description }) {
        for (y in listOf(0f, size.height / 2, size.height))
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        var previous: Offset? = null
        var previousDay: Long? = null
        for (sample in points) {
            val day = sample.first.toEpochDay()
            val value = sample.second
            if (value == null) {
                previous = null
                continue
            }
            val x = if (first == last) .5f else (sample.first.toEpochDay() - first).toFloat() / (last - first)
            val y = if (span.signum() == 0) .5f else (high - value).divide(span, MathContext.DECIMAL64).toFloat()
            val pos = Offset(x * size.width, y * size.height)
            if (previousDay == day - 1) previous?.let { drawLine(color, it, pos, 2.dp.toPx(), StrokeCap.Round) }
            drawCircle(color, if (points.size <= 30) 2.7.dp.toPx() else 1.2.dp.toPx(), pos)
            previous = pos
            previousDay = day
        }
    }
    Text("区间最低 ${low.investmentText()}${unit}", style = MaterialTheme.typography.labelSmall)
    Text("${points.first().first} 至 ${points.last().first}", style = MaterialTheme.typography.bodySmall)
    if (hasGaps) Text(gapNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
