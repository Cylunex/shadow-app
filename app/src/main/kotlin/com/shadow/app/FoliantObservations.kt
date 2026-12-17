package com.shadow.app

import com.shadow.app.life.DataCaption

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate
import java.math.BigDecimal
import java.math.RoundingMode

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

internal fun JSONObject.planUnit() = if (folioText("currency_source") == "invalid") "（币种待核对）" else fundUnit()

private fun JSONObject.planEnabled() = folioText("enabled") in setOf("1", "true")

@Composable internal fun FundPlanPages(id: String, data: JSONObject, open: (String) -> Unit, back: () -> Unit,
    feedback: String? = null, dismissFeedback: () -> Unit = {}, choose: ((FundOccurrenceSelection) -> Unit)? = null) {
    val plans = remember(data) { data.folioRows("plans") }
    val plansById = remember(plans) { plans.associateBy { it.getString("id") } }
    val due = remember(data) { data.folioRows("pending") }
    var filter by rememberSaveable { mutableStateOf(if (due.isNotEmpty()) "待确认" else "全部") }
    val filters = listOf("全部", "执行中", "待确认")
    val position = filters.associateWith { name -> key(name) { rememberLazyListState() } }
    val detailPosition = key(id) { rememberLazyListState() }
    val selected = if (id.isBlank()) null else plans.find { it.folioText("id") == id }
    LazyColumn(state = if (id.isBlank()) position.getValue(filter) else detailPosition,
        contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (feedback != null) item(key = "fund-occurrence-feedback") {
            ShadowCard(padding = 12.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { DataCaption(feedback) }
                    TextButton(onClick = dismissFeedback) { Text("关闭提示") }
                }
            }
        }
        if ((plans + due).any { it.folioText("currency_source") == "legacy_default" }) {
            item { DataCaption("未记录扣款币种的计划或期次按人民币显示。") }
        }
        when {
            id.isNotBlank() && selected == null -> item {
                Text("这项计划已不存在。")
                TextButton(onClick = back) { Text("返回") }
            }
            selected != null -> {
                item {
                    val calendar = when (selected.folioText("schedule_status")) {
                        "ready" -> "已就绪"
                        "needs_anchor" -> "待补起始日期"
                        "pending_calendar", "needs_calendar" -> "待交易日历"
                        else -> "待核对"
                    }
                    val enabled = selected.planEnabled()
                    ShadowCard(padding = 16.dp) {
                        ShadowSplitRow(leading = {
                            FundPlanIdentity(selected.folioText("name"), selected.folioText("code"))
                            Text(selected.scheduleLabel(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }, trailing = {
                            Text(selected.folioValue("amount", " ${selected.planUnit()}"), style = MaterialTheme.typography.headlineSmall)
                            FolioBadge(if (enabled) "执行中" else "已停用", enabled)
                        })
                        HorizontalDivider(thickness = .5.dp)
                        FolioMetrics("起始日期" to (selected.folioText("anchor_date") ?: "待补"), "计划日历" to calendar)
                    }
                }
                item { Text("待确认期次", style = MaterialTheme.typography.titleLarge) }
                val rows = due.filter { it.folioText("plan_id") == id }
                if (rows.isEmpty()) item { ShadowEmptyState(Mark.Investment, "暂无待确认期次。") }
                installmentAgenda(rows, plansById, choose = choose)
            }
            else -> {
                item {
                    ShadowChipRow {
                        for (name in filters) {
                            ShadowFilterChip(filter == name, { filter = name }, label = { Text(name) },
                                leadingIcon = if (name == "待确认" && due.isNotEmpty()) ({ Text(due.size.toString()) }) else null)
                        }
                    }
                }
                item {
                    ShadowCard(padding = 4.dp) {
                        FolioMetrics("执行中计划" to "${plans.count { it.planEnabled() }} 项", "待确认期次" to "${due.size} 期")
                    }
                }
                if (filter == "待确认") {
                    if (due.isEmpty()) item { ShadowEmptyState(Mark.Investment, "暂无待确认期次。") }
                    installmentAgenda(due, plansById, choose) { plan -> open("plan/" + plan.getLong("id")) }
                } else {
                    val rows = if (filter == "全部") plans else plans.filter { it.planEnabled() }
                    if (rows.isEmpty()) item { ShadowEmptyState(Mark.Investment,
                        if (filter == "全部") "暂无定投计划。" else "暂无执行中的计划。") }
                    items(rows, key = { it.getLong("id") }) { row ->
                        ShadowCard(onClick = { open("plan/" + row.getLong("id")) }, padding = 16.dp) {
                            val enabled = row.planEnabled()
                            ShadowSplitRow(leading = {
                                FundPlanIdentity(row.folioText("name"), row.folioText("code"))
                                Text(row.scheduleLabel(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                when (row.folioText("schedule_status")) {
                                    "needs_anchor" -> DataCaption("待补起始日期")
                                    "pending_calendar", "needs_calendar" -> DataCaption("待交易日历")
                                }
                            }, trailing = {
                                Text("每期 " + row.folioValue("amount", " ${row.planUnit()}"), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                                FolioBadge(if (enabled) "执行中" else "已停用", enabled)
                            })
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.installmentAgenda(rows: List<JSONObject>, plans: Map<String, JSONObject>,
    choose: ((FundOccurrenceSelection) -> Unit)?, openPlan: ((JSONObject) -> Unit)? = null) {
    val days = rows.groupBy { it.folioText("execution_date") }.entries.sortedBy { it.key ?: "\uffff" }
    for ((day, scheduled) in days) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FolioBadge(day?.let { "执行日 $it" } ?: "执行日待定", accent = true)
                Text("${scheduled.size} 期", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(scheduled, key = { it.folioText("occurrence_id") ?: it.toString() }) { row ->
            val code = row.folioText("code")
            val plan = plans[row.folioText("plan_id")]?.takeIf { code == null || code == it.folioText("code") }
            InstallmentRow(row, plan, if (plan != null && openPlan != null) ({ openPlan(plan) }) else null, choose)
        }
    }
}

@Composable private fun FundPlanIdentity(name: String?, code: String?) {
    Text(name ?: code ?: "基金未注明", style = MaterialTheme.typography.titleMedium)
    if (code != null && name != null && code != name) {
        Text(code, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun InstallmentRow(row: JSONObject, plan: JSONObject?, open: (() -> Unit)?,
    choose: ((FundOccurrenceSelection) -> Unit)?) {
    val scheduled = row.folioText("scheduled_date")
    val execution = row.folioText("execution_date")
    val status = if (row.folioText("status") == "partial") "部分确认" else "待确认"
    ShadowCard(onClick = open, padding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            FundPlanIdentity(row.folioText("name") ?: plan?.folioText("name"), row.folioText("code") ?: plan?.folioText("code"))
            Text(row.folioValue("amount", " ${row.planUnit()}") + " · " + status, style = MaterialTheme.typography.bodyLarge)
            if (scheduled != null && scheduled != execution) Text("原计划 $scheduled", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            row.folioNumber("confirmed_amount")?.takeIf { it.signum() > 0 }?.let {
                DataCaption("已确认 ${it.investmentAmount()} ${row.planUnit()}")
            }
            val target = remember(row) { row.fundOccurrenceTarget() }
            if (choose != null && target != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (action in target.actions) TextButton(onClick = { choose(FundOccurrenceSelection(target, action)) }) { Text(action.title) }
            }
        }
    }
}

@Composable internal fun IntradayPage(data: JSONObject, openStock: ((String) -> Unit)? = null) {
    val groups = linkedMapOf("holdings" to "持仓股", "formal_top5" to "正式候选", "formal_top15_watch" to "观察名单")
    var group by rememberSaveable { mutableStateOf("holdings") }
    val rows = remember(data, group) { data.folioRows(group) }
    var unpricedOnly by rememberSaveable(group) { mutableStateOf(false) }
    val unpriced = remember(rows) { rows.filter { it.opt("price_actionable") == false } }
    val visible = if (unpricedOnly && unpriced.isNotEmpty()) unpriced else rows
    val positions = groups.keys.associateWith { name -> key(name) { rememberLazyListState() } }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).padding(top = 8.dp), state = positions.getValue(group),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                val status = when (data.folioText("status")) {
                    "complete" -> "已生成"; "degraded","partial" -> "数据不全"; "missing" -> "暂无快照"; else -> "快照暂不可用"
                }
                ShadowCard {
                    Text("最近一次盘中快照", style = MaterialTheme.typography.titleMedium)
                    val date = data.folioText("trade_date")
                    if (date != null) Text(date, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    data.folioText("generated_at")?.let { stamp ->
                        Text("生成于 " + TradeTime.parse(stamp).overviewTime(fallback = stamp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((key, label) in groups) ShadowFilterChip(group == key, { group = key }, compact = true,
                            label = { Text(label, style = MaterialTheme.typography.labelMedium) })
                    }
                    if (unpriced.isNotEmpty()) TextButton(onClick = { unpricedOnly = !unpricedOnly }) {
                        Text(if (unpricedOnly) "显示全部 · ${rows.size}" else "报价条件未满足 · ${unpriced.size}")
                    }
                }
            }
            if (rows.isEmpty()) item { ShadowEmptyState(Mark.Investment, "这份快照没有${groups[group]}记录。") }
            val observations = visible.groupBy { it.folioText("action_cn") ?: "状态未提供" }
            for ((action, section) in observations) {
                item {
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("$action · ${section.size} 只", style = MaterialTheme.typography.titleSmall)
                    }
                }
                items(section) { row ->
                    val open = row.folioText("symbol")?.let { symbol -> openStock?.let { { it(symbol) } } }
                    ShadowCard(onClick = open, onClickLabel = "查看证券记录", padding = 14.dp) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.folioText("name")?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                            row.folioText("symbol")?.let { Text(it, style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        row.folioText("reason")?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        if (row.opt("price_actionable") == false && !unpricedOnly) {
                            Text("报价条件未满足", color = Mark.Money.ink, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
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

private fun BigDecimal.unitNavText() = setScale(4, RoundingMode.HALF_UP).toPlainString()

internal fun JSONObject.disclosureText(field: String, suffix: String = "") =
    disclosedNumber(field)?.let {
        val fixedNav = folioText("unit_nav_kind") == "confirmed" && field in setOf("nav", "unit_nav", "acc_nav")
        (if (fixedNav) it.unitNavText() else it.toPlainString()) + suffix
    } ?: "未披露"

@Composable private fun FundChart(rows: List<JSONObject>) {
    val history = remember(rows) {
        val dated = rows.mapNotNull { row ->
            runCatching { LocalDate.parse(row.folioText("nav_date")) }.getOrNull()?.let { it to row }
        }.distinctBy { it.first }.sortedBy { it.first }
        FundSeries.entries.associateWith { metric ->
            dated.map { (day, row) ->
                day to row.takeIf { it.folioText("unit_nav_kind") == metric.kind }?.disclosedNumber(metric.field)
            }
        }
    }
    val series = history.keys.filter { metric -> history.getValue(metric).count { it.second != null } >= MIN_TREND_POINTS }
    if (series.isEmpty()) {
        if (history.values.any { points -> points.any { it.second != null } }) DataCaption("记录不足，暂不绘图")
        return
    }
    var choice by rememberSaveable { mutableStateOf("") }
    val active = series.firstOrNull { it.name == choice } ?: series.first()
    if (series.size > 1) {
        ShadowChipRow {
            series.forEach { metric ->
                ShadowFilterChip(active == metric, { choice = metric.name }, label = { Text(metric.label) })
            }
        }
    }
    Text(active.label + "走势", style = MaterialTheme.typography.titleMedium)
    DatedInvestmentChart(history.getValue(active), active.label, active.suffix) {
        if (active == FundSeries.Nav) it.unitNavText() else it.toPlainString()
    }
}

@Composable private fun FundDisclosureRow(row: JSONObject) {
    val numberStyle = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
    val unitNav = row.disclosureText("unit_nav")
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val navColor = if (row.disclosedNumber("unit_nav") == null) muted else ink
    val inset = Modifier.padding(horizontal = 16.dp)
    Text(row.folioText("nav_date") ?: "日期待核对", inset, style = MaterialTheme.typography.labelMedium,
        color = muted)
    if (row.folioText("unit_nav_kind") == "accounting_reference") {
        val readings = listOf("每万份收益（元）" to row.disclosureText("income_per_10000"),
            "七日年化收益率" to row.disclosureText("yield_7d", "%"))
        MetricGrid(readings, numberStyle, valueColors = readings.filter { it.second == "未披露" }.associate { it.first to muted })
        Text("会计参考值 $unitNav", inset, color = navColor, style = MaterialTheme.typography.bodySmall)
    } else if (row.folioText("unit_nav_kind") == "confirmed") {
        Row(Modifier.fillMaxWidth().then(inset), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(row.navLabel(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(unitNav, color = navColor, style = numberStyle)
        }
    } else {
        Text(row.navLabel() + " " + unitNav, inset, color = navColor, style = numberStyle)
    }
    if (row.disclosedNumber("acc_nav") != null) {
        val label = if (row.folioText("unit_nav_kind") == "confirmed") "累计净值" else "累计栏原值"
        Text(label + " " + row.disclosureText("acc_nav"), inset, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable internal fun FundHistoryPage(result: JSONObject, code: String, read: FoliantRead, onDenied: (com.shadow.bot.ApiFailure) -> Unit, holdingUnit: String? = null) {
    if (result.folioText("code") != code) {
        Text("基金代码已变化，请返回持仓重新选择。", Modifier.padding(18.dp))
        return
    }
    var values by rememberSaveable { mutableStateOf(true) }
    val source = remember(result, values) { result.folioRows(if (values) "navs" else "transactions") }
    val dates = remember(source) { source.associateWith { runCatching { LocalDate.parse(it.folioText("nav_date")) }.getOrNull() } }
    val latest = dates.values.filterNotNull().maxOrNull()
    val first = dates.values.filterNotNull().minOrNull()
    var customEnd by rememberSaveable(code) { mutableStateOf<LocalDate?>(null) }
    var days by rememberSaveable(code) { mutableIntStateOf(0) }
    val end = customEnd ?: latest
    val through = customEnd?.takeIf { values && first != null && result.optBoolean("navs_truncated") && it.minusDays(days - 1L) < first }
    var retry by remember(code, through) { mutableIntStateOf(0) }
    val history = key(retry) { datedHistory(result, through, "funds/$code/history", read, onDenied) }
    val rows = remember(source, end, days, values, history.page) {
        if (!values || days == 0 || end == null) source else {
            val range = end.minusDays(days - 1L)..end
            if (through == null) source.filter { row -> dates[row]?.let { it in range } == true }
            else history.page?.folioRows("navs").orEmpty().filter { row ->
                runCatching { LocalDate.parse(row.folioText("nav_date")) in range }.getOrDefault(false)
            }
        }
    }
    val navPosition = rememberLazyListState()
    val tradePosition = rememberLazyListState()
    LazyColumn(state = if (values) navPosition else tradePosition, contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShadowFilterChip(values, { values = true }, label = { Text("历史披露") })
                    ShadowFilterChip(!values, { values = false }, label = { Text("基金流水") })
                }
                if (values && latest != null && end != null && first != null) {
                    TrendRangePicker(end, days, extra = mapOf(0 to "全部"), extraStart = first.takeIf { days == 0 },
                        presetEnd = latest) { date, n ->
                        customEnd = date.takeUnless { it == latest }
                        days = n
                    }
                    if (through == null && result.optBoolean("navs_truncated", source.size >= 90) && (days == 0 || end.minusDays(days - 1L) < first))
                        DataCaption("服务返回的披露最早到 $first，更早记录未载入")
                }
                if (history.page != null) Text(if (values) "区间内 ${rows.size} 次已存披露" else
                    "最近 ${rows.size} 笔 · 共 ${result.folioValue("transaction_count")} 笔", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (values && rows.isNotEmpty()) item { Column(Modifier.padding(bottom = 8.dp)) { FundChart(rows) } }
        if (history.page == null) item {
            if (history.error != null) {
                DataCaption(history.error)
                TextButton(onClick = { retry++ }) { Text("重试") }
                TextButton(onClick = { customEnd = null; days = 30 }) { Text("返回最近 30 天") }
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (rows.isEmpty()) item { ShadowEmptyState(Mark.Investment, if (values) (if (source.isEmpty()) "尚无已保存的披露。" else "所选区间暂无披露。") else "这只基金暂无流水。") }
        items(rows) { row ->
            if (values) {
                ShadowCard(padding = 0.dp) {
                    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FundDisclosureRow(row)
                    }
                }
            } else {
                val confirmed = row.folioText("confirmation_date")
                val traded = row.folioText("trade_date")
                ShadowCard(Modifier.padding(bottom = 6.dp), padding = 16.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.folioText("txn_type")?.let { FolioBadge(it) }
                            confirmed?.let { Text("确认 $it", style = MaterialTheme.typography.labelLarge) }
                            traded?.takeUnless { it == confirmed }?.let { Text("交易 $it", style = MaterialTheme.typography.labelLarge) }
                        }
                        // Older servers report CNY for every history response.
                        val unit = row.folioText("currency") ?: holdingUnit ?: result.fundUnit()
                        val fields = listOf("amount" to "金额（$unit）", "shares" to "份额", "nav" to "成交净值", "fee" to "费用（$unit）")
                            .mapNotNull { (key, label) -> row.folioNumber(key)?.let {
                                label to if (key == "amount" || key == "fee") it.investmentAmount() else it.investmentText()
                            } }
                        if (fields.isEmpty()) DataCaption("金额与份额未提供")
                        else FolioMetrics(*fields.toTypedArray())
                        if (row.folioText("history_status") == "legacy_unverified") Text("历史流水 · 尚未核验",
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
