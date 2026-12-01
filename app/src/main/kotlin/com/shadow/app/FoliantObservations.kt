package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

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
                item { FolioRow("起始日期", selected.folioText("anchor_date") ?: "待补") }
                item { FolioRow("计划日历", when (selected.folioText("schedule_status")) {
                    "ready" -> "已就绪"; "needs_anchor" -> "待补起始日期"; "pending_calendar","needs_calendar" -> "待交易日历"; else -> "待核对"
                }) }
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
                        FolioRow(row.folioText("name") ?: row.getString("code"), row.getString("code") + " · " + row.scheduleLabel(),
                            row.folioValue("amount", " 元") + if (row.planEnabled()) " · 执行中" else " · 已停用") {
                            open("plan/" + row.getLong("id"))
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
    FolioRow(row.folioText("name") ?: row.folioText("code").orEmpty(), listOfNotNull(
        scheduled?.let { "计划日 $it" }, execution?.takeIf { it != scheduled }?.let { "执行日 $it" }).joinToString(" · "),
        row.folioValue("amount", " 元") + " · " + status, open)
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
        items(rows) { row ->
            val title = listOfNotNull(row.folioText("name"), row.folioText("symbol")).joinToString(" · ")
            FolioRow(title, row.folioText("reason"), listOfNotNull(row.folioText("action_cn"),
                if (row.opt("price_actionable") == false) "报价条件未满足" else null).joinToString(" · ").ifBlank { null })
        }
    }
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
                FilterChip(values, { values = true }, label = { Text("历史净值") })
                FilterChip(!values, { values = false }, label = { Text("基金流水") })
            }
        }
        item { Text(if (values) "最近 ${rows.size} 次已存净值" else
            "最近 ${rows.size} 笔 · 共 ${result.folioValue("transaction_count")} 笔", style = MaterialTheme.typography.labelLarge) }
        if (rows.isEmpty()) item { Text(if (values) "尚无已保存的净值。" else "这只基金暂无流水。") }
        items(rows) { row ->
            if (values) FolioRow(row.folioText("nav_date") ?: "日期待核对",
                "单位净值 " + row.folioValue("unit_nav", places = 6),
                row.folioText("acc_nav")?.let { "累计净值 " + row.folioValue("acc_nav", places = 6) })
            else {
                val whenRecorded = row.folioText("confirmation_date") ?: row.folioText("trade_date")
                val facts = listOfNotNull(row.folioText("amount")?.let { "金额 " + row.folioValue("amount", " 元") },
                    row.folioText("shares")?.let { "份额 " + row.folioValue("shares", places = 6) },
                    row.folioText("fee")?.let { "费用 " + row.folioValue("fee", " 元") })
                FolioRow(listOfNotNull(whenRecorded, row.folioText("txn_type")).joinToString(" · "),
                    facts.joinToString(" · "), if (row.folioText("history_status") == "legacy_unverified") "历史流水 · 尚未核验" else null)
            }
        }
    }
}
