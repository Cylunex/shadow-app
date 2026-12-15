package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.life.DataCaption
import com.shadow.bot.ApiFailure
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate

internal data class FoliantResearchPage(val title: String, val path: String, val note: String)
internal val foliantResearchPages = linkedMapOf(
    "settlement" to FoliantResearchPage("模拟组合", "decision-loop", "查看结算进度、回放缺口与模拟订单"),
    "research" to FoliantResearchPage("选股复盘", "selection-review", "对照同批 TOP5、TOP15 和沪深 300"),
    "weekly" to FoliantResearchPage("周度对照", "weekly-contribution", "核对 Losna 盲提名与同池正式组"),
)
internal val foliantResearchPaths = foliantResearchPages.values.map { it.path }.toSet()
private val reviewHorizons = listOf(1, 3, 5, 10, 20)
private fun selectionPath(days: Int, horizon: Int, end: LocalDate?) =
    "selection-review?days=$days&horizon=$horizon" + (end?.let { "&to=$it" } ?: "")
private val selectionPattern = Regex("""selection-review[?]days=([1-9][0-9]{0,3})&horizon=([0-9]{1,2})(?:&to=([0-9]{4}-[0-9]{2}-[0-9]{2}))?""")
private const val weekPrefix = "weekly-contribution?week_of="

internal fun validFoliantResearchPath(path: String): Boolean {
    if (path in foliantResearchPaths) return true
    selectionPattern.matchEntire(path)?.let {
        val (days, horizon, end) = it.destructured
        return days.toInt() <= MAX_TREND_DAYS && horizon.toInt() in reviewHorizons &&
            horizon == horizon.toInt().toString() && (end.isEmpty() || runCatching { LocalDate.parse(end) }.isSuccess)
    }
    if (!path.startsWith(weekPrefix)) return false
    val date = path.removePrefix(weekPrefix)
    return date.length == 10 && runCatching { LocalDate.parse(date) }.isSuccess
}

@Composable internal fun FoliantResearchView(
    kind: String, read: FoliantRead, onDenied: (ApiFailure) -> Unit, revision: Int, openStock: (String) -> Unit,
) {
    val page = foliantResearchPages.getValue(kind)
    var days by rememberSaveable { mutableIntStateOf(30) }
    val today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
    var end by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var horizon by rememberSaveable { mutableIntStateOf(5) }
    var comparison by rememberSaveable { mutableStateOf("gap") }
    var week by rememberSaveable { mutableStateOf("") }
    val path = when (kind) {
        "research" -> selectionPath(days, horizon, end)
        "weekly" -> if (week.isEmpty()) page.path else weekPrefix + week
        else -> page.path
    }
    val refreshLabel = "刷新${page.title}"
    FoliantReadPage(path, read, onDenied, revision = revision, pullRefreshLabel = refreshLabel, header = { refresh, ready ->
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            when (kind) {
                "research" -> FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TrendRangePicker(end ?: today, days, presetEnd = today, menuOnly = true, latestAllowed = today) { date, n ->
                        days = n
                        end = date.takeUnless { it == today }
                    }
                    FoliantFilterMenu(horizon, reviewHorizons, { "$it 个交易日" }) { horizon = it }
                }
                "weekly" -> Box(Modifier.weight(1f)) {
                    WeeklyNavigator(week) { week = it }
                }
                else -> Text("模拟账本 · 独立于真实持仓", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ShadowRefreshButton(refreshLabel, ready, refresh)
        }
    }) { data, _, _ ->
        key(path) {
            when (kind) {
                "settlement" -> SettlementPage(data)
                "research" -> if (end != null && data.folioText("end") != end.toString()) {
                    Text("投资服务未返回所选日期，请更新服务后重试。", Modifier.padding(16.dp))
                } else SelectionReviewPage(data, comparison) { comparison = it }
                "weekly" -> WeeklyResearchPage(data, openStock)
            }
        }
    }
}

internal fun BigDecimal?.researchValue(unit: String = "%", empty: String = "—") =
    this?.let { it.signedInvestmentAmount() + unit } ?: empty

private val comparisonModes = linkedMapOf("gap" to "与 TOP15 比", "excess" to "与沪深 300 比")

@Composable private fun SelectionReviewPage(report: JSONObject, comparison: String, compare: (String) -> Unit) {
    val rows = remember(report) { report.folioRows("rows") }
    val gap = report.folioNumber("mean_gap_pp")
    val excess = report.folioNumber("mean_excess_pp")
    val trend = remember(rows, comparison) {
        rows.mapNotNull { row ->
            val day = runCatching { LocalDate.parse(row.folioText("date")) }.getOrNull() ?: return@mapNotNull null
            day to row.folioNumber(comparison)
        }.sortedBy { it.first }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            ShadowCard(padding = 16.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                Text("TOP5 同批复盘", style = MaterialTheme.typography.titleLarge)
                DataCaption("${report.folioText("start") ?: "—"} 至 ${report.folioText("end") ?: "—"} · 按提名日")
                FolioMetrics("对 TOP15 平均差" to gap.researchValue(" 个百分点"),
                    "对沪深 300 平均超额" to excess.researchValue(" 个百分点"),
                    changes = mapOf("对 TOP15 平均差" to gap, "对沪深 300 平均超额" to excess))
                DataCaption("完整配对 ${rows.size} 批 · 匹配指数 ${report.folioNumber("matched_count").investmentText()} 批")
                DataCaption("未计入 ${report.folioNumber("excluded_count").investmentText()} 批，其中 ${report.folioNumber("pending_count").investmentText()} 批标签不完整")
            }
        }
        if (rows.isEmpty()) item { ShadowEmptyState(Mark.Investment, "所选范围内暂无完整配对的批次。") }
        else {
            item {
                ShadowChipRow {
                    comparisonModes.forEach { (key, label) ->
                        ShadowFilterChip(comparison == key, { compare(key) }, { Text(label) })
                    }
                }
            }
            item { ComparisonChart(trend, if (comparison == "gap") "组间差值" else "指数超额") }
            item {
                DataCaption("每天取最后发布的批次，按批次等权。收益从下一交易日开盘算到窗口末日收盘，未扣交易费用。缺少指数报价时留空。")
            }
            items(rows) { row ->
                ShadowCard(padding = 16.dp) {
                    Text("提名日 ${row.folioText("date") ?: "—"}", style = MaterialTheme.typography.titleMedium)
                    DataCaption("观察区间 ${row.folioText("entry") ?: "—"} 至 ${row.folioText("exit") ?: "—"}")
                    val labels = listOf("TOP5" to "top5", "TOP15" to "top15", "沪深 300" to "benchmark")
                    val values = labels.map { row.folioNumber(it.second) }
                    MetricGrid(labels.mapIndexed { i, label -> label.first to values[i].researchValue() },
                        MaterialTheme.typography.titleMedium, preferThreeColumns = true,
                        itemColors = values.map { investmentChangeColor(it) })
                    ShadowRowDivider()
                    for ((key, label) in mapOf("gap" to "TOP5 − TOP15", "excess" to "TOP5 − 沪深 300")) {
                        val value = row.folioNumber(key)
                        InvestmentFact(label, value.researchValue(" 个百分点"), investmentChangeColor(value))
                    }
                }
            }
        }
    }
}

@Composable private fun ComparisonChart(points: List<Pair<LocalDate, BigDecimal?>>, label: String) {
    val samples = remember(points) { points.mapNotNull { (day, amount) -> amount?.let { day to it } } }
    if (samples.size >= MIN_TREND_POINTS) {
        DatedInvestmentChart(points, label, " 个百分点", showZero = true) { it.signedInvestmentAmount() }
        return
    }
    if (samples.isEmpty()) {
        DataCaption("所选区间暂无可比较的${label}。")
        return
    }
    // Sparse comparisons are discrete observations. Missing benchmarks must never appear as zero.
    val scale = samples.maxOf { it.second.abs() }
    ShadowCard(padding = 16.dp) {
        Text("$label · ${samples.size} 批可比", style = MaterialTheme.typography.titleMedium)
        samples.asReversed().forEach { (day, value) ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(day.toString(), style = MaterialTheme.typography.bodyMedium)
                    Text(value.researchValue(" 个百分点"), style = MaterialTheme.typography.titleMedium,
                        color = investmentChangeColor(value))
                }
                PercentBar(value, scale)
            }
        }
        DataCaption("以提名日排列，中央刻度为 0 个百分点")
    }
}
