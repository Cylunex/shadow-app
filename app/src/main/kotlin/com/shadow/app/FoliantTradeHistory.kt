package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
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
) {
    var input by rememberSaveable(initialQuery) { mutableStateOf(initialQuery.take(120)) }
    val query = input.trim()
    var daily by rememberSaveable { mutableStateOf(initialQuery.isBlank()) }
    var expanded by rememberSaveable(query) { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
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
                val page = readLatest(cursor?.let { "trades?cursor=$it" } ?: "trades", query)
                val records = page.getJSONArray("records")
                val batch = List(records.length()) { index ->
                    val row = records.getJSONObject(index)
                    val id = row.getLong("id")
                    require(id > 0)
                    DatedTrade(id, TradeTime.parse(row.folioText("trade_time")), row)
                }
                val after = if (page.isNull("next_cursor")) null else page.getString("next_cursor")
                check(after == null || tradeCursor.matches(after) && after != cursor && after !in seen) { "成交分页已变化，请刷新。" }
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
                deny(failure)
            }
            error = (failure as? ApiFailure)?.message ?: "未能读取成交记录。"
        } finally {
            busy = false
        }
    }
    val byDay = remember(rows) { rows.groupBy { it.stamp.day } }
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
                OutlinedTextField(input, { input = it.take(120) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("搜索成交") }, placeholder = { Text("代码、名称或买卖方向") },
                    shape = MaterialTheme.shapes.large,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = if (input.isEmpty()) null else ({
                        IconButton(onClick = { input = "" }) { Icon(Icons.Outlined.Close, "清除成交搜索") }
                    }), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(daily, { daily = true }, label = { Text("按日汇总") })
                    FilterChip(!daily, { daily = false }, label = { Text("逐笔明细") })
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
            items(batch, key = DatedTrade::id) { trade ->
                val row = trade.row
                Card(onClick = {
                    anchor = list.firstVisibleItemIndex
                    offset = list.firstVisibleItemScrollOffset
                    onOpen(trade.id)
                }, modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            FolioBadge(row.folioText("trade_type") ?: "成交", row.folioText("trade_type") == "买入")
                            Text(row.folioText("name") ?: row.folioText("code") ?: "成交记录", style = MaterialTheme.typography.titleMedium)
                        }
                        Text("${row.folioText("code") ?: "—"} · ${trade.stamp.time}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FolioMetrics("成交金额（元）" to row.folioNumber("amount").investmentText(),
                            "成交数量" to row.folioNumber("quantity").investmentText(),
                            "成交单价（元）" to row.folioNumber("price").investmentText())
                    }
                }
            }
        }
        item {
            when {
                busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> Column { Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { retry++ }) { Text("重试") } }
                next != null -> OutlinedButton(onClick = { depth = loaded + 1 }) { Text("更多成交") }
                rows.isEmpty() -> Text(if (query.isBlank()) "暂无成交记录" else "没有匹配的成交记录")
            }
        }
        if (!busy) item {
            TextButton(onClick = {
                seen.clear(); loaded = 0; next = null; rows = emptyList()
                depth = 1; retry++; anchor = 0; offset = 0
            }) { Text("刷新成交") }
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
    Card(onClick = toggle, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(day, style = MaterialTheme.typography.titleLarge)
            Text("已载入 ${rows.size} 笔", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            for ((side, trades) in sides) {
                val amount = amounts[side]
                val label = amount?.let { "${it.investmentText()} 元" } ?: "金额未完整"
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("$side ${trades.size} 笔 · $label", style = MaterialTheme.typography.titleMedium)
                        if (comparable && amount != null) {
                            LinearProgressIndicator(progress = { amount.divide(denominator, MathContext.DECIMAL64).toFloat() },
                                modifier = Modifier.fillMaxWidth(), color = if (side == "买入") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }
            Text(if (expanded) "收起明细" else "查看逐笔明细", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable internal fun FoliantReadPage(
    path: String, read: suspend (String, String) -> JSONObject, onDenied: (ApiFailure) -> Unit,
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
    onDenied: (ApiFailure) -> Unit, onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var asking by remember(tradeId) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回成交记录") }
            Text("成交详情", style = MaterialTheme.typography.titleLarge)
        }
        FoliantReadPage("trades/$tradeId", read, onDenied) { row, refresh ->
            if (row.optLong("id", -1L) != tradeId) {
                Column(Modifier.padding(16.dp)) {
                    Text("成交编号与所选记录不同，请重新读取。")
                    TextButton(onClick = refresh) { Text("重新读取") }
                }
            } else LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val stamp = TradeTime.parse(row.folioText("trade_time"))
                item { Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(row.folioText("name") ?: "成交记录", style = MaterialTheme.typography.headlineSmall)
                        Text("${row.folioText("code") ?: "—"} · ${row.folioText("trade_type") ?: "成交"}")
                        Text("成交金额（元）", style = MaterialTheme.typography.labelMedium)
                        Text(row.folioNumber("amount").investmentText(), style = MaterialTheme.typography.headlineMedium)
                    }
                } }
                item { InvestmentFact("成交时间（北京时间）", "${stamp.day}  ${stamp.time}") }
                item { FolioMetrics("成交价（元）" to row.folioNumber("price").investmentText(),
                    "成交数量" to row.folioNumber("quantity").investmentText()) }
                item { FolioMetrics("佣金（元）" to row.folioNumber("commission").investmentText(),
                    "税费（元）" to row.folioNumber("tax").investmentText()) }
                item { InvestmentFact("成交编号", tradeId.toString()) }
                item {
                    FilledTonalButton(enabled = !asking, onClick = {
                        if (!asking) {
                            asking = true
                            scope.launch { try { onAsk(row) } finally { asking = false } }
                        }
                    }) { Text(if (asking) "正在核对账本…" else "问助手") }
                }
                item { TextButton(onClick = refresh) { Text("刷新成交详情") } }
            }
        }
    }
}

@Composable internal fun InvestmentFact(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
