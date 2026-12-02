package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.bot.ApiFailure
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val briefingStamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"))
private val briefingSections = listOf("指数", "板块", "候选股")

private fun JSONObject.quoteRows(key: String): List<JSONObject> {
    val rows = optJSONArray(key) ?: return emptyList()
    return (0 until rows.length()).mapNotNull(rows::optJSONObject)
}

private fun JSONObject.quoteLabel(key: String): String? = (opt(key) as? String)?.takeIf(String::isNotBlank)

private fun JSONObject.quotePercent(): String {
    val number = folioNumber("change_pct") ?: return "—"
    val value = number.investmentText()
    return when (number.signum()) {
        1 -> "+$value% 上涨"
        -1 -> "$value% 下跌"
        else -> "0% 持平"
    }
}

@Composable internal fun FoliantMarketBriefingView(
    read: suspend (String, String) -> JSONObject,
    onDenied: (ApiFailure) -> Unit,
) {
    var section by rememberSaveable { mutableStateOf("指数") }
    val holder = rememberSaveableStateHolder()
    FoliantReadPage("market-briefing", read, onDenied) { data, refresh ->
        val stamp = remember(data) {
            val seconds = data.optLong("saved_at", Long.MIN_VALUE)
            if (seconds == Long.MIN_VALUE) null else runCatching { briefingStamp.format(Instant.ofEpochSecond(seconds)) }.getOrNull()
        }
        holder.SaveableStateProvider(section) {
            LazyColumn(state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (stamp != null) {
                    item {
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("保存时间 · 北京时间", style = MaterialTheme.typography.labelLarge)
                                Text(stamp, style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            briefingSections.forEach { label ->
                                FilterChip(selected = section == label, onClick = { section = label }, label = { Text(label) })
                            }
                        }
                    }
                    when (section) {
                        "指数" -> {
                            val rows = data.quoteRows("indices")
                            val max = rows.mapNotNull { it.folioNumber("change_pct")?.abs() }.maxOrNull()
                            if (rows.isEmpty()) item { Text("这份晨报没有指数行情。") }
                            items(rows) { row ->
                                QuoteCard(row.quoteLabel("name").orEmpty()) {
                                    Text(row.folioNumber("value").investmentText(), style = MaterialTheme.typography.headlineSmall)
                                    Text("涨跌幅 ${row.quotePercent()}", color = investmentChangeColor(row.folioNumber("change_pct")), style = MaterialTheme.typography.labelLarge)
                                    PercentBar(row.folioNumber("change_pct"), max)
                                }
                            }
                        }
                        "板块" -> {
                            val up = data.quoteRows("sectors_up")
                            val down = data.quoteRows("sectors_down")
                            val max = (up + down).mapNotNull { it.folioNumber("change_pct")?.abs() }.maxOrNull()
                            sectorQuotes("涨幅居前", up, max)
                            sectorQuotes("涨幅靠后", down, max)
                        }
                        "候选股" -> {
                            val rows = data.quoteRows("candidates")
                            if (rows.isEmpty()) item { Text("这份晨报没有多因子候选股。") }
                            items(rows) { row ->
                                val code = row.quoteLabel("code").orEmpty()
                                val name = row.quoteLabel("name")
                                val rank = row.folioNumber("rank")?.investmentText()
                                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            rank?.let { FolioBadge("第${it}名", rank == "1") }
                                            Text(name ?: code, style = MaterialTheme.typography.titleMedium)
                                        }
                                        if (name != null) Text(code, style = MaterialTheme.typography.bodySmall)
                                        Text("综合分 ${row.folioNumber("score").investmentText()}", style = MaterialTheme.typography.titleLarge)
                                        Text("记录价格（元） ${row.folioNumber("price").investmentText()}", style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                } else item { Text("暂时没有已保存的晨报。", style = MaterialTheme.typography.bodyLarge) }
                item { TextButton(onClick = refresh) { Text("重新读取晨报") } }
            }
        }
    }
}

private fun LazyListScope.sectorQuotes(title: String, rows: List<JSONObject>, max: BigDecimal?) {
    item { Text(title, style = MaterialTheme.typography.titleMedium) }
    if (rows.isEmpty()) item { Text("未记录板块行情。") }
    items(rows) { row ->
        QuoteCard(row.quoteLabel("name").orEmpty()) {
            Text("涨跌幅 ${row.quotePercent()}", color = investmentChangeColor(row.folioNumber("change_pct")), style = MaterialTheme.typography.titleMedium)
            PercentBar(row.folioNumber("change_pct"), max)
            row.quoteLabel("leader")?.let { Text("领涨股 · $it") }
        }
    }
}

@Composable private fun QuoteCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
