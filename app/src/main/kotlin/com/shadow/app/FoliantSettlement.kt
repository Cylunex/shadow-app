package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.life.DataCaption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private val stageNames = mapOf(
    "target_pending" to "调仓待处理", "original_session_required" to "待回放原交易日",
    "execution_evidence" to "缺成交依据", "earlier_close_required" to "待补前序净值",
    "close_valuation" to "缺收盘估值", "unknown" to "原因待核实", "clear" to "无结算阻塞",
)
private val bookNames = mapOf(
    "fusion" to "融合 TOP15", "top5" to "最终 TOP5", "source:formal" to "正式 TOP15",
    "source:independent" to "独立研究", "source:wencai" to "问财", "stratum:score:high" to "高分组",
    "stratum:score:medium" to "中分组", "stratum:score:low" to "低分组", "pit_only" to "纯 PIT",
    "without_satellite" to "去本地五策略", "without_timing" to "去技术基因组", "low_turnover" to "低换手",
)
private val bookPrefixes = mapOf("stratum:industry:" to "行业", "stratum:market_regime:" to "市场状态",
    "strategy:" to "策略", "rerun:" to "重算")
private val fields = mapOf("close" to "收盘价", "open" to "开盘价", "previous_close" to "前收盘价",
    "volume" to "成交量", "limit_up" to "涨停价", "limit_down" to "跌停价", "corporate_action" to "权益事件",
    "execution_fact" to "成交依据", "execution_rules" to "交易规则", "suspension_status" to "停牌状态",
    "adjustment" to "复权口径", "trade_date" to "交易日")
private val states = mapOf("pending" to "等待结果", "filled" to "模拟成交", "partially_filled" to "部分成交",
    "unfilled" to "未成交", "expired" to "已过期", "registered" to "已登记", "evaluated" to "已评估",
    "failed" to "失败留档", "duplicate" to "重复实验", "budget_exhausted" to "预算耗尽", "retired" to "已退役")
private val hypothesisNames = mapOf("earnings_quality" to "盈利质量", "capital_persistence" to "资金持续性",
    "trend_exhaustion" to "趋势衰竭")

private fun JSONObject.bookTitle(): String {
    val id = folioText("baseline") ?: return "未命名组合"
    if (id.startsWith("policyarm:")) {
        val group = id.substringAfter(':').substringBefore(':')
        val code = id.substringAfterLast(':')
        val arm = mapOf("hold" to "维持", "incumbent" to "现行", "proposed" to "候选")[code] ?: code
        return "策略对比 · $arm · ${group.take(8)}"
    }
    bookPrefixes.forEach { (prefix, label) ->
        if (id.startsWith(prefix)) {
            val name = id.removePrefix(prefix)
            return "$label · ${bookNames[name] ?: name}"
        }
    }
    return bookNames[id] ?: id
}

internal fun JSONObject.researchTexts(key: String): List<String> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.opt(it) as? String }
}

private fun JSONObject.stage(): String = optJSONObject("blocker")?.let { it.folioText("stage") ?: "unknown" } ?: "clear"

internal class SettlementSummary(private val books: List<JSONObject>) {
    val total = books.size
    val pending = books.filter { it.optJSONObject("blocker") != null }
    val oldest = pending.mapNotNull { it.optJSONObject("blocker")?.folioText("trade_date") }.minOrNull()
    val counts = linkedMapOf("all" to total, "waiting" to pending.size) + books.groupingBy { it.stage() }.eachCount()
    fun matching(filter: String) = when (filter) {
        "all" -> books
        "waiting" -> pending
        else -> books.filter { it.stage() == filter }
    }
}

@Composable internal fun FoliantResearchPreview(refresh: Int = 0, open: (String) -> Unit) {
    val context = LocalContext.current
    val identity by FoliantClient.identityChanges.collectAsState()
    val revision by FoliantClient.ledgerRevision.collectAsState()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var summary by remember(identity, revision, resumed) { mutableStateOf<SettlementSummary?>(null) }
    val pending = LocalModuleRequests.current
    LaunchedEffect(identity, revision, resumed, refresh) {
        if (!resumed) return@LaunchedEffect
        try {
            val grant = FoliantClient.activeGrant(context) ?: return@LaunchedEffect
            val reader = FoliantBrowseReader(grant.mobileViews) { path, query ->
                FoliantClient.read(context, path, grant.generation, query)
            }
            val result = pending.trackModuleRead { reader.read("decision-loop", "") }
            summary = SettlementSummary(result.folioRows("model_books")).takeIf { it.total > 0 }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { summary = null } // The full page provides authorization and retry actions.
    }
    summary?.let { SettlementHeader(it) { open("settlement") } }
}

@Composable private fun SettlementHeader(summary: SettlementSummary, open: (() -> Unit)? = null) {
    val blocked = summary.pending.size
    ShadowCard(padding = 16.dp, onClick = open, onClickLabel = "查看模拟组合",
        color = MaterialTheme.colorScheme.surfaceContainer) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("模拟组合结算", style = MaterialTheme.typography.titleMedium)
            DataCaption("共 ${summary.total} 个组合")
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$blocked 个待结算", style = MaterialTheme.typography.titleLarge,
                color = if (blocked > 0) ShadowTone.Orange.ink else ShadowTone.Cyan.ink)
            Text("${summary.total - blocked} 个无阻塞", style = MaterialTheme.typography.titleLarge, color = ShadowTone.Cyan.ink)
        }
        ShadowGoalBar(blocked.toFloat() / summary.total, ShadowTone.Orange.ink,
            Modifier.semantics { contentDescription = "待结算占比" }, track = ShadowTone.Cyan.ink)
        summary.oldest?.let { DataCaption("最早待处理日 $it") }
    }
}

private const val booksPerPage = 8

@Composable internal fun SettlementPage(report: JSONObject) {
    val summary = remember(report) { SettlementSummary(report.folioRows("model_books")) }
    val orders = remember(report) { report.folioRows("model_orders") }
    val experiments = remember(report) { report.folioRows("experiments") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var showOrders by rememberSaveable { mutableStateOf(false) }
    var showExperiments by rememberSaveable { mutableStateOf(false) }
    val active = filter.takeIf { it in summary.counts } ?: "all"
    val matching = remember(summary, active) { summary.matching(active) }
    val pages = (matching.size + booksPerPage - 1) / booksPerPage
    val index = page.coerceIn(0, (pages - 1).coerceAtLeast(0))
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun turn(to: Int) {
        page = to
        scope.launch { list.scrollToItem(0) }
    }
    LaunchedEffect(active, index) {
        if (filter != active) filter = active
        if (page != index) page = index
    }
    LazyColumn(state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (summary.total == 0) item { ShadowEmptyState(Mark.Investment, "暂无模拟组合。") }
        else {
            item { SettlementHeader(summary) }
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    summary.counts.forEach { (key, count) ->
                        val label = when (key) {
                            "all" -> "全部"
                            "waiting" -> "待结算"
                            else -> stageNames[key] ?: key
                        }
                        ShadowFilterChip(active == key, { filter = key; page = 0 }, { Text("$label $count") })
                    }
                }
            }
            if (matching.isEmpty()) item { DataCaption("没有符合条件的组合。") }
            items(matching.drop(index * booksPerPage).take(booksPerPage), key = { it.getString("baseline") }) {
                SettlementBook(it)
            }
            if (pages > 1) item {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    TextButton({ turn(index - 1) }, enabled = index > 0) { Text("上一页") }
                    Text("${index + 1} / $pages")
                    TextButton({ turn(index + 1) }, enabled = index + 1 < pages) { Text("下一页") }
                }
            }
        }
        val capsule = report.optJSONObject("capsule")
        if (capsule != null) item {
            ShadowCard(padding = 16.dp) {
                Text(if (capsule.folioText("recording_mode") == "contemporaneous") "当时记录" else "历史补算",
                    style = MaterialTheme.typography.titleMedium)
                DataCaption("行情日期 ${capsule.folioText("market_as_of") ?: "—"}")
                DataCaption("最早执行 ${capsule.folioText("earliest_execution_at") ?: "待交易日确认"}")
            }
        }
        if (orders.isNotEmpty()) item {
            ShadowRow(Mark.Exchange, "独立批次模拟订单", "${orders.size} 组记录", expanded = showOrders, open = { showOrders = !showOrders })
        }
        if (showOrders) items(orders) { row ->
            val status = row.folioText("state") ?: "未知"
            ShadowCard(padding = 14.dp) {
                ShadowSplitRow(leading = { Text(row.bookTitle()) },
                    trailing = { Text("${states[status] ?: status} · ${row.folioNumber("count").investmentText()}") })
            }
        }
        if (experiments.isNotEmpty()) item {
            ShadowRow(Mark.Investment, "研究实验", "${experiments.size} 项", expanded = showExperiments, open = { showExperiments = !showExperiments })
        }
        if (showExperiments) items(experiments) { row ->
            val subject = row.folioText("hypothesis_id") ?: "未知假设"
            val state = row.folioText("state") ?: "未知"
            val evidence = row.optJSONObject("evidence")
            val bound = evidence?.folioNumber("conservative_lower_bound_pct")
            ShadowCard(padding = 14.dp) {
                Text("${hypothesisNames[subject] ?: subject} · ${states[state] ?: state}", style = MaterialTheme.typography.titleMedium)
                FolioMetrics("有效样本" to evidence?.folioNumber("effective_samples").investmentText(),
                    "净超额下界" to bound.researchValue(), changes = mapOf("净超额下界" to bound))
            }
        }
    }
}

@Composable private fun SettlementBook(book: JSONObject) {
    val blocker = book.optJSONObject("blocker")
    val stage = book.stage()
    val performance = book.optJSONObject("period_performance")
    val pending = book.optJSONObject("pending_targets")
    val net = performance?.folioNumber("net_return_pct")
    val drawdown = performance?.folioNumber("max_drawdown_pct")
    val missing = blocker?.optJSONObject("missing")
    val date = blocker?.folioText("trade_date")
    var expanded by rememberSaveable(stage, date) { mutableStateOf(false) }
    ShadowCard(padding = 16.dp) {
        ShadowSplitRow(leading = { Text(book.bookTitle(), style = MaterialTheme.typography.titleMedium) }, trailing = {
            Text(stageNames[stage] ?: stage, color = if (blocker == null) ShadowTone.Cyan.ink else ShadowTone.Orange.ink,
                style = MaterialTheme.typography.labelLarge)
        })
        if (blocker != null) {
            val due = pending?.folioNumber("due").investmentText()
            DataCaption("待处理日 ${date ?: "待确认"} · 到期调仓 $due 项")
        } else {
            val last = book.optJSONObject("latest")?.folioText("trade_date") ?: "—"
            DataCaption("最近记账 $last · 最近核验 ${performance?.folioText("latest_verified_date") ?: "—"}")
        }
        val scheduled = listOfNotNull(
            pending?.folioNumber("not_due")?.takeIf { it.signum() > 0 }?.let { "未到期调仓 ${it.investmentText()} 项" },
            pending?.folioNumber("calendar_unresolved")?.takeIf { it.signum() > 0 }?.let { "交易日待确认 ${it.investmentText()} 项" },
        )
        if (scheduled.isNotEmpty()) DataCaption(scheduled.joinToString(" · "))
        FolioMetrics("本月扣费后收益" to net.researchValue(empty = "不可核验"),
            "最大回撤" to drawdown.researchValue(empty = "不可核验"), changes = mapOf("本月扣费后收益" to net))
        if (missing != null && missing.length() > 0) {
            TextButton({ expanded = !expanded }) { Text(if (expanded) "收起缺失字段" else "查看缺失字段") }
            if (expanded) for (symbol in missing.keys()) {
                DataCaption("$symbol · " + missing.researchTexts(symbol).joinToString("、") { fields[it] ?: it })
            }
        }
    }
}
