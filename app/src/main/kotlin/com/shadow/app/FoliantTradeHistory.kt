package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun BigDecimal?.investmentText(): String = this?.stripTrailingZeros()?.toPlainString() ?: "—"

private val tradingZone = ZoneId.of("Asia/Shanghai")
private val timeText = DateTimeFormatter.ofPattern("HH:mm:ss")

private data class TradeTime(val day: String, val time: String) {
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

private val tradeCursor = Regex("v1[.]-?[0-9]{1,18}[.][1-9][0-9]{0,18}")

@Composable internal fun FoliantTradesBrowser(
    initialQuery: String, read: suspend (String, String) -> JSONObject,
    onOpen: (Long) -> Unit, onDenied: (ApiFailure) -> Unit,
) {
    var input by rememberSaveable(initialQuery) { mutableStateOf(initialQuery.take(120)) }
    val query = input.trim()
    val focus = LocalFocusManager.current
    val readLatest by rememberUpdatedState(read)
    val deny by rememberUpdatedState(onDenied)
    val list = rememberLazyListState()
    var anchor by rememberSaveable(query) { mutableIntStateOf(-1) }
    var offset by rememberSaveable(query) { mutableIntStateOf(0) }
    var depth by rememberSaveable(query) { mutableIntStateOf(1) }
    var loaded by remember(query) { mutableIntStateOf(0) }
    var rows by remember(query) { mutableStateOf(emptyList<JSONObject>()) }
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
                val batch = List(records.length()) { records.getJSONObject(it).also { row -> require(row.getLong("id") > 0) } }
                val after = if (page.isNull("next_cursor")) null else page.getString("next_cursor")
                check(after == null || tradeCursor.matches(after) && after != cursor && after !in seen) { "成交分页已变化，请刷新。" }
                rows = (rows + batch).distinctBy { it.getLong("id") }
                cursor?.let(seen::add)
                next = after
                loaded++
            }
            if (anchor >= 0) {
                list.requestScrollToItem(anchor, offset)
                anchor = -1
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
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "search") {
            OutlinedTextField(input, { input = it.take(120) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("搜索成交") }, placeholder = { Text("代码、名称或买卖方向") },
                shape = MaterialTheme.shapes.large,
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = if (input.isEmpty()) null else ({
                    IconButton(onClick = { input = "" }) { Icon(Icons.Outlined.Close, "清除成交搜索") }
                }), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
        }
        var previousDay: String? = null
        for (row in rows) {
            val id = row.getLong("id")
            val stamp = TradeTime.parse(row.folioText("trade_time"))
            if (stamp.day != previousDay) {
                item(key = "day/$id") {
                    Text(stamp.day, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                previousDay = stamp.day
            }
            item(key = id) {
                Card(onClick = {
                    anchor = list.firstVisibleItemIndex
                    offset = list.firstVisibleItemScrollOffset
                    onOpen(id)
                }, modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(row.folioText("name") ?: row.folioText("code") ?: "成交记录", style = MaterialTheme.typography.titleMedium)
                        Text("${row.folioText("code") ?: "—"} · ${stamp.time}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${row.folioText("trade_type") ?: "成交"} ${row.folioNumber("quantity").investmentText()} 股 · ${row.folioNumber("amount").investmentText()} 元")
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
                for ((label, field) in listOf("成交价（元）" to "price", "成交数量（股）" to "quantity",
                    "佣金（元）" to "commission", "税费（元）" to "tax")) item {
                    InvestmentFact(label, row.folioNumber(field).investmentText())
                }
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
