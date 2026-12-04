package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.shadow.bot.ApiFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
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
}

private val tradeCursor = Regex("v1[.]-?[0-9]{1,18}[.][1-9][0-9]{0,18}")

@Composable internal fun FoliantTradesBrowser(
    initialQuery: String, read: suspend (String, String) -> JSONObject,
    onOpen: (Long) -> Unit, onDenied: (ApiFailure) -> Unit,
    pages: MutableMap<Pair<String, String>, JSONObject> = remember { mutableMapOf() },
) {
    var input by rememberSaveable(initialQuery) { mutableStateOf(initialQuery.take(120)) }
    val query = input.trim()
    var daily by rememberSaveable { mutableStateOf(initialQuery.isBlank()) }
    var expanded by rememberSaveable(query) { mutableStateOf<String?>(null) }
    val readLatest by rememberUpdatedState(read)
    val deny by rememberUpdatedState(onDenied)
    val list = rememberLazyListState()
    var anchor by rememberSaveable(query) { mutableIntStateOf(-1) }
    var offset by rememberSaveable(query) { mutableIntStateOf(0) }
    var depth by rememberSaveable(query) { mutableIntStateOf(1) }
    var loaded by remember(query) { mutableIntStateOf(0) }
    var rows by remember(query) { mutableStateOf(emptyList<DatedTrade>()) }
    var next by remember(query) { mutableStateOf<String?>(null) }
    var busy by remember(query) { mutableStateOf(true) }
    var error by remember(query) { mutableStateOf<String?>(null) }
    var retry by remember(query) { mutableIntStateOf(0) }
    val seen = remember(query) { mutableSetOf<String>() }
    LaunchedEffect(query, depth, retry) {
        busy = true
        error = null
        try {
            if (loaded == 0 && query.isNotEmpty()) delay(250)
            while (loaded < depth && (loaded == 0 || next != null)) {
                val cursor = next
                val path = cursor?.let { "trades?cursor=$it" } ?: "trades"
                val key = query to path
                val page = pages[key] ?: readLatest(path, query)
                val records = page.getJSONArray("records")
                val batch = List(records.length()) { index ->
                    val row = records.getJSONObject(index)
                    val id = row.getLong("id")
                    require(id > 0)
                    DatedTrade(id, TradeTime.parse(row.folioText("trade_time")), row)
                }
                val after = if (page.isNull("next_cursor")) null else page.getString("next_cursor")
                check(after == null || tradeCursor.matches(after) && after != cursor && after !in seen) { "成交分页已变化，请刷新。" }
                pages[key] = page
                rows = (rows + batch).distinctBy(DatedTrade::id)
                cursor?.let(seen::add)
                next = after
                loaded++
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (failure is ApiFailure && failure.status in setOf(401, 403)) {
                rows = emptyList()
                seen.clear()
                loaded = 0
                next = null
                pages.clear()
                deny(failure)
            }
            error = (failure as? ApiFailure)?.message ?: "未能读取成交记录。"
        } finally {
            busy = false
        }
    }
    val byDay = remember(rows) { rows.groupBy { it.stamp.day } }
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val stackAmount = with(LocalDensity.current) { windowWidth.toDp() / fontScale < 360.dp }
    LaunchedEffect(query, byDay, busy, error) {
        if (!busy && error == null && anchor >= 0) {
            val recordCount = if (daily) byDay[expanded]?.size ?: 0 else rows.size
            val target = anchor.coerceAtMost(recordCount + byDay.size)
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > target }
            list.scrollToItem(target, offset)
            anchor = -1
        }
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FolioHeading("成交记录", refresh = {
                    pages.clear()
                    seen.clear(); loaded = 0; next = null; rows = emptyList()
                    depth = 1; retry++; anchor = 0; offset = 0
                }, enabled = !busy)
                ShadowSearchBar(input, { input = it.take(120) }, "搜索成交")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShadowFilterChip(daily, { daily = true }, label = { Text("按日汇总") })
                    ShadowFilterChip(!daily, { daily = false }, label = { Text("逐笔明细") })
                }
            }
        }
        for ((day, batch) in byDay) {
            item(key = "day/$day") {
                if (daily) DailyTradeTotals(day, batch, expanded == day) { expanded = if (expanded == day) null else day }
                else Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(day, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    val counts = remember(batch) { batch.groupingBy(DatedTrade::side).eachCount() }
                    Text("已载入 · " + counts.entries.joinToString("  /  ") { "${it.key} ${it.value} 笔" },
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (daily && expanded != day) continue
            itemsIndexed(batch, key = { _, trade -> trade.id }) { index, trade ->
                if (index > 0) ShadowRowDivider()
                val row = trade.row
                val amount = row.folioNumber("amount")?.let { it.moneyText() + " 元" }.orEmpty()
                val details = listOfNotNull(row.folioText("trade_type"), row.folioText("code"), trade.stamp.time).joinToString(" · ")
                ShadowRow(Mark.Investment, row.folioText("name") ?: row.folioText("code") ?: "成交记录",
                    note = if (stackAmount && amount.isNotEmpty()) "$amount\n$details" else details,
                    value = if (stackAmount) "" else amount, titleMaxLines = 2) {
                    anchor = list.firstVisibleItemIndex
                    offset = list.firstVisibleItemScrollOffset
                    onOpen(trade.id)
                }
            }
        }
        item {
            when {
                busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> Column { Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { retry++ }) { Text("重试") } }
                next != null -> OutlinedButton(onClick = { depth = loaded + 1 }) { Text("更多成交") }
                rows.isEmpty() -> ShadowEmptyState(Mark.Investment, if (query.isBlank()) "暂无成交记录" else "没有匹配的成交记录")
            }
        }

    }
}

@Composable private fun DailyTradeTotals(day: String, rows: List<DatedTrade>, expanded: Boolean, toggle: () -> Unit) {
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
    ShadowCard(onClick = toggle, padding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(day, style = MaterialTheme.typography.titleLarge)
            Text("已载入 ${rows.size} 笔", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (buySell) {
                val buy = amounts["买入"] ?: BigDecimal.ZERO
                val sell = amounts["卖出"] ?: BigDecimal.ZERO
                val difference = buy - sell
                val label = when (difference.signum()) { 1 -> "净买入成交额"; -1 -> "净卖出成交额"; else -> "买卖成交额差" }
                Text("$label ${difference.abs().moneyText()} 元", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth().height(7.dp).clip(CircleShape)) {
                    for ((amount, mark) in listOf(buy to Mark.Investment, sell to Mark.Assistant)) {
                        val share = amount.divide(denominator, MathContext.DECIMAL64).toFloat()
                        if (share > 0) Spacer(Modifier.weight(share).fillMaxHeight().background(mark.ink))
                    }
                }
            }
            for ((side, trades) in sides) {
                val amount = amounts[side]
                val label = amount?.let { "${it.investmentText()} 元" } ?: "金额未完整"
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val color = when (side) { "买入" -> Mark.Investment.ink; "卖出" -> Mark.Assistant.ink; else -> Mark.Overview.ink }
                    Spacer(Modifier.size(8.dp).background(color, CircleShape))
                    Text("$side ${trades.size} 笔 · $label", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text(if (expanded) "收起明细" else "查看逐笔明细", style = MaterialTheme.typography.labelLarge,
                color = Mark.Investment.ink)
        }
    }
}

@Composable internal fun FoliantReadPage(
    path: String, read: suspend (String, String) -> JSONObject, onDenied: (ApiFailure) -> Unit,
    header: @Composable (refresh: () -> Unit, enabled: Boolean) -> Unit = { _, _ -> },
    content: @Composable (JSONObject, () -> Unit) -> Unit,
) {
    val currentRead by rememberUpdatedState(read)
    val deny by rememberUpdatedState(onDenied)
    var attempt by remember(path) { mutableIntStateOf(0) }
    var value by remember(path, attempt) { mutableStateOf<JSONObject?>(null) }
    var error by remember(path, attempt) { mutableStateOf<String?>(null) }
    LaunchedEffect(path, attempt) {
        try {
            value = currentRead(path, "")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (failure is ApiFailure && failure.status in setOf(401, 403)) deny(failure)
            error = (failure as? ApiFailure)?.message ?: "暂时无法读取投资记录。"
        }
    }
    val data = value
    header({ attempt++ }, data != null || error != null)
    if (data != null) content(data) { attempt++ }
    else Column(Modifier.fillMaxWidth().padding(16.dp)) {
        val message = error
        if (message == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
            Text(message, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { attempt++ }) { Text("重试") }
        }
    }
}

@Composable internal fun FoliantTradeDetail(
    tradeId: Long, read: suspend (String, String) -> JSONObject, onAsk: suspend (JSONObject) -> Unit,
    onDenied: (ApiFailure) -> Unit, onBack: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var asking by remember(tradeId) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        FoliantReadPage("trades/$tradeId", read, onDenied, header = { refresh, enabled ->
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回成交记录") }
                else Spacer(Modifier.width(16.dp))
                FolioHeading("成交详情", refresh, enabled)
            }
        }) { row, _ ->
            if (row.optLong("id", -1L) != tradeId) {
                Column(Modifier.padding(16.dp)) {
                    Text("成交编号与所选记录不同，请重新读取。")
                }
            } else Column(Modifier.fillMaxSize()) {
                val stamp = TradeTime.parse(row.folioText("trade_time"))
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { FolioBanner(row.folioText("name") ?: "成交记录", row.folioNumber("amount")?.let { it.moneyText() + " 元" },
                        listOf(listOfNotNull(row.folioText("code"), row.folioText("trade_type")).joinToString(" · ")), emptyLabel = "金额未提供") }
                item { InvestmentFact("成交时间（北京时间）", "${stamp.day}  ${stamp.time}") }
                item { FolioMetrics("成交价（元）" to row.folioNumber("price").investmentText(),
                    "成交数量" to row.folioNumber("quantity").investmentText()) }
                item { FolioMetrics("佣金（元）" to row.folioNumber("commission").investmentText(),
                    "税费（元）" to row.folioNumber("tax").investmentText()) }
                item { InvestmentFact("成交编号", tradeId.toString()) }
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
