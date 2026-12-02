package com.shadow.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate

private fun JSONObject.scheduleLabel(): String {
    val day = optInt("day_of")
    val weekday = listOf("一","二","三","四","五","六","日").getOrNull(day - 1)
    return when (folioText("period")) {
        "daily" -> "每日"
        "weekly" -> weekday?.let { "每周$it" } ?: "每周"
        "biweekly" -> weekday?.let { "每两周 · 周$it" } ?: "每两周"
        "monthly" -> if (day in 1..31) "每月 ${day} 日" else "每月"
        else -> "周期待核对"
    }
}

private fun JSONObject.planEnabled() = folioText("enabled") in setOf("1", "true")

@Composable internal fun FundPlanPages(id: String, data: JSONObject, refresh: () -> Unit, open: (String) -> Unit, back: () -> Unit) {
    val plans = remember(data) { data.folioRows("plans") }
    val due = remember(data) { data.folioRows("pending") }
    var filter by rememberSaveable { mutableStateOf("全部") }
    val selected = if (id.isBlank()) null else plans.find { it.folioText("id") == id }
    LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { FolioHeading(if (id.isBlank()) "基金定投" else "定投详情", refresh) }
        when {
            id.isNotBlank() && selected == null -> item {
                Text("这项计划已不存在。")
                TextButton(onClick = back) { Text("返回") }
            }
            selected != null -> {
                item { FolioBanner(selected.folioText("name") ?: selected.getString("code"), selected.folioValue("amount", " 元"),
                    listOf(selected.getString("code"), selected.scheduleLabel(), if (selected.planEnabled()) "执行中" else "已停用")) }
                item {
                    val calendar = when (selected.folioText("schedule_status")) {
                        "ready" -> "已就绪"
                        "needs_anchor" -> "待补起始日期"
                        "pending_calendar", "needs_calendar" -> "待交易日历"
                        else -> "待核对"
                    }
                    FolioMetrics("起始日期" to (selected.folioText("anchor_date") ?: "待补"), "计划日历" to calendar)
                }
                item { Text("待确认期次", style = MaterialTheme.typography.titleLarge) }
                val rows = due.filter { it.folioText("plan_id") == id }
                if (rows.isEmpty()) item { Text("暂无待确认期次。") }
                items(rows) { row -> InstallmentRow(row) }
            }
            else -> {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (name in listOf("全部", "执行中", "待确认")) {
                            FilterChip(filter == name, { filter = name }, label = { Text(name) })
                        }
                    }
                }
                item {
                    FolioMetrics("执行中计划" to "${plans.count { it.planEnabled() }} 项", "待确认期次" to "${due.size} 期")
                }
                if (filter == "待确认") {
                    if (due.isEmpty()) item { Text("暂无待确认期次。") }
                    items(due) { row ->
                        val parent = plans.find { it.folioText("id") == row.folioText("plan_id") }
                        InstallmentRow(row, if (parent == null) null else ({ open("plan/" + parent.getLong("id")) }))
                    }
                } else {
                    val rows = if (filter == "全部") plans else plans.filter { it.planEnabled() }
                    if (rows.isEmpty()) item { Text(if (filter == "全部") "暂无定投计划。" else "暂无执行中的计划。") }
                    items(rows, key = { it.getLong("id") }) { row ->
                        Card(onClick = { open("plan/" + row.getLong("id")) }, modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FolioBadge(row.scheduleLabel(), row.planEnabled())
                                    Text(if (row.planEnabled()) "执行中" else "已停用", style = MaterialTheme.typography.labelLarge)
                                }
                                Text(row.folioText("name") ?: row.getString("code"), style = MaterialTheme.typography.titleMedium)
                                Text(row.getString("code"), style = MaterialTheme.typography.bodySmall)
                                Text("每期 " + row.folioValue("amount", " 元"), style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun InstallmentRow(row: JSONObject, open: (() -> Unit)? = null) {
    val scheduled = row.folioText("scheduled_date")
    val execution = row.folioText("execution_date")
    val status = if (row.folioText("status") == "partial") "部分确认" else "待确认"
    val action = if (open == null) Modifier else Modifier.clickable(onClick = open)
    Surface(Modifier.fillMaxWidth().then(action), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            execution?.let { FolioBadge("执行日 $it") }
            if (scheduled != null && scheduled != execution) Text("原计划 $scheduled", style = MaterialTheme.typography.bodySmall)
            Text(row.folioText("name") ?: row.folioText("code").orEmpty(), style = MaterialTheme.typography.titleMedium)
            Text(row.folioValue("amount", " 元") + " · " + status, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable internal fun IntradayPage(data: JSONObject, refresh: () -> Unit) {
    val groups = linkedMapOf("holdings" to "持仓", "formal_top5" to "正式候选", "formal_top15_watch" to "观察名单")
    var group by rememberSaveable { mutableStateOf("holdings") }
    val rows = remember(data, group) { data.folioRows(group) }
    LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { FolioHeading("盘中观察", refresh) }
        item {
            val status = when (data.folioText("status")) {
                "complete" -> "已生成"; "degraded","partial" -> "数据不全"; "missing" -> "暂无快照"; else -> "快照暂不可用"
            }
            FolioBanner("最近一次盘中快照", data.folioText("trade_date") ?: status,
                listOfNotNull(if (data.folioText("trade_date") != null) status else null,
                    data.folioText("generated_at")?.let { "生成于 " + it.replace('T',' ') }))
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                groups.forEach { (key, label) -> FilterChip(group == key, { group = key }, label = { Text(label) }) }
            }
        }
        if (rows.isEmpty()) item { Text("这份快照没有${groups[group]}记录。") }
        val observations = rows.groupBy { it.folioText("action_cn") ?: "状态未提供" }
        for ((action, section) in observations) {
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FolioBadge(action, section.any { it.opt("price_actionable") == true })
                    Text("${section.size} 只", style = MaterialTheme.typography.labelLarge)
                }
            }
            items(section) { row ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(listOfNotNull(row.folioText("name"), row.folioText("symbol")).joinToString(" · "),
                        style = MaterialTheme.typography.titleMedium)
                    row.folioText("reason")?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (row.opt("price_actionable") == false) Text("报价条件未满足", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
    }
}

private enum class FundSeries(val kind: String, val field: String, val label: String, val suffix: String) {
    Nav("confirmed", "unit_nav", "单位净值", ""),
    Income("accounting_reference", "income_per_10000", "每万份收益", " 元"),
    Yield("accounting_reference", "yield_7d", "七日年化收益率", "%"),
}

internal fun JSONObject.navLabel() = when (folioText("unit_nav_kind")) {
    "confirmed" -> "单位净值"
    "accounting_reference" -> "会计参考值"
    else -> "已存披露值（口径未注明）"
}

private fun JSONObject.disclosedNumber(field: String) = when (field) {
    "nav", "unit_nav" -> folioNumber("reported_unit_nav") ?: folioNumber(field)
    "acc_nav" -> folioNumber("reported_acc_nav") ?: folioNumber(field)
    else -> folioNumber(field)
}

internal fun JSONObject.disclosureText(field: String, suffix: String = "") =
    disclosedNumber(field)?.let { it.toPlainString() + suffix } ?: "未披露"

@Composable private fun FundChart(rows: List<JSONObject>) {
    val series = remember(rows) {
        FundSeries.entries.filter { metric -> rows.count { it.folioText("unit_nav_kind") == metric.kind && it.disclosedNumber(metric.field) != null } > 1 }
    }
    if (series.isEmpty()) return
    var choice by rememberSaveable { mutableStateOf("") }
    val active = series.firstOrNull { it.name == choice } ?: series.first()
    if (series.size > 1) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            series.forEach { metric ->
                FilterChip(active == metric, { choice = metric.name }, label = { Text(metric.label) })
            }
        }
    }
    val points = remember(rows, active) {
        rows.mapNotNull { row ->
            val day = runCatching { LocalDate.parse(row.folioText("nav_date")) }.getOrNull()
            day?.let { it to row.disclosedNumber(active.field).takeIf { row.folioText("unit_nav_kind") == active.kind } }
        }.sortedBy { it.first }
    }
    if (points.count { it.second != null } > 1) {
        Text(active.label + "走势", style = MaterialTheme.typography.titleMedium)
        DatedInvestmentChart(points, active.label, active.suffix)
    }
}

@Composable private fun FundDisclosureRow(row: JSONObject) {
    Text(row.folioText("nav_date") ?: "日期待核对", style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (row.folioText("unit_nav_kind") == "accounting_reference") {
        FolioMetrics("每万份收益（元）" to row.disclosureText("income_per_10000"),
            "七日年化收益率" to row.disclosureText("yield_7d", "%"))
        Text("会计参考值 " + row.disclosureText("unit_nav"), style = MaterialTheme.typography.bodySmall)
    } else {
        Text(row.navLabel() + " " + row.disclosureText("unit_nav"), style = MaterialTheme.typography.titleMedium)
    }
    if (row.disclosedNumber("acc_nav") != null) {
        val label = if (row.folioText("unit_nav_kind") == "confirmed") "累计净值" else "累计栏原值"
        Text(label + " " + row.disclosureText("acc_nav"), style = MaterialTheme.typography.bodyMedium)
    }
    HorizontalDivider()
}

@Composable internal fun FundHistoryPage(result: JSONObject, code: String, refresh: () -> Unit) {
    if (result.folioText("code") != code) {
        Text("基金代码已变化，请返回持仓重新选择。", Modifier.padding(18.dp))
        return
    }
    var values by rememberSaveable { mutableStateOf(true) }
    val rows = remember(result, values) { result.folioRows(if (values) "navs" else "transactions") }
    LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { FolioHeading("基金历史 · $code", refresh) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(values, { values = true }, label = { Text("历史披露") })
                FilterChip(!values, { values = false }, label = { Text("基金流水") })
            }
        }
        item { Text(if (values) "最近 ${rows.size} 次已存披露" else
            "最近 ${rows.size} 笔 · 共 ${result.folioValue("transaction_count")} 笔", style = MaterialTheme.typography.labelLarge) }
        if (values && rows.isNotEmpty()) item { Column { FundChart(rows) } }
        if (rows.isEmpty()) item { Text(if (values) "尚无已保存的披露。" else "这只基金暂无流水。") }
        items(rows) { row ->
            if (values) {
                FundDisclosureRow(row)
            } else {
                val day = row.folioText("confirmation_date") ?: row.folioText("trade_date")
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.folioText("txn_type")?.let { FolioBadge(it) }
                            day?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                        }
                        row.folioNumber("amount")?.let { Text(row.folioValue("amount", " 元"), style = MaterialTheme.typography.titleLarge) }
                        val legs = listOfNotNull(row.folioNumber("shares")?.let { "份额 " + row.folioValue("shares", places = 6) },
                            row.folioNumber("nav")?.let { "成交净值 " + row.folioValue("nav", places = 6) },
                            row.folioNumber("fee")?.let { "费用 " + row.folioValue("fee", " 元") })
                        if (legs.isNotEmpty()) Text(legs.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                        if (row.folioText("history_status") == "legacy_unverified") Text("历史流水 · 尚未核验",
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
