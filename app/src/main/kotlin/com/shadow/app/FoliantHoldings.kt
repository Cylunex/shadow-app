package com.shadow.app

import com.shadow.app.life.DataCaption

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import org.json.JSONObject

internal fun JSONObject.folioText(field: String): String? = if (isNull(field)) null else get(field).toString().takeIf { it.isNotBlank() }
internal fun JSONObject.folioRows(field: String): List<JSONObject> =
    optJSONArray(field)?.let { rows -> (0 until rows.length()).mapNotNull(rows::optJSONObject) }.orEmpty()
internal fun JSONObject.folioNumber(field: String) = folioText(field)?.toBigDecimalOrNull()
private fun BigDecimal.display(places: Int) = setScale(places, RoundingMode.HALF_UP).investmentText()
internal fun JSONObject.folioValue(field: String, suffix: String = "", places: Int = 2) =
    folioNumber(field)?.let { it.display(places) + suffix } ?: "暂无"
internal fun BigDecimal.signedInvestmentAmount(): String {
    val rounded = roundedChange()
    val sign = if (rounded.signum() > 0) "+" else ""
    return sign + rounded.investmentAmount()
}

internal fun JSONObject.fundCurrency() = folioText("currency") ?: "CNY"
internal fun JSONObject.fundUnit() = fundCurrency().let { if (it == "CNY") "元" else it }
internal fun JSONObject.fundMarketCny() = folioNumber("mv_cny") ?: folioNumber("mv")?.takeIf { fundCurrency() == "CNY" }

private fun JSONObject.fundPnl(field: String): String =
    folioNumber(field)?.let { it.signedInvestmentAmount() + " " + fundUnit() } ?: "暂无"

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

@Composable internal fun InvestmentValuation(data: JSONObject, emphasized: Boolean = true) {
    val valuation = remember(data) { data.stockValuation() }
    val costLabel = remember(data) {
        val reported = "当前持仓成本 · " + data.folioValue("total_cost", " 元")
        val rows = data.optJSONArray("holdings")
        if (rows == null) reported else {
            val known = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.costAmount() }
            when {
                known.size == rows.length() -> reported
                known.isEmpty() -> "${rows.length()} 只待补成本"
                else -> "已知持仓成本 · ${known.fold(BigDecimal.ZERO, BigDecimal::add).display(2)} 元（${known.size} / ${rows.length()} 只）"
            }
        }
    }
    val value = valuation.marketValue?.let { "¥" + it.investmentAmount() }
    val metrics: @Composable () -> Unit = {
        val changes = listOfNotNull(
            valuation.holdingPnl?.let { valuation.holdingPnlLabel to it },
            valuation.dailyPnl?.let { valuation.dailyLabel to it },
        )
        if (changes.isNotEmpty()) {
            FolioMetrics(*changes.map { (label, amount) -> label to (amount.signedInvestmentAmount() + " 元") }.toTypedArray(),
                changes = changes.toMap())
        }
    }
    if (emphasized) {
        FolioBanner(valuation.marketLabel, value, valuation.marketNotes + costLabel,
            emptyLabel = "暂无估值", emphasizedAmount = true, highlight = value != null) { metrics() }
    } else {
        ShadowCard(padding = 14.dp) {
            ShadowSplitRow(leading = { Text("股票 · ${valuation.marketLabel}", style = MaterialTheme.typography.titleSmall) },
                trailing = { Text(value ?: "暂无估值", style = MaterialTheme.typography.titleMedium) })
            Text((valuation.marketNotes + costLabel).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            metrics()
        }
    }
}

@Composable internal fun PortfolioOverview(data: JSONObject, available: Set<String>, go: (String) -> Unit, openStock: (String) -> Unit,
    disconnect: (() -> Unit)?, combined: (@Composable () -> Unit)? = null) {
    val rows = remember(data) { data.folioRows("holdings") }
    val valued = remember(rows) { rows.filter { it.folioNumber("mv")?.signum()?.let { sign -> sign >= 0 } == true } }
    val totalMarket = remember(valued) { allocationTotal(valued) { it.folioNumber("mv") } }
    val amount: (JSONObject) -> BigDecimal? = { row ->
        if (totalMarket == null) row.costAmount() else row.folioNumber("mv")
    }
    val totalCost = remember(rows) { allocationTotal(rows, JSONObject::costAmount) }
    val total = totalMarket ?: totalCost
    val holdings = remember(rows, totalMarket) { (if (totalMarket == null) rows else valued).sortedByDescending(amount) }
    val partialMarket = totalMarket != null && valued.size < rows.size
    val shortcuts = listOf(
        Triple("snapshots", "估值走势", "按日期查看组合市值与变动"),
        Triple("plans", "定投计划", "查看待确认期次和实际成交回执"),
        Triple("intraday", "盘中观察", "查看最近的盘中持仓快照"),
        Triple("market", "市场晨报", "查看板块、候选股与持仓提醒"),
    ).plus(foliantResearchPages.map { (key, page) -> Triple(key, page.title, page.note) })
        .filter { it.first in available }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (combined != null) item(key = "combined-assets") { combined() }
        item { InvestmentValuation(data, emphasized = combined == null) }
        item {
            ShadowCard(padding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val allocation = when {
                        partialMarket -> "已估值市值构成"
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
                    if (partialMarket) Text("覆盖 ${valued.size} / ${rows.size} 只 · 按已估值市值计算占比",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val colors = listOf(ShadowTone.Blue.accent, ShadowTone.Orange.accent,
                        ShadowTone.Purple.accent, MaterialTheme.colorScheme.outline)
                    if (total != null) {
                        val values = leaders.map { requireNotNull(amount(it)) } + listOfNotNull(remainder?.takeIf { it.signum() > 0 })
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            val scale = LocalDensity.current.fontScale
                            Canvas(Modifier.size(maxOf(102.dp, 44.dp + 48.dp * scale)).padding(7.dp)) {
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
        if (shortcuts.isNotEmpty()) item(key = "research-links") {
            ShadowCard(padding = 16.dp) {
                shortcuts.forEachIndexed { index, (key, title, note) ->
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
        val share = if (value != null && total != null) allocationShare(value, total) else null
        val largeText = LocalDensity.current.fontScale > 1.3f
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (largeText && share != null) Text(share, style = MaterialTheme.typography.labelLarge)
            }
            Text(value?.investmentAmount()?.plus(" 元") ?: "金额待补", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!largeText && share != null) Text(share, style = MaterialTheme.typography.labelLarge)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable private fun CostShareBar(share: BigDecimal) {
    val ink = Mark.Investment.accent
    LinearProgressIndicator(progress = { share.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(),
        color = ink, trackColor = Mark.Investment.wash, strokeCap = StrokeCap.Round, drawStopIndicator = {})
}

@Composable internal fun HoldingPages(kind: String, code: String, data: JSONObject, refresh: () -> Unit,
    navigate: (String) -> Unit, back: () -> Unit, canRefresh: Boolean = true, offline: Boolean = false) {
    val funds = kind == "fund" || kind == "funds"
    val holdings = remember(data) { data.folioRows("holdings") }
    if (kind == "stock" || kind == "fund") {
        val row = holdings.firstOrNull { it.folioText("code") == code }
            ?: if (funds) data.folioRows("exited").firstOrNull { it.folioText("code") == code } else null
        if (row == null) {
            Column(Modifier.padding(18.dp)) {
                Text(if (offline) "上次读取的持仓中未找到该标的，请联网重试。" else "当前持仓中没有这只证券。")
                TextButton(onClick = refresh, enabled = canRefresh) { Text("重试") }
                TextButton(onClick = back) { Text("返回") }
            }
        } else HoldingDetail(row, funds, data, refresh, canRefresh) { navigate((if (funds) "fund-history/" else "trades/") + Uri.encode(code)) }
        return
    }
    if (funds) FundHoldingList(data, holdings, code, navigate)
    else StockHoldingList(data, holdings, code, navigate)
}

private fun JSONObject.matchesHolding(query: String) = listOf("code", "name").any { field ->
    folioText(field)?.contains(query, ignoreCase = true) == true
}

private enum class HoldingSort(val title: String, val field: String = "") {
    CODE("证券代码"),
    MARKET("市值", "mv"),
    PNL("累计盈亏", "pnl"),
    RETURN("累计收益率", "pnl_pct"),
    DAILY_PNL("现持仓较昨收变动", "today_pnl"),
    FUND_DAILY_PNL("披露日盈亏", "today_pnl"),
    DAILY_CHANGE("报价日涨跌幅", "today_change_pct"),
    QUANTITY("数量", "quantity"),
    COST("成本金额");

    fun order(ascending: Boolean, funds: Boolean = false): Comparator<JSONObject> {
        val numbers = nullsLast(if (ascending) naturalOrder<BigDecimal>() else reverseOrder())
        val codes = nullsLast(if (ascending) naturalOrder<String>() else reverseOrder())
        if (this == CODE) return compareBy(codes) { it.folioText("code") }
        return compareBy<JSONObject, BigDecimal?>(numbers) { row ->
            when (this) {
                MARKET -> if (funds) row.fundMarketCny() else row.folioNumber(field)
                COST -> if (funds) row.folioNumber("cost") else row.costAmount()
                else -> row.folioNumber(field)
            }
        }.thenBy { it.folioText("code") }
    }
}

@Composable private fun HoldingSortControls(options: List<HoldingSort>, sort: HoldingSort, ascending: Boolean,
    change: (HoldingSort, Boolean) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { choosing = true }) {
                Text("按" + sort.title)
                Icon(Icons.Outlined.ArrowDropDown, "选择排序指标")
            }
            DropdownMenu(choosing, { choosing = false }) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(option.title) }, onClick = {
                        choosing = false
                        if (option != sort) change(option, option == HoldingSort.CODE)
                    })
                }
            }
        }
        val direction = if (ascending) "升序" else "降序"
        TextButton(onClick = { change(sort, !ascending) }, modifier = Modifier.semantics { stateDescription = direction }) {
            Text(direction)
            Icon(if (ascending) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown, null)
        }
    }
}

@Composable private fun StockHoldingList(data: JSONObject, holdings: List<JSONObject>, initialQuery: String, navigate: (String) -> Unit) {
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    val prefs = LocalFoliantPreferences.current
    var sort by rememberSaveable {
        val saved = prefs?.getString("stock-sort", null)
        mutableStateOf(HoldingSort.entries.firstOrNull { it.name == saved } ?: HoldingSort.MARKET)
    }
    var ascending by rememberSaveable { mutableStateOf(prefs?.getBoolean("stock-ascending", false) ?: false) }
    val list = rememberLazyListState()
    val visible = remember(holdings, query, sort, ascending) {
        holdings.filter { it.matchesHolding(query.trim()) }.sortedWith(sort.order(ascending))
    }
    LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (query.isBlank()) item(key = "totals") { StockHoldingTotals(data, holdings) }
        item(key = "filters") {
            ShadowSearchBar(query, { query = it.take(120); list.requestScrollToItem(0) }, "搜索名称或代码")
            HoldingSortControls(HoldingSort.entries - HoldingSort.FUND_DAILY_PNL, sort, ascending) { next, direction ->
                prefs?.edit()?.putString("stock-sort", next.name)?.putBoolean("stock-ascending", direction)?.apply()
                sort = next
                ascending = direction
                val filterIndex = if (query.isBlank()) 1 else 0
                list.requestScrollToItem(filterIndex)
            }
        }
        if (visible.isEmpty()) item {
            ShadowEmptyState(Mark.Investment, if (query.isBlank()) "暂无持仓。" else "没有匹配的持仓。")
        }
        items(visible, key = { it.getString("code") }) { row ->
            val symbol = row.getString("code")
            StockHoldingRow(row, symbol, sort) { navigate("stock/" + Uri.encode(symbol)) }
        }
    }
}

@Composable private fun StockHoldingTotals(data: JSONObject, holdings: List<JSONObject>) {
    val valuation = remember(data) { data.stockValuation() }
    val knownCosts = remember(holdings) { holdings.mapNotNull { it.costAmount() } }
    val complete = knownCosts.size == holdings.size
    val cost = if (complete) data.folioNumber("total_cost") ?: knownCosts.sumOf { it }
        else knownCosts.takeIf { it.isNotEmpty() }?.sumOf { it }
    val costLabel = if (complete) "持仓成本（元）" else "已知持仓成本（元）"
    val dailyPnl = valuation.dailyPnl
    val comparable = remember(holdings) { holdings.filter { it.folioNumber("mv") != null && it.folioNumber("pnl") != null } }
    val comparableCosts = comparable.mapNotNull { it.costAmount() }
    val comparableCost = comparableCosts.takeIf { it.size == comparable.size }?.sumOf { it }?.takeIf { it.signum() > 0 }
    val holdingRate = valuation.holdingPnl?.let { pnl -> comparableCost?.let { pnl.movePointRight(2).divide(it, 2, RoundingMode.HALF_UP) } }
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
        HoldingChanges(valuation.holdingPnlLabel, valuation.holdingPnl, holdingRate)
        if (data.tradingChange() != null) {
            val breakdown = data.getJSONObject("trading_day")
            var expanded by rememberSaveable(breakdown.optString("date")) { mutableStateOf(false) }
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起损益明细" else "查看损益明细 · ${breakdown.optInt("trade_count")} 笔成交")
            }
            if (expanded) {
                for ((key, label) in listOf("opening_mv" to "期初市值", "closing_mv" to "当前市值",
                        "purchases" to "买入金额", "sales" to "卖出金额", "fees" to "成交费税")) {
                    breakdown.folioNumber(key)?.let { InvestmentFact(label, "${it.investmentAmount()} 元") }
                }
                DataCaption("股票损益 = 当前市值 − 期初市值 − 买入金额 + 卖出金额 − 成交费税")
            }
        }
        if (caption.isNotEmpty()) Text(caption.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


private fun BigDecimal.unitPrice(): String {
    val rounded = setScale(6, RoundingMode.HALF_UP).stripTrailingZeros()
    return rounded.setScale(maxOf(rounded.scale(), 2)).toPlainString()
}

@Composable private fun HoldingChanges(label: String, amount: BigDecimal?, ratio: BigDecimal?, badge: Boolean = false) {
    if (amount == null && ratio == null) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
        if (amount != null) {
            Text(amount.compactInvestmentAmount(signed = true) + " 元", color = investmentChangeColor(amount), style = style)
        }
        if (ratio != null) {
            val ink = investmentChangeColor(ratio)
            val text = ratio.signedInvestmentAmount() + "%"
            if (badge) Surface(shape = CircleShape, border = BorderStroke(1.dp, ink)) {
                Text(text, Modifier.padding(horizontal = 6.dp), color = ink, style = style)
            } else Text(text, color = ink, style = style)
        }
    }
}

@Composable private fun StockHoldingRow(row: JSONObject, symbol: String, sort: HoldingSort, open: () -> Unit) {
    val market = row.folioNumber("mv")
    val name = row.folioText("name")
    val snapshot = row.folioText("valuation_basis") == "snapshot"
    val quotes = listOfNotNull(
        row.stockEstimateNote(),
        row.folioNumber("price")?.let { (if (snapshot) "快照价 " else "现价 ") + it.unitPrice() },
        shortDay(row.folioText("valuation_date"))?.takeIf { snapshot }?.let { "估值于 $it" },
        row.folioNumber("cost_price")?.let { "成本价 " + it.unitPrice() },
    )
    ShadowCard(onClick = open, onClickLabel = "查看持仓详情", padding = 14.dp) {
        ShadowSplitRow(leading = {
            Text(name ?: symbol, style = MaterialTheme.typography.titleMedium)
            if (quotes.isNotEmpty() || name != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (detail in listOf(symbol) + quotes) Text(detail, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }, trailing = {
            Text(if (snapshot) "快照市值" else "持仓市值", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(market?.let { "¥" + it.compactInvestmentAmount() } ?: "暂无", style =
                MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        })
        HoldingChanges("累计", row.folioNumber("pnl"), row.folioNumber("pnl_pct")?.movePointRight(2))
        HoldingChanges("现持仓较昨收", row.folioNumber("today_pnl"), row.folioNumber("today_change_pct")?.movePointRight(2), badge = true)
        when (sort) {
            HoldingSort.COST -> Text("持仓成本 " + (row.costAmount()?.compactInvestmentAmount()?.plus(" 元") ?: "—"),
                style = MaterialTheme.typography.bodySmall)
            HoldingSort.QUANTITY -> Text("持仓数量 " + row.folioValue("quantity", places = 6), style = MaterialTheme.typography.bodySmall)
            else -> Unit
        }
    }
}

@Composable private fun FundHoldingList(data: JSONObject, holdings: List<JSONObject>, initialQuery: String, navigate: (String) -> Unit) {
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    val prefs = LocalFoliantPreferences.current
    var sort by rememberSaveable {
        val saved = prefs?.getString("fund-sort", null)
        mutableStateOf(HoldingSort.entries.firstOrNull { it.name == saved } ?: HoldingSort.MARKET)
    }
    var ascending by rememberSaveable { mutableStateOf(prefs?.getBoolean("fund-ascending", false) ?: false) }
    val progress = remember(data) { data.fundNavProgress() }
    val disclosures = remember(holdings, progress) { holdings.associateWith { it.fundDisclosure(progress) } }
    val counts = remember(disclosures) { disclosures.values.mapNotNull { it?.filter }.groupingBy { it }.eachCount() }
    var filter by rememberSaveable(initialQuery) { mutableStateOf<DisclosureFilter?>(null) }
    val activeFilter = filter?.takeIf { it in counts }
    val exited = remember(data, query, activeFilter) {
        if (activeFilter == null) data.folioRows("exited").filter { it.matchesHolding(query.trim()) } else emptyList()
    }
    val denominator = remember(data) { data.folioNumber("total_mv") }
    val comparable = remember(holdings, denominator) {
        denominator != null && denominator.signum() > 0 && holdings.all { (it.fundMarketCny()?.signum() ?: -1) >= 0 }
    }
    val groups = remember(holdings) { holdings.groupBy { it.fundCurrency() } }
    val options = if (groups.size > 1) listOf(HoldingSort.MARKET, HoldingSort.CODE, HoldingSort.RETURN)
        else listOf(HoldingSort.MARKET, HoldingSort.CODE, HoldingSort.PNL, HoldingSort.RETURN, HoldingSort.FUND_DAILY_PNL, HoldingSort.COST)
    val effectiveSort = sort.takeIf { it in options } ?: HoldingSort.MARKET
    val visible = remember(holdings, query, effectiveSort, ascending, disclosures, activeFilter) {
        holdings.filter { (activeFilter == null || disclosures[it]?.filter == activeFilter) && it.matchesHolding(query.trim()) }
            .sortedWith(effectiveSort.order(ascending, funds = true))
    }
    val list = rememberLazyListState()
    LazyColumn(state = list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (query.isBlank()) item(key = "totals") {
            FolioBanner(if (data.folioNumber("total_mv") == null && data.folioNumber("known_mv") != null) "基金已知市值（部分）" else "已估值基金市值",
                (data.folioNumber("total_mv") ?: data.folioNumber("known_mv"))?.let { "¥" + it.investmentAmount() }, listOfNotNull(
                shortDay(data.folioText("as_of"))?.let { "核算日期 · $it" },
                "有估值 ${data.folioValue("valuation_count")} / ${data.folioValue("total_count")} 只"),
                emptyLabel = "暂无估值", emphasizedAmount = true) {
                HorizontalDivider(thickness = .5.dp)
                if (progress != null && holdings.isNotEmpty()) {
                    Text(progress.dateLabel, style = MaterialTheme.typography.labelLarge)
                    Text(progress.coverage, style = MaterialTheme.typography.titleMedium)
                    (progress.summary ?: "${progress.pending} 只待披露或核验".takeIf { progress.pending > 0 })?.let { DataCaption(it) }
                }
                if (progress?.closed != true || data.folioNumber("confirmed_daily_pnl") != null) {
                    val includesExits = !data.isNull("daily_pnl_position_count")
                    val count = data.folioValue(if (includesExits) "daily_pnl_count" else "fresh_count")
                    val total = data.folioValue(if (includesExits) "daily_pnl_position_count" else "total_count")
                    FolioMetrics("已确认当日盈亏" to data.fundPnl("confirmed_daily_pnl"), "盈亏覆盖" to "$count / $total 只",
                        changes = mapOf("已确认当日盈亏" to data.folioNumber("confirmed_daily_pnl")))
                    if (includesExits && (data.optJSONArray("exited")?.length() ?: 0) > 0) DataCaption("盈亏覆盖含当日清仓")
                }
                for ((currency, rows) in groups) {
                    if (groups.size > 1) Text("原币 · $currency", style = MaterialTheme.typography.labelLarge)
                    FundReturns(rows, rows.first().fundUnit())
                }
            }
        }
        item(key = "search") { ShadowSearchBar(query, { query = it.take(120); list.requestScrollToItem(0) }, "搜索名称或代码") }
        item {
            HoldingSortControls(options, effectiveSort, ascending) { next, direction ->
                prefs?.edit()?.putString("fund-sort", next.name)?.putBoolean("fund-ascending", direction)?.apply()
                sort = next
                ascending = direction
                list.requestScrollToItem(if (query.isBlank()) 1 else 0)
            }
        }
        if (counts.isNotEmpty()) item(key = "disclosure-filters") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (option in DisclosureFilter.entries) {
                    val count = counts[option] ?: continue
                    ShadowFilterChip(activeFilter == option, { filter = if (activeFilter == option) null else option },
                        label = { Text("${option.label} · $count") })
                }
            }
        }
        items(exited, key = { "exit-" + it.getString("code") }) { row ->
            val code = row.getString("code")
            ShadowCard(onClick = { navigate("fund-history/" + Uri.encode(code)) }, padding = 16.dp) {
                Column {
                    Text("当日清仓 · " + (row.folioText("name") ?: code))
                    DataCaption(row.folioNumber("today_pnl")?.let { "当日盈亏 ${it.compactInvestmentAmount(signed = true)} ${row.fundUnit()}" } ?: "当日盈亏待披露")
                }
            }
        }
        if (visible.isEmpty() && exited.isEmpty()) item { ShadowEmptyState(Mark.Investment, if (query.isBlank()) "暂无持仓。" else "没有匹配的持仓。") }
        items(visible, key = { it.getString("code") }) { row ->
            val symbol = row.getString("code")
            val unit = row.fundUnit()
            val amount = row.fundMarketCny()
            val share = if (comparable && amount != null && denominator != null && amount <= denominator)
                amount.divide(denominator, 6, RoundingMode.HALF_UP) else null
            ShadowCard(onClick = { navigate("fund/" + Uri.encode(symbol)) }, padding = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    ShadowSplitRow(leading = {
                        Text(row.folioText("name") ?: symbol, style = MaterialTheme.typography.titleMedium)
                        Text("$symbol · " + row.folioValue("shares", " 份", 6), style = MaterialTheme.typography.bodySmall)
                        disclosures[row]?.let { FolioBadge(it.label, it.filter == null) }
                        if (row.optBoolean("unknown_cost_history")) DataCaption("期初成本历史不全")
                    }, trailing = {
                        Text("市值 " + (row.folioNumber("mv")?.compactInvestmentAmount()?.plus(" $unit") ?: "暂无"),
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                        row.folioNumber("pnl")?.let { pnl ->
                            Text("持有盈亏 ${pnl.compactInvestmentAmount(signed = true)} $unit", color = investmentChangeColor(pnl),
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                        }
                        row.folioNumber("pnl_pct")?.movePointRight(2)?.let { rate ->
                            Text("持有收益率 ${rate.signedInvestmentAmount()}%", color = investmentChangeColor(rate),
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                        }
                    })
                    val disclosure = listOfNotNull(
                        row.folioText("nav_date")?.let { "披露 $it" },
                        row.disclosureText("nav", " $unit").takeUnless { it == "未披露" }?.let { row.navLabel() + " " + it },
                        row.folioNumber("income_per_10000")?.let { "每万份收益 ${it.display(4)} $unit" },
                        row.folioNumber("yield_7d")?.let { "七日年化 ${it.display(4)}%" },
                    )
                    if (disclosure.isNotEmpty()) Text(disclosure.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    row.folioNumber("today_pnl")?.let { pnl ->
                        Text("当日盈亏 ${pnl.compactInvestmentAmount(signed = true)} $unit", color = investmentChangeColor(pnl),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                    }
                    if (unit != "元") DataCaption(amount?.let { "折合 ${it.investmentAmount()} 元" } ?: "暂无人民币折算")
                    if (share != null && amount != null && denominator != null) {
                        Text("已估值市值占比 " + allocationShare(amount, denominator),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                        CostShareBar(share)
                    }
                }
            }
        }
    }
}

@Composable private fun FundReturns(holdings: List<JSONObject>, unit: String) {
    val costs = remember(holdings) { holdings.filterNot { it.optBoolean("unknown_cost_history") }.mapNotNull { it.folioNumber("cost") } }
    val returns = remember(holdings) { holdings.filterNot { it.optBoolean("unknown_cost_history") }.mapNotNull { it.folioNumber("pnl") } }
    val totalCost = costs.takeIf { it.isNotEmpty() }?.sumOf { it }
    val totalPnl = returns.takeIf { it.isNotEmpty() }?.sumOf { it }
    val comparableReturns = remember(holdings) {
        holdings.filterNot { it.optBoolean("unknown_cost_history") }.mapNotNull { row ->
            val cost = row.folioNumber("cost") ?: return@mapNotNull null
            val pnl = row.folioNumber("pnl") ?: return@mapNotNull null
            (cost to pnl).takeIf { cost.signum() > 0 }
        }
    }
    val comparableCost = comparableReturns.sumOf { it.first }
    val totalRate = if (comparableCost.signum() > 0) comparableReturns.sumOf { it.second }.movePointRight(2)
        .divide(comparableCost, 2, RoundingMode.HALF_UP) else null
    val costLabel = if (costs.size == holdings.size) "基金总成本" else "已知基金成本"
    val pnlLabel = if (returns.size == holdings.size) "总持有盈亏" else "已知持有盈亏"
    val rateLabel = if (comparableReturns.size == holdings.size) "总收益率" else "已知成本收益率"
    val totals = listOfNotNull(
        totalCost?.let { costLabel to (it.investmentAmount() + " $unit") },
        totalPnl?.let { pnlLabel to (it.signedInvestmentAmount() + " $unit") },
        totalRate?.let { rateLabel to (it.signedInvestmentAmount() + "%") },
    )
    if (totals.isNotEmpty()) FolioMetrics(*totals.toTypedArray(), changes = mapOf(pnlLabel to totalPnl, rateLabel to totalRate))
}

@Composable private fun HoldingDetail(row: JSONObject, funds: Boolean, data: JSONObject, refresh: () -> Unit, canRefresh: Boolean,
    history: () -> Unit) {
    val unit = if (funds) row.fundUnit() else "元"
    val progress = remember(data, funds) { if (funds) data.fundNavProgress() else null }
    val fields = if (funds) listOf("份额" to row.folioValue("shares", " 份", 6), "单位成本" to row.folioValue("cost_nav", " $unit", 6),
        "持仓成本" to row.folioValue("cost", " $unit"), row.navLabel() to row.disclosureText("nav", " $unit"),
        "披露日期" to (row.folioText("nav_date") ?: "待披露"), "当日盈亏" to row.fundPnl("today_pnl"),
        "持有盈亏" to row.fundPnl("pnl"), "持有收益率" to (row.folioNumber("pnl_pct")?.movePointRight(2)?.signedInvestmentAmount()?.plus("%") ?: "暂无"))
    else listOf("持仓数量" to row.folioValue("quantity", "", 6), "单位成本" to row.folioValue("cost_price", " $unit", 6))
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
            FolioBanner("$label · ${if (funds) row.fundCurrency() else "CNY"}", hero?.let { if (unit == "元") "¥" + it.investmentAmount() else it.investmentAmount() }, listOfNotNull(
                row.getString("code"), if (funds) shortDay(data.folioText("as_of"))?.let { "核算日期 · $it" } else null,
                if (funds) row.fundDisclosure(progress)?.label else null,
                if (funds && unit != "元") row.fundMarketCny()?.let { "折合 ${it.investmentAmount()} 元" } ?: "暂无人民币折算" else null), emphasizedAmount = true, highlight = hero != null) {
                if (!funds) {
                    HoldingChanges("累计", row.folioNumber("pnl"), row.folioNumber("pnl_pct")?.movePointRight(2))
                    HoldingChanges("现持仓较昨收", row.folioNumber("today_pnl"), row.folioNumber("today_change_pct")?.movePointRight(2), badge = true)
                }
            }
        }
        item { OutlinedButton(onClick = history) { Text(if (funds) "查看历史披露与流水" else "查看这只证券的成交") } }
        item {
            ShadowCard(padding = 16.dp) {
                Text(if (funds) "份额与成本" else "持仓构成", style = MaterialTheme.typography.titleMedium)
                val breakdown = if (funds) fields.take(3) else fields + ("持仓成本" to (row.costAmount()?.investmentAmount()?.plus(" $unit") ?: "暂无"))
                FolioMetrics(*breakdown.toTypedArray())
            }
        }
        if (!funds && row.folioNumber("price") != null) item { ShadowCard(padding = 16.dp) { StockQuoteDetails(row) } }
        if (funds) {
            item {
                ShadowCard(padding = 16.dp) {
                    Text("最新披露", style = MaterialTheme.typography.titleMedium)
                    if (!row.optBoolean("exited")) progress?.let { DataCaption(it.dateLabel) }
                    FolioMetrics(*fields.subList(3, 5).toTypedArray())
                    if (row.folioText("unit_nav_kind") == "accounting_reference") {
                        FolioMetrics("每万份收益（$unit）" to row.disclosureText("income_per_10000"),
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

private fun JSONObject.stockEstimateNote(): String? = listOfNotNull(
    "报价异常，已忽略".takeIf { optBoolean("quote_anomaly") },
    folioNumber("estimated_mv")?.let { "按 ${folioText("estimate_date")} 价格估算 ${it.investmentAmount()} 元，未计入市值" }
).joinToString(" · ").ifEmpty { null }

@Composable private fun StockQuoteDetails(row: JSONObject) {
    row.stockEstimateNote()?.let { DataCaption(it) }
    val saved = row.folioText("valuation_basis") == "snapshot"
    val stamp = row.folioText("quote_as_of")?.let(TradeTime::parse)
    val caption = if (saved) shortDay(row.folioText("valuation_date"))
        else stamp?.takeUnless { it.day == "日期未提供" }?.let { "${shortDay(it.day)} ${it.time.take(5)}" }
    Text(if (saved) "快照估值" else "行情估值", style = MaterialTheme.typography.titleMedium)
    if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FolioMetrics(
        (if (saved) "快照价格（元）" else "现价（元）") to row.folioValue("price", places = 6),
        "证券市值（元）" to row.folioValue("mv")
    )
}
