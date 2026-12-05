package com.shadow.app

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import org.json.JSONObject

internal fun JSONObject.folioText(field: String): String? = if (isNull(field)) null else get(field).toString().takeIf { it.isNotBlank() }
internal fun JSONObject.folioRows(field: String): List<JSONObject> = getJSONArray(field).let { a -> List(a.length(), a::getJSONObject) }
internal fun JSONObject.folioNumber(field: String) = folioText(field)?.toBigDecimalOrNull()
private fun BigDecimal.display(places: Int) = setScale(places, RoundingMode.HALF_UP).investmentText()
internal fun JSONObject.folioValue(field: String, suffix: String = "", places: Int = 2) =
    folioNumber(field)?.let { it.display(places) + suffix } ?: "暂无"
internal fun BigDecimal.signedInvestmentAmount(): String {
    val rounded = roundedChange()
    val sign = if (rounded.signum() > 0) "+" else ""
    return sign + rounded.investmentAmount()
}

private fun JSONObject.fundPnl(field: String): String =
    folioNumber(field)?.let { it.signedInvestmentAmount() + " 元" } ?: "暂无"

private fun JSONObject.costAmount() = folioNumber("quantity")?.let { q -> folioNumber("cost_price")?.multiply(q) }

private fun allocationTotal(rows: List<JSONObject>, amount: (JSONObject) -> BigDecimal?): BigDecimal? {
    val values = rows.map { amount(it)?.takeIf { value -> value.signum() >= 0 } ?: return null }
    return values.sumOf { it }.takeIf { it.signum() > 0 }
}


@Composable internal fun FolioBanner(label: String, value: String?, details: List<String>, emptyLabel: String = "暂无",
    emphasizedAmount: Boolean = false, highlight: Boolean = false,
    metrics: @Composable ColumnScope.() -> Unit = {}) {
    ShadowCard(highlight = Mark.Investment.takeIf { highlight }) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MarkTile(Mark.Investment, 30.dp)
                Text(label, style = MaterialTheme.typography.labelLarge, color = Mark.Investment.ink)
            }
            if (value != null) Text(if (emphasizedAmount) amountWithFraction(value) else androidx.compose.ui.text.AnnotatedString(value),
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"))
            else Text(emptyLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            details.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        metrics()
    }
}

@Composable internal fun InvestmentValuation(data: JSONObject) {
    val valuation = remember(data) { data.stockValuation() }
    val costLabel = remember(data) {
        val reported = "当前持仓成本 · " + data.folioValue("total_cost", " 元")
        val rows = data.optJSONArray("holdings")
        if (rows == null) reported else {
            val known = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.costAmount() }
            when {
                known.size == rows.length() -> reported
                known.isEmpty() -> "持仓成本待补 · 0 / ${rows.length()} 只"
                else -> "已知持仓成本 · ${known.fold(BigDecimal.ZERO, BigDecimal::add).display(2)} 元（${known.size} / ${rows.length()} 只）"
            }
        }
    }
    val value = valuation.marketValue?.let { "¥" + it.investmentAmount() }
    FolioBanner(valuation.marketLabel, value, valuation.marketNotes + costLabel,
        emptyLabel = "暂无估值", emphasizedAmount = true, highlight = value != null) {
        val changes = listOfNotNull(
            valuation.holdingPnl?.let { valuation.holdingPnlLabel to it },
            valuation.dailyPnl?.let { valuation.dailyLabel to it },
        )
        if (changes.isNotEmpty()) {
            FolioMetrics(*changes.map { (label, amount) -> label to (amount.signedInvestmentAmount() + " 元") }.toTypedArray(),
                changes = changes.toMap())
        }
    }
}

@Composable internal fun PortfolioOverview(data: JSONObject, available: Set<String>, go: (String) -> Unit, openStock: (String) -> Unit,
    disconnect: (() -> Unit)?) {
    val rows = remember(data) { data.folioRows("holdings") }
    val totalMarket = remember(rows) { allocationTotal(rows) { it.folioNumber("mv") } }
    val amount: (JSONObject) -> BigDecimal? = { row ->
        if (totalMarket == null) row.costAmount() else row.folioNumber("mv")
    }
    val totalCost = remember(rows) { allocationTotal(rows, JSONObject::costAmount) }
    val total = totalMarket ?: totalCost
    val holdings = remember(rows, totalMarket) { rows.sortedByDescending(amount) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("账本概览", style = MaterialTheme.typography.headlineSmall) }
        item { InvestmentValuation(data) }
        item {
            ShadowCard(padding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val allocation = when {
                        totalMarket != null -> "市值构成"
                        total != null -> "成本构成"
                        else -> "股票持仓"
                    }
                    Text(allocation, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { go("stocks") }) { Text("全部持仓") }
                }
                if (holdings.isEmpty()) {
                    Text("暂无股票持仓。", style = MaterialTheme.typography.bodyMedium)
                } else {
                    val leaders = holdings.take(3)
                    val remainder = total?.minus(leaders.sumOf { requireNotNull(amount(it)) })
                    val colors = if (MaterialTheme.colorScheme.surface.luminance() < .4f) {
                        listOf(Color(0xFFB9C7DE), Color(0xFF94ACD1), Color(0xFF6986B4), Color(0xFF465E84))
                    } else listOf(Color(0xFF3F5C8C), Color(0xFF7F97BF), Color(0xFF9DB1D2), Color(0xFFB9C7DE))
                    if (total != null) {
                        val values = leaders.map { requireNotNull(amount(it)) } + listOfNotNull(remainder?.takeIf { it.signum() > 0 })
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Canvas(Modifier.size(102.dp).padding(7.dp)) {
                                var start = -90f
                                for ((index, value) in values.withIndex()) {
                                    val sweep = value.divide(total, java.math.MathContext.DECIMAL64).toFloat() * 360f
                                    val gap = if (values.size > 1) minOf(2f, sweep / 2f) else 0f
                                    if (sweep > 0) drawArc(colors[index], start + gap / 2f, sweep - gap, false, style = Stroke(width = 10.dp.toPx()))
                                    start += sweep
                                }
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("${holdings.size}", style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
                                Text("只股票", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    for ((index, row) in leaders.withIndex()) {
                        val value = amount(row)
                        val name = row.folioText("name") ?: row.getString("code")
                        AllocationRow(name, value, total, colors[index]) { openStock(row.getString("code")) }
                    }
                    if (remainder != null && remainder.signum() > 0) {
                        AllocationRow("其他 ${holdings.size - leaders.size} 只", remainder, total, colors.last()) { go("stocks") }
                    }
                }
            }
        }
        item {
            ShadowCard(padding = 16.dp) {
                val links = listOf(
                    Triple("trades", "成交明细", "按代码、名称或方向查找原始成交"),
                    Triple("snapshots", "估值走势", "查看历史市值和对应日期的持仓成本"),
                    Triple("funds", "基金持仓", "查看份额、净值披露和持有盈亏"),
                    Triple("plans", "定投计划", "查看周期、计划金额和待确认期次"),
                    Triple("intraday", "盘中观察", "查看已生成的持仓观察和候选名单"),
                    Triple("market", "市场晨报", "查看市场指数、板块强弱和当期候选"),
                ).filter { it.first == "trades" || it.first in available }
                links.forEachIndexed { index, (key, title, note) ->
                    if (index > 0) ShadowRowDivider()
                    ShadowRow(Mark.Investment, title, note, open = { go(key) })
                }
            }
        }
        if (disconnect != null) item { InlineConfirmation("断开投资授权", "确认断开授权", run = disconnect) }
    }
}

@Composable private fun AllocationRow(name: String, value: BigDecimal?, total: BigDecimal?, color: Color, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.size(8.dp).background(color, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Text(value?.investmentAmount()?.plus(" 元") ?: "金额待补", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (value != null && total != null) {
            val share = value.movePointRight(2).divide(total, 1, RoundingMode.HALF_UP)
            Text("${share.investmentText()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable private fun CostShareBar(share: BigDecimal) {
    val ink = Mark.Investment.ink
    LinearProgressIndicator(progress = { share.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(),
        color = ink, trackColor = Mark.Investment.wash, strokeCap = StrokeCap.Round, drawStopIndicator = {})
}

private val navStatus = mapOf("ready" to "已披露", "pending_disclosure" to "待披露", "partial" to "数据不全",
    "stale" to "净值滞后", "error" to "数据异常")

@Composable internal fun HoldingPages(kind: String, code: String, data: JSONObject, refresh: () -> Unit,
    navigate: (String) -> Unit, back: () -> Unit, canRefresh: Boolean = true) {
    val funds = kind == "fund" || kind == "funds"
    val holdings = remember(data) { data.folioRows("holdings") }
    if (kind == "stock" || kind == "fund") {
        val row = holdings.firstOrNull { it.folioText("code") == code }
        if (row == null) {
            Column(Modifier.padding(18.dp)) {
                Text("当前持仓中没有这只证券。")
                TextButton(onClick = refresh, enabled = canRefresh) { Text("重试") }
                TextButton(onClick = back) { Text("返回") }
            }
        } else HoldingDetail(row, funds, data, refresh, canRefresh) { navigate((if (funds) "fund-history/" else "trades/") + Uri.encode(code)) }
        return
    }
    if (funds) FundHoldingList(data, holdings, navigate)
    else StockHoldingList(data, holdings, navigate)
}

private fun JSONObject.matchesHolding(query: String) = listOf("code", "name").any { field ->
    folioText(field)?.contains(query, ignoreCase = true) == true
}

private enum class StockSort(val title: String, val sortBy: String, val weight: Float) {
    CODE("名称／代码", "代码", 1.2f),
    PNL("盈亏", "盈亏金额", 1f),
    QUANTITY("数量", "持仓数量", .75f),
    COST("成本金额", "成本金额", 1.05f);

    fun order(ascending: Boolean): Comparator<JSONObject> {
        val numbers = nullsLast(if (ascending) naturalOrder<BigDecimal>() else reverseOrder())
        val order: Comparator<JSONObject> = when (this) {
            CODE -> compareBy<JSONObject, String?>(nullsLast(if (ascending) naturalOrder<String>() else reverseOrder())) { it.folioText("code") }
            PNL -> compareBy(numbers) { it.folioNumber("pnl") }
            QUANTITY -> compareBy(numbers) { it.folioNumber("quantity") }
            COST -> compareBy(numbers) { it.costAmount() }
        }
        return order.thenBy { it.folioText("code") }
    }
}

@Composable private fun StockHoldingList(data: JSONObject, holdings: List<JSONObject>, navigate: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(StockSort.COST) }
    var ascending by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val visible = remember(holdings, query, sort, ascending) {
        holdings.filter { it.matchesHolding(query.trim()) }.sortedWith(sort.order(ascending))
    }
    val wideValues = remember(holdings) {
        val sixDigits = BigDecimal("100000")
        holdings.any { row ->
            listOfNotNull(row.folioNumber("pnl"), row.folioNumber("quantity"), row.costAmount()).any { it.abs() >= sixDigits }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val horizontalScroll = rememberScrollState()
        val viewport = maxWidth - 32.dp
        val minimumWidth = if (wideValues) 404.dp else 328.dp
        val tableWidth = maxOf(viewport, minimumWidth * LocalDensity.current.fontScale.coerceAtLeast(1f))
        val table = Modifier.horizontalScroll(horizontalScroll).width(tableWidth)
        LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            item {
                Text("股票持仓", Modifier.padding(bottom = 10.dp), style = MaterialTheme.typography.headlineSmall)
                StockHoldingTotals(data, holdings)
                Spacer(Modifier.height(10.dp))
                ShadowSearchBar(query, { query = it.take(120) }, "搜索名称或代码")
                if (tableWidth > viewport && visible.isNotEmpty()) {
                    Text("横向滑动查看全部列", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (visible.isEmpty()) item {
                ShadowEmptyState(Mark.Investment, if (query.isBlank()) "暂无持仓。" else "没有匹配的持仓。")
            } else stickyHeader("stock-table-header") {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Box {
                        Column(table) {
                            StockHoldingHeader(sort, ascending) { next ->
                                ascending = if (next == sort) !ascending else next == StockSort.CODE
                                sort = next
                                if (list.firstVisibleItemIndex > 0) list.requestScrollToItem(1)
                            }
                        }
                        ScrollEdges(horizontalScroll, width = 8.dp)
                    }
                }
            }
            items(visible, key = { it.getString("code") }) { row ->
                Box {
                    Column(table) {
                        val symbol = row.getString("code")
                        StockHoldingRow(row, symbol) { navigate("stock/" + Uri.encode(symbol)) }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    ScrollEdges(horizontalScroll, width = 8.dp)
                }
            }
        }
    }
}

@Composable private fun StockHoldingHeader(sort: StockSort, ascending: Boolean, change: (StockSort) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StockSort.entries.forEach { column ->
            val active = column == sort
            val ink = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            val direction = if (!active) "未排序" else if (ascending) "升序" else "降序"
            Row(Modifier.weight(column.weight).heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "按${column.sortBy}排序") { change(column) }
                .semantics { stateDescription = direction }.padding(vertical = 6.dp),
                horizontalArrangement = if (column == StockSort.CODE) Arrangement.Start else Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                Text(column.title, style = MaterialTheme.typography.labelMedium, color = ink)
                if (active) Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(14.dp).rotate(if (ascending) 180f else 0f), tint = ink)
                else Column(Modifier.width(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.KeyboardArrowUp, null, Modifier.size(8.dp), tint = ink)
                    Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(8.dp), tint = ink)
                }
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable private fun StockHoldingTotals(data: JSONObject, holdings: List<JSONObject>) {
    val valuation = remember(data) { data.stockValuation() }
    val knownCosts = remember(holdings) { holdings.mapNotNull { it.costAmount() } }
    val complete = knownCosts.size == holdings.size
    val cost = if (complete) data.folioNumber("total_cost") ?: knownCosts.sumOf { it }
        else knownCosts.takeIf { it.isNotEmpty() }?.sumOf { it }
    val costLabel = if (complete) "持仓成本（元）" else "已知持仓成本（元）"
    val dailyPnl = valuation.dailyPnl
    val dailyLabel = "${valuation.dailyLabel}（元）"
    val caption = valuation.marketNotes + listOfNotNull(
        if (dailyPnl != null) cost?.let { "${costLabel.substringBefore('（')} ${it.moneyText()} 元" } else null,
        if (complete) null else "成本已知 ${knownCosts.size} / ${holdings.size} 只")
    ShadowCard(padding = 12.dp) {
        val market = "${valuation.marketLabel}（元）" to (valuation.marketValue?.investmentAmount() ?: "暂无估值")
        val metric = if (dailyPnl == null) costLabel to (cost?.investmentAmount() ?: "暂无")
            else dailyLabel to dailyPnl.signedInvestmentAmount()
        MetricGrid(listOf(market, metric), MaterialTheme.typography.titleLarge,
            valueColors = mapOf(dailyLabel to investmentChangeColor(dailyPnl)))
        if (caption.isNotEmpty()) Text(caption.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


@Composable private fun StockHoldingRow(row: JSONObject, symbol: String, open: () -> Unit) {
    val pnl = row.folioNumber("pnl")
    val pnlPercent = row.folioNumber("pnl_pct")?.movePointRight(2)
    val dailyPnl = row.folioNumber("today_pnl")
    val dailyChange = row.folioNumber("today_change_pct")?.movePointRight(2)
    val quantity = row.folioNumber("quantity")?.display(6) ?: "—"
    val totalCost = row.costAmount()?.investmentAmount() ?: "—"
    val unitCost = row.folioNumber("cost_price")?.display(6)
    val quote = row.folioNumber("price")?.display(6)
    val quoteText = quote?.let {
        val label = if (row.folioText("valuation_basis") == "snapshot") "估" else "现"
        "$label $it"
    }
    val secondaryCost = listOfNotNull(unitCost?.let { "成本价 $it" }, quoteText).joinToString("\n").takeIf(String::isNotEmpty)
    val name = row.folioText("name")
    val stockSubtitle = listOfNotNull(name?.let { symbol }, row.folioNumber("mv")?.let { "¥" + it.moneyText() })
        .joinToString(" · ").takeIf { it.isNotEmpty() }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).heightIn(min = 50.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FolioTableCell(name ?: symbol, stockSubtitle, Modifier.weight(StockSort.CODE.weight), singleLine = true)
        Column(Modifier.weight(StockSort.PNL.weight), horizontalAlignment = Alignment.End) {
            FolioTableCell(pnl?.signedInvestmentAmount() ?: "—", pnlPercent?.let { it.signedInvestmentAmount() + "%" },
                Modifier.fillMaxWidth(), endAligned = true,
                secondaryColor = investmentChangeColor(pnlPercent), primaryColor = investmentChangeColor(pnl))
            val daily = listOfNotNull(dailyPnl?.let { it.signedInvestmentAmount() + " 元" },
                dailyChange?.let { it.signedInvestmentAmount() + "%" })
            if (daily.isNotEmpty()) Text("报价日 " + daily.joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
        FolioTableCell(quantity, null, Modifier.weight(StockSort.QUANTITY.weight), endAligned = true)
        FolioTableCell(totalCost, secondaryCost, Modifier.weight(StockSort.COST.weight), endAligned = true)
    }
}

@Composable private fun FundHoldingList(data: JSONObject, holdings: List<JSONObject>, navigate: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var byCode by rememberSaveable { mutableStateOf(false) }
    var pendingOnly by rememberSaveable { mutableStateOf(false) }
    val pending = remember(holdings) {
        holdings.filter { it.folioText("state") in setOf("pending_disclosure", "partial", "stale", "error") }
    }
    val denominator = remember(data) { data.folioNumber("total_mv") }
    val comparable = remember(holdings, denominator) {
        denominator != null && denominator.signum() > 0 && holdings.all { (it.folioNumber("mv")?.signum() ?: 0) >= 0 }
    }
    val visible = remember(holdings, query, byCode, pending, pendingOnly) {
        val source = if (pendingOnly && pending.isNotEmpty()) pending else holdings
        val filtered = source.filter { it.matchesHolding(query.trim()) }
        if (byCode) filtered.sortedBy { it.folioText("code") }
        else filtered.sortedWith(compareByDescending<JSONObject> { it.folioNumber("mv") }.thenBy { it.folioText("code") })
    }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("基金持仓", style = MaterialTheme.typography.headlineSmall) }
        item {
            FolioBanner("已估值基金市值", data.folioNumber("total_mv")?.let { "¥" + it.investmentAmount() }, listOfNotNull(
                shortDay(data.folioText("as_of"))?.let { "核算日期 · $it" },
                "有估值 ${data.folioValue("valuation_count")} / ${data.folioValue("total_count")} 只"),
                emptyLabel = "暂无估值", emphasizedAmount = true) {
                HorizontalDivider(thickness = .5.dp)
                FolioMetrics("当日盈亏" to data.fundPnl("confirmed_daily_pnl"),
                    "披露覆盖" to "${data.folioValue("fresh_count")} / ${data.folioValue("total_count")} 只",
                    changes = mapOf("当日盈亏" to data.folioNumber("confirmed_daily_pnl")))
            }
        }
        item { ShadowSearchBar(query, { query = it.take(120) }, "搜索名称或代码") }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShadowFilterChip(!byCode, { byCode = false }, label = { Text("按市值") })
                ShadowFilterChip(byCode, { byCode = true }, label = { Text("按代码") })
                if (pending.isNotEmpty()) ShadowFilterChip(pendingOnly, { pendingOnly = !pendingOnly },
                    label = { Text("披露待核对 · ${pending.size}") })
            }
        }
        if (visible.isEmpty()) item { ShadowEmptyState(Mark.Investment, if (query.isBlank()) "暂无持仓。" else "没有匹配的持仓。") }
        items(visible, key = { it.getString("code") }) { row ->
            val symbol = row.getString("code")
            val amount = row.folioNumber("mv")
            val share = if (comparable && amount != null && denominator != null && amount <= denominator)
                amount.divide(denominator, 6, RoundingMode.HALF_UP) else null
            ShadowCard(onClick = { navigate("fund/" + Uri.encode(symbol)) }, padding = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    ShadowSplitRow(leading = {
                        Text(row.folioText("name") ?: symbol, style = MaterialTheme.typography.titleMedium)
                        Text("$symbol · " + row.folioValue("shares", " 份", 6), style = MaterialTheme.typography.bodySmall)
                        navStatus[row.folioText("state")]?.let { FolioBadge(it, row.folioText("state") == "ready") }
                    }, trailing = {
                        Text("市值 " + (amount?.investmentAmount()?.plus(" 元") ?: "暂无"),
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                        row.folioNumber("pnl")?.let { pnl ->
                            Text("持有盈亏 ${pnl.signedInvestmentAmount()} 元", color = investmentChangeColor(pnl),
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                        }
                        row.folioNumber("pnl_pct")?.movePointRight(2)?.let { rate ->
                            Text("持有收益率 ${rate.signedInvestmentAmount()}%", color = investmentChangeColor(rate),
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                        }
                    })
                    val disclosure = listOfNotNull(
                        row.folioText("nav_date")?.let { "披露 $it" },
                        row.disclosureText("nav", " 元").takeUnless { it == "未披露" }?.let { row.navLabel() + " " + it },
                    )
                    if (disclosure.isNotEmpty()) Text(disclosure.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    row.folioNumber("today_pnl")?.let { pnl ->
                        Text("当日盈亏 ${pnl.signedInvestmentAmount()} 元", color = investmentChangeColor(pnl),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                    }
                    if (share != null) {
                        Text("已估值市值占比 " + share.movePointRight(2).display(1) + "%",
                            style = MaterialTheme.typography.labelMedium)
                        CostShareBar(share)
                    }
                }
            }
        }
    }
}

@Composable private fun HoldingDetail(row: JSONObject, funds: Boolean, data: JSONObject, refresh: () -> Unit, canRefresh: Boolean,
    history: () -> Unit) {
    val fields = if (funds) listOf("份额" to row.folioValue("shares", " 份", 6), "单位成本" to row.folioValue("cost_nav", " 元", 6),
        "持仓成本" to row.folioValue("cost", " 元"), row.navLabel() to row.disclosureText("nav", " 元"),
        "披露日期" to (row.folioText("nav_date") ?: "待披露"), "当日盈亏" to row.fundPnl("today_pnl"),
        "持有盈亏" to row.fundPnl("pnl"), "持有收益率" to (row.folioNumber("pnl_pct")?.movePointRight(2)?.signedInvestmentAmount()?.plus("%") ?: "暂无"))
    else listOf("持仓数量" to row.folioValue("quantity", "", 6), "单位成本" to row.folioValue("cost_price", " 元", 6))
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(row.folioText("name") ?: row.getString("code"), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                ShadowRefreshButton("刷新持仓详情", canRefresh, refresh)
            }
        }
        item {
            val market = row.folioNumber("mv")
            val label = when {
                funds -> "最近估值"
                market == null -> "持仓成本"
                row.folioText("valuation_basis") == "snapshot" -> "快照市值"
                else -> "持仓市值"
            }
            val hero = if (funds) market else market ?: row.costAmount()
            FolioBanner("$label · CNY", hero?.let { "¥" + it.investmentAmount() }, listOfNotNull(
                row.getString("code"), if (funds) shortDay(data.folioText("as_of"))?.let { "核算日期 · $it" } else null,
                if (funds) navStatus[row.folioText("state")] else null))
        }
        item { OutlinedButton(onClick = history) { Text(if (funds) "查看历史披露与流水" else "查看这只证券的成交") } }
        item {
            ShadowCard(padding = 16.dp) {
                Text(if (funds) "份额与成本" else "持仓构成", style = MaterialTheme.typography.titleMedium)
                val breakdown = if (funds) fields.take(3) else fields + ("持仓成本" to (row.costAmount()?.investmentAmount()?.plus(" 元") ?: "暂无"))
                FolioMetrics(*breakdown.toTypedArray())
            }
        }
        if (!funds && row.folioNumber("price") != null) item { ShadowCard(padding = 16.dp) { StockQuoteDetails(row) } }
        if (funds) {
            item {
                ShadowCard(padding = 16.dp) {
                    Text("最新披露", style = MaterialTheme.typography.titleMedium)
                    FolioMetrics(*fields.subList(3, 5).toTypedArray())
                    if (row.folioText("unit_nav_kind") == "accounting_reference") {
                        FolioMetrics("每万份收益（元）" to row.disclosureText("income_per_10000"),
                            "七日年化收益率" to row.disclosureText("yield_7d", "%"))
                    }
                }
            }
            item {
                ShadowCard(padding = 16.dp) {
                    Text("盈亏", style = MaterialTheme.typography.titleMedium)
                    FolioMetrics(*fields.drop(5).toTypedArray(), changes = mapOf(
                        "当日盈亏" to row.folioNumber("today_pnl"), "持有盈亏" to row.folioNumber("pnl"),
                        "持有收益率" to row.folioNumber("pnl_pct")?.movePointRight(2)))
                }
            }
        }
        if (funds && row.optBoolean("unknown_cost_history")) item { Text("期初成本历史不全。", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable private fun StockQuoteDetails(row: JSONObject) {
    val saved = row.folioText("valuation_basis") == "snapshot"
    val stamp = row.folioText("quote_as_of")?.let(TradeTime::parse)
    val caption = if (saved) shortDay(row.folioText("valuation_date"))
        else stamp?.takeUnless { it.day == "日期未提供" }?.let { "${shortDay(it.day)} ${it.time.take(5)}" }
    val pnl = row.folioNumber("pnl")
    val daily = row.folioNumber("today_pnl")
    val rate = row.folioNumber("pnl_pct")?.movePointRight(2)
    val dailyRate = row.folioNumber("today_change_pct")?.movePointRight(2)
    Text(if (saved) "快照估值" else "行情估值", style = MaterialTheme.typography.titleMedium)
    if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val figures = listOfNotNull(
        (if (saved) "快照价格（元）" else "现价（元）") to row.folioValue("price", places = 6),
        "证券市值（元）" to row.folioValue("mv"),
        pnl?.let { "持仓盈亏（元）" to it.signedInvestmentAmount() },
        rate?.let { "持仓盈亏率" to it.signedInvestmentAmount() + "%" },
        daily?.let { "报价日盈亏（元）" to it.signedInvestmentAmount() },
        dailyRate?.let { "报价日涨跌幅" to it.signedInvestmentAmount() + "%" },
    )
    MetricGrid(figures, MaterialTheme.typography.titleMedium, valueColors = mapOf(
        "持仓盈亏（元）" to investmentChangeColor(pnl),
        "持仓盈亏率" to investmentChangeColor(rate),
        "报价日盈亏（元）" to investmentChangeColor(daily),
        "报价日涨跌幅" to investmentChangeColor(dailyRate),
    ))
}
