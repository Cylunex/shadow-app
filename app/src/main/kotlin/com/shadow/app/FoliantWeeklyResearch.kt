package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shadow.app.life.DataCaption
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

@Composable internal fun WeeklyNavigator(week: String, change: (String) -> Unit) {
    val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
    val current = today.with(DayOfWeek.MONDAY)
    val start = if (week.isBlank()) current else LocalDate.parse(week).with(DayOfWeek.MONDAY)
    val end = start.plusDays(6)
    var picking by rememberSaveable { mutableStateOf(false) }
    var future by rememberSaveable(week) { mutableStateOf(false) }
    fun select(date: LocalDate) {
        val monday = date.with(DayOfWeek.MONDAY)
        future = monday > current
        if (!future) change(if (monday == current) "" else monday.toString())
    }
    if (picking) ShadowDatePicker(if (start == current) today else start, { picking = false }, { today }, ::select)
    Column {
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, border = shadowCardBorder()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ select(start.minusWeeks(1)) }) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "上一周")
                }
                TextButton({ picking = true }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                    MarkIcon(Mark.Calendar, Modifier.size(18.dp), tint = Mark.Investment.ink)
                    Spacer(Modifier.width(6.dp))
                    val range = "${start.monthValue}/${start.dayOfMonth} – ${end.monthValue}/${end.dayOfMonth}"
                    Text(if (start == current) "本周" else range, color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center)
                }
                IconButton({ select(start.plusWeeks(1)) }, enabled = start < current) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "下一周")
                }
            }
        }
        if (future) DataCaption("请选择本周或更早的日期")
    }
}

private val researchStates = mapOf(
    "missing_capsule" to "缺冻结决策", "no_packet" to "未建盲提名任务", "missing_input" to "输入缺失或不可用",
    "pending" to "等待领取", "claimed" to "研究中", "expired" to "超时未收到结果", "multiple_versions" to "同批多版本，暂停比较",
    "manifest_mismatch" to "冻结数据版本不符", "abstained" to "已放弃提名", "late_or_backfilled" to "晚到或历史补算",
    "empty_control" to "正式组与盲选池无交集", "awaiting_window" to "等待五日窗口或交易日历",
    "awaiting_labels" to "价格标签待齐", "different_basis" to "区间或口径不同", "paired" to "五日价格可比",
)
private val researchFields = mapOf(
    "symbol" to "代码", "industry" to "行业", "close" to "收盘价", "state" to "状态", "roe" to "净资产收益率",
    "net_profit_growth_pct" to "净利润增长率", "debt_ratio" to "负债率", "cash_quality" to "现金质量",
    "ret_60" to "60 日收益", "pe_ttm" to "滚动市盈率", "pb" to "市净率", "ma60_slope" to "60 日均线斜率",
    "persistence_60" to "60 日持续性", "above_ma60" to "高于 60 日均线", "range_pos_60" to "60 日区间位置",
    "average_amount_20" to "20 日均成交额", "max_drawdown_60" to "60 日最大回撤", "volatility_60" to "60 日波动率",
    "volume_5_vs_60" to "5 日 / 60 日成交量", "amount_5_vs_60" to "5 日 / 60 日成交额",
    "volume_20_vs_60" to "20 日 / 60 日成交量", "amount_20_vs_60" to "20 日 / 60 日成交额",
    "eligible_count" to "符合条件", "sample_count" to "样本数", "complete_count" to "完整数", "prefilter" to "预筛规则",
)

@Composable internal fun WeeklyResearchPage(report: JSONObject, openStock: (String) -> Unit) {
    val batches = remember(report) { report.folioRows("batches") }
    val summary = report.optJSONObject("summary")
    val model = report.optJSONObject("formal_model")
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            ShadowCard(padding = 16.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                Text("Losna 周度研究对照", style = MaterialTheme.typography.titleLarge)
                DataCaption("${report.folioText("start") ?: "—"} 至 ${report.folioText("end") ?: "—"} · ${batches.size} 个正式批次")
                if (summary != null && batches.isNotEmpty()) {
                    FolioMetrics("盲提名" to "${summary.folioNumber("nominated").investmentText()} 项",
                        "正式 TOP15 之外" to "${summary.folioNumber("outside_formal").investmentText()} 项")
                    DataCaption("${summary.folioNumber("with_source").investmentText()} 项提名附有冻结事实")
                    ShadowRowDivider()
                    CoverageBar("五日价格可比", summary, "price_pairs", batches.size, ShadowTone.Cyan)
                    CoverageBar("首日含费可比", summary, "net_pairs", batches.size, ShadowTone.Purple)
                }
            }
        }
        if (batches.isEmpty()) item { ShadowEmptyState(Mark.Investment, "本周没有已发布的正式选股批次。") }
        items(batches, key = { it.getString("run_id") }) { batch -> WeeklyBatch(batch, openStock) }
        if (model != null) item {
            val net = model.folioNumber("net_return_pct").takeIf { model.folioText("status") == "verified" }
            ShadowCard(padding = 16.dp) {
                Text("正式连续模型账户", style = MaterialTheme.typography.titleMedium)
                DataCaption("截至 ${model.folioText("trade_date") ?: "—"} · ${if (model.folioText("status") == "verified") "已核净值" else "参考净值"}")
                FolioMetrics("建账后含费回报" to net.researchValue(empty = "待核"),
                    "累计模拟费用（元）" to (model.folioNumber("fees_paid")?.investmentAmount() ?: "待核"),
                    changes = mapOf("建账后含费回报" to net))
            }
        }
        item {
            DataCaption("盲提名与同池正式组按证券等权比较。只在双方五日标签完整、区间和版本一致时计算差值。首日模拟已扣买入费用，未计未来卖出费用。")
            report.folioText("as_of")?.let { DataCaption("依据截至 $it 的记录") }
        }
    }
}

@Composable private fun CoverageBar(label: String, summary: JSONObject, key: String, total: Int, tone: ShadowTone) {
    val count = summary.folioNumber(key)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text("${count.investmentText()} / $total 批", style = MaterialTheme.typography.labelLarge, color = tone.ink)
        }
        if (count != null) ShadowGoalBar(count.toFloat() / total, tone.ink)
    }
}

@Composable private fun WeeklyBatch(batch: JSONObject, openStock: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = batch.folioText("state") ?: "未知"
    val pair = batch.optJSONObject("paper_pair")
    val priceGap = batch.folioNumber("difference_pp").takeIf { state == "paired" }
    val netGap = pair?.folioNumber("difference_pp").takeIf { pair?.folioText("status") == "marked" }
    ShadowCard(padding = 16.dp) {
        ShadowSplitRow(leading = { Text(batch.folioText("date") ?: "—", style = MaterialTheme.typography.titleMedium) },
            trailing = { Text(researchStates[state] ?: state, style = MaterialTheme.typography.labelLarge,
                color = if (priceGap != null) ShadowTone.Cyan.ink else ShadowTone.Gold.ink) })
        FolioMetrics("五日价格差" to priceGap.researchValue(" 个百分点", "暂无对照"),
            "首日含费净值差" to netGap.researchValue(" 个百分点", "暂无对照"),
            changes = mapOf("五日价格差" to priceGap, "首日含费净值差" to netGap))
        DataCaption("盲提名减同池正式组")
        TextButton({ expanded = !expanded }) { Text(if (expanded) "收起批次" else "查看批次") }
        if (expanded) {
            DataCaption("批次 ${batch.folioText("run_id")} · 盲选任务 ${batch.folioNumber("packets").investmentText()} 个")
            val symbols = batch.researchTexts("control_symbols")
            batch.folioNumber("pool_count")?.let { DataCaption("冻结池 $it 只 · 正式组 ${symbols.size} 只") }
            if (symbols.isNotEmpty()) DataCaption("同池正式组 ${symbols.joinToString("、")}")
            if (priceGap != null) {
                val dates = batch.optJSONObject("blind")?.researchTexts("basis").orEmpty()
                if (dates.size >= 2) DataCaption("价格区间 ${dates[0]} 至 ${dates[1]}")
            }
            for ((arm, label) in listOf("blind" to "盲提名", "formal" to "同池正式组")) {
                val group = batch.optJSONObject(arm) ?: continue
                val value = group.folioNumber("mean_pct").takeIf { priceGap != null }
                val coverage = "${group.folioNumber("matured").investmentText()}/${group.folioNumber("total").investmentText()}"
                DataCaption("$label · 五日价格覆盖 $coverage 只" + if (value == null) "" else " · 均值 ${value.researchValue()}")
            }
            for (review in batch.folioRows("reviews")) {
                ShadowRowDivider()
                WeeklyReview(review, openStock)
            }
            ShadowRowDivider()
            Text("首日含费模拟", style = MaterialTheme.typography.titleSmall)
            if (pair == null) DataCaption("该批未在下一次可执行开盘前锁定两组模拟目标。")
            else PaperPair(pair)
            batch.folioText("next_check")?.let { DataCaption("下次核查 · $it") }
        }
    }
}

@Composable private fun WeeklyReview(review: JSONObject, openStock: (String) -> Unit) {
    val symbol = review.folioText("symbol") ?: return
    val evidence = review.folioRows("evidence")
    var factsOpen by rememberSaveable(symbol) { mutableStateOf(false) }
    ShadowRow(Mark.Investment, symbol, if (review.optBoolean("in_formal")) "与正式 TOP15 重合" else "正式 TOP15 之外",
        open = { openStock(symbol) })
    review.folioText("reason")?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    review.folioText("counterevidence")?.let { DataCaption("待核反证 · $it") }
    if (evidence.isNotEmpty()) {
        TextButton({ factsOpen = !factsOpen }) { Text(if (factsOpen) "收起冻结事实" else "查看冻结事实 · ${evidence.size} 条") }
        if (factsOpen) evidence.forEach { item ->
            val fact = item.optJSONObject("fact") ?: return@forEach
            Text("引用 ${item.folioText("id")?.take(12) ?: "—"}", color = ShadowTone.Purple.ink,
                style = MaterialTheme.typography.labelMedium)
            for (key in fact.keys()) {
                val value = fact.folioText(key) ?: continue
                DataCaption("${researchFields[key] ?: key} · $value")
            }
        }
    }
}

@Composable private fun PaperPair(pair: JSONObject) {
    val status = pair.folioText("status")
    DataCaption("${pair.folioText("entry_date") ?: "—"} 开盘尝试买入 · 每组起始 ${pair.folioNumber("initial_cash")?.investmentAmount() ?: "—"} 元")
    if (status != "marked") DataCaption(when (status) {
        "missing_facts" -> "行情、费用或权益信息待核 · " + pair.researchTexts("missing_symbols").joinToString("、")
        "pending_close" -> "等待原执行日收盘"
        "different_cost_rules" -> "费用假设不一致，暂停比较"
        "no_fills" -> "至少一组未成交，净值差待核"
        else -> "模拟结果待核"
    })
    for ((key, label) in listOf("blind" to "盲提名", "formal" to "同池正式组")) {
        val arm = pair.optJSONObject(key) ?: continue
        val filled = "${arm.folioNumber("filled").investmentText()}/${arm.folioNumber("total").investmentText()}"
        val value = arm.folioNumber("return_pct").takeIf { status == "marked" }
        DataCaption("$label · 成交 $filled 只 · 费用 ${arm.folioNumber("fees")?.investmentAmount() ?: "—"} 元" +
            if (value == null) "" else " · 回报 ${value.researchValue()}")
    }
}
