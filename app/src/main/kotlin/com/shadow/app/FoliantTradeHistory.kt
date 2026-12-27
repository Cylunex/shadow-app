package com.shadow.app

import androidx.core.content.edit
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.shadow.bot.ApiFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.text.NumberFormat
import java.util.Locale
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun BigDecimal?.investmentText(): String {
    val value = this?.stripTrailingZeros() ?: return "—"
    if (value.abs() < BigDecimal(1000)) return value.toPlainString()
    return NumberFormat.getNumberInstance(Locale.CHINA).apply {
        maximumFractionDigits = value.scale().coerceAtLeast(0)
    }.format(value)
}

private val tradingZone = ZoneId.of("Asia/Shanghai")
private val timeText = DateTimeFormatter.ofPattern("HH:mm:ss")
private const val TRADE_SCAN_LIMIT = 6

internal data class TradeTime(val day: String, val time: String) {
    fun overviewTime(today: LocalDate = LocalDate.now(tradingZone), fallback: String = day): String {
        val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return fallback
        val label = when (date) {
            today -> "今天"
            today.minusDays(1) -> "昨天"
            else -> shortDay(day, today).orEmpty()
        }
        return "$label ${time.take(5)}"
    }
    companion object {
        fun parse(raw: String?): TradeTime {
            val source = raw?.replace(' ', 'T') ?: return TradeTime("日期未提供", "—")
            val moment = runCatching { OffsetDateTime.parse(source).atZoneSameInstant(tradingZone).toLocalDateTime() }
                .getOrNull() ?: runCatching { LocalDateTime.parse(source) }.getOrNull()
            return if (moment == null) TradeTime("日期未提供", raw)
                else TradeTime(moment.toLocalDate().toString(), moment.format(timeText))
        }
    }
}

private data class DatedTrade(val id: Long, val stamp: TradeTime, val row: JSONObject) {
    val side = row.folioText("trade_type") ?: "方向未记录"
    val date = runCatching { LocalDate.parse(stamp.day) }.getOrNull()
}

private enum class TradePeriod(val label: String) {
    ALL("全部日期"), WEEK("近一周"), MONTH("近一月"), QUARTER("近三月");

    fun start(today: LocalDate): LocalDate? = when (this) {
        ALL -> null
        WEEK -> today.minusDays(6)
        MONTH -> today.minusMonths(1)
        QUARTER -> today.minusMonths(3)
    }
}

private enum class TradeDirection(val label: String, val parameter: String? = null) {
    ALL("全部方向"), BUY("买入", "buy"), SELL("卖出", "sell")
}

private data class TradeFilters(val query: String, val start: LocalDate?, val end: LocalDate?,
    val direction: TradeDirection, val serverSide: Boolean) {
    fun path(cursor: String?): String = foliantTradePagePath(
        cursor, start.takeIf { serverSide }, end.takeIf { serverSide }, direction.parameter.takeIf { serverSide },
    )
}

@Composable internal fun FoliantTradesBrowser(
    initialQuery: String, read: suspend (String, String) -> JSONObject,
    onOpen: (Long) -> Unit, onDenied: (ApiFailure) -> Unit,
    pages: MutableMap<Pair<String, String>, JSONObject> = remember { mutableMapOf() },
    serverFilters: Boolean = false,
) {
    var input by rememberSaveable(initialQuery) { mutableStateOf(initialQuery.take(120)) }
    var query by remember(initialQuery) { mutableStateOf(input.trim()) }
    LaunchedEffect(input) {
        if (query != input.trim()) {
            delay(250)
            query = input.trim()
        }
    }
    val prefs = LocalFoliantPreferences.current
    var daily by rememberSaveable(initialQuery) { mutableStateOf(initialQuery.isBlank() && prefs?.getBoolean("daily", true) != false) }
    var period by rememberSaveable { mutableStateOf(TradePeriod.ALL) }
    var direction by rememberSaveable { mutableStateOf(TradeDirection.ALL) }
    val today = LocalDate.now(tradingZone)
    val start = period.start(today)
    val filters = TradeFilters(query, start, today.takeIf { start != null }, direction, serverFilters)
    var expanded by rememberSaveable(filters) { mutableStateOf<String?>(null) }
    val readLatest by rememberUpdatedState(read)
    val deny by rememberUpdatedState(onDenied)
    val list = rememberLazyListState()
    var anchor by rememberSaveable(filters) { mutableIntStateOf(-1) }
    var offset by rememberSaveable(filters) { mutableIntStateOf(0) }
    var savedPages by rememberSaveable(filters) { mutableIntStateOf(0) }
    var loaded by remember(filters) { mutableIntStateOf(0) }
    val rows = remember(filters) { mutableStateListOf<DatedTrade>() }
    val ids = remember(filters) { mutableSetOf<Long>() }
    var next by remember(filters) { mutableStateOf<String?>(null) }
    var busy by remember(filters) { mutableStateOf(true) }
    var error by remember(filters) { mutableStateOf<String?>(null) }
    var request by remember(filters) { mutableIntStateOf(0) }
    var refreshing by remember(filters) { mutableStateOf(false) }
    val seen = remember(filters) { mutableSetOf<String>() }
    LaunchedEffect(filters, request) {
        busy = true
        error = null
        try {
            // A single local filter request may skip several pages. Restore the actual
            // cursor depth from cache without lifting the network limit on a cold start.
            val restoring = loaded < savedPages
            val target = when {
                restoring -> savedPages
                serverFilters -> loaded + 1
                else -> loaded + TRADE_SCAN_LIMIT
            }
            var reads = 0
            while (loaded < target && (loaded == 0 || next != null)) {
                val cursor = next
                val path = filters.path(cursor)
                val key = query to path
                val cached = pages[key]
                if (cached == null && reads >= TRADE_SCAN_LIMIT) break
                val page = cached ?: readLatest.readActive(path, query).also { reads++ }
                val records = page.getJSONArray("records")
                val batch = List(records.length()) { index ->
                    val row = records.getJSONObject(index)
                    val id = row.getLong("id")
                    require(id > 0)
                    DatedTrade(id, TradeTime.parse(row.folioText("trade_time")), row)
                }
                val after = if (page.isNull("next_cursor")) null else page.getString("next_cursor")
                check(after == null || foliantTradeCursor.matches(after) && after != cursor && after !in seen) { "成交分页已变化，请刷新。" }
                pages[key] = page
                if (loaded == 0) {
                    rows.clear()
                    ids.clear()
                }
                val additions = batch.filter { trade ->
                    val matches = serverFilters || (direction == TradeDirection.ALL || direction.label == trade.side) &&
                        (start == null || trade.date != null && trade.date in start..today)
                    matches && ids.add(trade.id)
                }
                rows.addAll(additions)
                cursor?.let(seen::add)
                // The server sorts by actual trade time, newest first.
                val olderThanPeriod = !serverFilters && start != null && batch.any { it.date != null && it.date < start }
                next = after.takeUnless { olderThanPeriod }
                loaded++
                if (!restoring || next == null) {
                    savedPages = loaded
                    if (additions.isNotEmpty()) break
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (failure is ApiFailure && failure.status in setOf(401, 403)) {
                rows.clear()
                ids.clear()
                seen.clear()
                loaded = 0
                savedPages = 0
                next = null
                pages.clear()
                deny(failure)
            }
            error = (failure as? ApiFailure)?.message ?: "未能读取成交记录。"
        } finally {
            if (kotlin.coroutines.coroutineContext.isActive) {
                busy = false
                refreshing = false
            }
        }
    }
    val byDay = remember(rows.toList()) { rows.groupBy { it.stamp.day } }
    val lastDay = remember(byDay) { byDay.keys.lastOrNull() }
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val stacked = with(LocalDensity.current) { (windowWidth.toDp() - 32.dp) / fontScale < 280.dp }
    LaunchedEffect(filters, byDay, busy, error) {
        if (!busy && error == null && loaded >= savedPages && anchor >= 0) {
            val recordCount = if (daily) byDay[expanded]?.size ?: 0 else rows.size
            val target = anchor.coerceAtMost(recordCount + byDay.size)
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > target }
            list.scrollToItem(target, offset)
            anchor = -1
        }
    }
    val refresh: () -> Unit = {
        if (!busy) {
            pages.clear()
            seen.clear()
            loaded = 0
            next = null
            savedPages = 0
            busy = true
            refreshing = true
            request++
        }
    }
    val tradeItems: LazyListScope.() -> Unit = {
        item(key = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ShadowSearchBar(input, { input = it.take(120) }, "搜索成交")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FoliantFilterMenu(period, TradePeriod.entries, TradePeriod::label) { period = it }
                    FoliantFilterMenu(direction, TradeDirection.entries, TradeDirection::label) { direction = it }
                    FoliantFilterMenu(daily, listOf(initialQuery.isBlank(), initialQuery.isNotBlank()),
                        { if (it) "按日汇总" else "逐笔明细" }) {
                        daily = it
                        if (initialQuery.isBlank()) prefs?.edit { putBoolean("daily", it) }
                    }
                }
                if (error != null) {
                    Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { busy = true; request++ }) { Text("重试") }
                }
                if (busy && loaded == 0 && !refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!daily && !stacked && rows.isNotEmpty()) TradeTableHeader()
            }
        }
        for ((day, batch) in byDay) {
            item(key = "day/$day") {
                if (daily) {
                    DailyTradeTotals(day, batch, expanded == day, includeNet = direction == TradeDirection.ALL,
                        canHaveMore = next != null && day == lastDay) {
                        expanded = if (expanded == day) null else day
                    }
                    if (expanded == day && !stacked) TradeTableHeader()
                } else Text(day, Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (daily && expanded != day) continue
            items(batch, key = { it.id }) { trade ->
                ExecutionRow(trade, stacked) {
                    anchor = list.firstVisibleItemIndex
                    offset = list.firstVisibleItemScrollOffset
                    onOpen(trade.id)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        item {
            when {
                busy && !refreshing && loaded > 0 -> Row(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BusyMark(Mark.Investment, 18.dp)
                    Text("正在加载更多成交…", style = MaterialTheme.typography.bodySmall)
                }
                busy || error != null -> Unit
                next != null -> {
                    if (rows.isEmpty()) Text("已读记录中没有匹配的成交。")
                    OutlinedButton(onClick = { busy = true; request++ }) { Text("更多成交") }
                }
                rows.isEmpty() -> ShadowEmptyState(Mark.Investment,
                    if (query.isBlank() && start == null && direction == TradeDirection.ALL) "暂无成交记录" else "没有匹配的成交记录")
            }
        }
    }
    ShadowRefresh(refreshing, refresh, "刷新成交记录", Modifier.fillMaxSize()) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), content = tradeItems)
    }
}

@Composable internal fun <T> FoliantFilterMenu(selection: T, options: List<T>, label: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ShadowFilterChip(selection != options.first(), { open = true }, label = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label(selection))
                Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(16.dp))
            }
        })
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) }, onClick = { open = false; select(option) })
            }
        }
    }
}

@Composable private fun TradeTableHeader() {
    FolioTableHeader("证券／时间" to 1.3f, "价格／数量" to .9f, "成交额／方向" to 1f)
}

@Composable private fun ExecutionRow(trade: DatedTrade, stacked: Boolean, open: () -> Unit) {
    val row = trade.row
    val code = row.folioText("code")
    val name = row.folioText("name") ?: code ?: "成交记录"
    val identity = listOfNotNull(code?.takeUnless { it == name }, trade.stamp.time).joinToString(" · ")
    val price = row.folioNumber("price").investmentText()
    val quantity = row.folioNumber("quantity").investmentText()
    val amount = row.folioNumber("amount")?.investmentAmount() ?: "—"
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).heightIn(min = 50.dp).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FolioTableCell(name, identity, Modifier.weight(1.3f))
            if (!stacked) FolioTableCell(price, quantity, Modifier.weight(.9f), endAligned = true)
            FolioTableCell(if (stacked && amount != "—") "$amount 元" else amount, trade.side, Modifier.weight(1f), endAligned = true,
                secondaryColor = investmentTradeColor(trade.side))
        }
        if (stacked) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FolioTableCell("成交价 $price", null, Modifier.weight(1.3f))
            FolioTableCell("成交量 $quantity", null, Modifier.weight(1f), endAligned = true)
        }
    }
}

@Composable private fun DailyTradeTotals(day: String, rows: List<DatedTrade>, expanded: Boolean, includeNet: Boolean,
    canHaveMore: Boolean, toggle: () -> Unit) {
    val sides = remember(rows) { rows.groupBy(DatedTrade::side) }
    val amounts = remember(sides) {
        sides.mapValues { (_, trades) ->
            val values = trades.mapNotNull { it.row.folioNumber("amount") }
            if (values.size == trades.size) values.fold(BigDecimal.ZERO, BigDecimal::add) else null
        }
    }
    val denominator = amounts.values.filterNotNull().fold(BigDecimal.ZERO, BigDecimal::add)
    val comparable = denominator.signum() > 0 && amounts.values.all { it != null && it.signum() >= 0 }
    val buySell = comparable && sides.keys.all { it == "买入" || it == "卖出" }
    ShadowCard(Modifier.padding(bottom = 8.dp), onClick = toggle, padding = 12.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(day, style = MaterialTheme.typography.titleLarge)
            Text(if (canHaveMore) "已载入 ${rows.size} 笔 · 这一天可能还有成交" else "已载入 ${rows.size} 笔", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (includeNet && buySell) {
                val buy = amounts["买入"] ?: BigDecimal.ZERO
                val sell = amounts["卖出"] ?: BigDecimal.ZERO
                val difference = buy - sell
                val netSide = when (difference.signum()) { 1 -> "买入"; -1 -> "卖出"; else -> "" }
                val label = if (netSide.isEmpty()) "买卖成交额差" else "净${netSide}成交额"
                val scope = if (canHaveMore) "已载入 · " else ""
                Text("$scope$label ${difference.abs().investmentAmount()} 元", style = MaterialTheme.typography.titleMedium,
                    color = investmentTradeColor(netSide))
                Row(Modifier.fillMaxWidth().height(7.dp).clip(CircleShape)) {
                    for ((amount, side) in listOf(buy to "买入", sell to "卖出")) {
                        val share = amount.divide(denominator, MathContext.DECIMAL64).toFloat()
                        if (share > 0) Spacer(Modifier.weight(share).fillMaxHeight().background(investmentTradeColor(side)))
                    }
                }
            }
            for ((side, trades) in sides) {
                val amount = amounts[side]
                val label = amount?.let { "${it.investmentAmount()} 元" } ?: "金额未完整"
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.size(8.dp).background(investmentTradeColor(side), CircleShape))
                    Text("$side ${trades.size} 笔 · $label", style = MaterialTheme.typography.bodyMedium,
                        color = investmentTradeColor(side))
                }
            }
            val fees = listOf("commission" to "佣金", "tax" to "税费").mapNotNull { (field, label) ->
                val values = rows.mapNotNull { it.row.folioNumber(field) }
                if (values.isEmpty()) null else {
                    val coverage = if (values.size == rows.size) "" else "（${values.size}/${rows.size} 笔）"
                    "$label ${values.sumOf { it }.investmentAmount()} 元$coverage"
                }
            }
            if (fees.isNotEmpty()) Text(fees.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            Text(if (expanded) "收起明细" else "查看逐笔明细", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable private fun investmentTradeColor(side: String): Color = investmentDirectionColor(when (side) {
    "买入" -> 1
    "卖出" -> -1
    else -> null
})

@Composable internal fun FoliantReadPage(
    path: String, read: suspend (String, String) -> JSONObject, onDenied: (ApiFailure) -> Unit,
    header: @Composable (refresh: () -> Unit, canRefresh: Boolean) -> Unit = { _, _ -> },
    pullRefreshLabel: String? = null,
    revision: Int = 0,
    content: @Composable (JSONObject, refresh: () -> Unit, canRefresh: Boolean) -> Unit,
) {
    val currentRead by rememberUpdatedState(read)
    val deny by rememberUpdatedState(onDenied)
    var attempt by remember(path) { mutableIntStateOf(0) }
    var value by remember(path) { mutableStateOf<JSONObject?>(null) }
    var error by remember(path, attempt, revision) { mutableStateOf<String?>(null) }
    var loading by remember(path, attempt, revision) { mutableStateOf(true) }
    LaunchedEffect(path, attempt, revision) {
        try {
            value = currentRead.readActive(path, "")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (failure is ApiFailure && failure.status in setOf(401, 403, 404, 410)) {
                value = null
                if (failure.status in setOf(401, 403)) deny(failure)
            }
            error = (failure as? ApiFailure)?.message ?: "暂时无法读取投资记录。"
        } finally { loading = false }
    }
    val data = value
    val refresh: () -> Unit = {
        if (!loading) {
            loading = true
            attempt++
        }
    }
    Column(Modifier.fillMaxSize()) {
        header(refresh, !loading)
        if (data != null) {
            val retained: @Composable () -> Unit = {
                Column(Modifier.fillMaxSize()) {
                    error?.let { message ->
                        TextButton(onClick = refresh) { Text("$message 点击重试", color = MaterialTheme.colorScheme.error) }
                    }
                    Box(Modifier.weight(1f)) { content(data, refresh, !loading) }
                }
            }
            val body = Modifier.weight(1f).fillMaxWidth()
            if (pullRefreshLabel != null) ShadowRefresh(loading, refresh, pullRefreshLabel, body) { retained() }
            else Box(body) { retained() }
        } else Column(Modifier.fillMaxWidth().padding(16.dp)) {
            val message = error
            if (message == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = refresh) { Text("重试") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FoliantTradeDetail(
    tradeId: Long, read: suspend (String, String) -> JSONObject, onAsk: suspend (JSONObject) -> Unit,
    onDenied: (ApiFailure) -> Unit, onBack: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var asking by remember(tradeId) { mutableStateOf(false) }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)) {
        FoliantReadPage("trades/$tradeId", read, onDenied, pullRefreshLabel = "刷新成交详情", header = { refresh, canRefresh ->
            InvestmentTopBar(onBack, title = "成交详情", backLabel = "返回成交记录", scrollBehavior = scroll,
                actions = { ShadowRefreshButton("刷新成交详情", canRefresh, refresh) })
        }) { row, refresh, canRefresh ->
            if (row.optLong("id", -1L) != tradeId) {
                Column(Modifier.padding(16.dp)) {
                    Text("成交编号与所选记录不同，请重新读取。")
                    TextButton(onClick = refresh, enabled = canRefresh) { Text("重试") }
                }
            } else Column(Modifier.fillMaxSize()) {
                val stamp = TradeTime.parse(row.folioText("trade_time"))
                val side = row.folioText("trade_type") ?: "方向未记录"
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { FolioBanner(row.folioText("name") ?: "成交记录", row.folioNumber("amount")?.let { it.investmentAmount() + " 元" },
                        listOfNotNull(row.folioText("code")), emptyLabel = "金额未提供") }
                    item {
                        ShadowCard(padding = 12.dp) {
                            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                InvestmentFact("成交方向", side, investmentTradeColor(side))
                                InvestmentFact("成交时间（北京时间）", "${stamp.day}  ${stamp.time}")
                            }
                            FolioMetrics("成交价（元）" to row.folioNumber("price").investmentText(),
                                "成交数量" to row.folioNumber("quantity").investmentText())
                            FolioMetrics("佣金（元）" to (row.folioNumber("commission")?.investmentAmount() ?: "—"),
                                "税费（元）" to (row.folioNumber("tax")?.investmentAmount() ?: "—"))
                            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (side == "卖出") {
                                    val realized = row.folioNumber("profit_loss")
                                    InvestmentFact(if (row.optBoolean("profit_loss_estimated")) "推算已实现盈亏（元）" else "已实现盈亏（元）", realized?.signedInvestmentAmount() ?: if (row.has("fees_known") && !row.optBoolean("fees_known")) "费税缺失，无法核验" else "暂无",
                                        investmentChangeColor(realized))
                                }
                                row.folioText("source")?.let { source ->
                                    InvestmentFact("成交来源", when (source) {
                                        "ui_manual" -> "手动录入"
                                        "mobile:ths-shake" -> "手机截图导入"
                                        "bulk_import", "import_trades" -> "批量导入"
                                        else -> source
                                    })
                                }
                                row.folioText("note")?.let { InvestmentFact("备注", it) }
                                InvestmentFact("成交编号", tradeId.toString())
                            }
                        }
                    }
                }
                AskAssistantBar(label = if (asking) "正在核对账本…" else "问助手", enabled = !asking) {
                    if (!asking) {
                        asking = true
                        scope.launch { try { onAsk(row) } finally { asking = false } }
                    }
                }
            }
        }
    }
}

@Composable internal fun InvestmentFact(label: String, value: String, color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, color = color, style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"))
    }
}
