package com.shadow.app

import androidx.compose.foundation.BorderStroke

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.shadow.app.life.DataCaption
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
    return number.signedInvestmentAmount() + "%"
}

@Composable internal fun FoliantMarketBriefingView(
    read: suspend (String, String) -> JSONObject,
    onDenied: (ApiFailure) -> Unit,
    revision: Int = 0,
    openStock: ((String) -> Unit)? = null,
) {
    var section by rememberSaveable { mutableStateOf("指数") }
    val holder = rememberSaveableStateHolder()
    FoliantReadPage("market-briefing", read, onDenied, pullRefreshLabel = "刷新市场晨报", revision = revision) { data, _, _ ->
        val hasSignals = data.has("holding_signals_status") || data.has("sell") || data.has("hold_buy")
        val sections = if (hasSignals) briefingSections + "持仓提醒" else briefingSections
        val savedSection = section.takeIf { it in sections } ?: sections.first()
        val hasQuotes = remember(data) {
            listOf("indices", "sectors_up", "sectors_down", "candidates", "sell", "hold_buy").any { data.quoteRows(it).isNotEmpty() }
        }
        val stamp = remember(data) {
            val seconds = data.optLong("saved_at")
            if (seconds <= 0) null else runCatching { briefingStamp.format(Instant.ofEpochSecond(seconds)) }.getOrNull()
        }
        holder.SaveableStateProvider(savedSection) {
            LazyColumn(state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (hasQuotes || hasSignals && stamp != null) {
                    if (stamp != null) item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val muted = MaterialTheme.colorScheme.onSurfaceVariant
                            Text("保存时间 · 北京时间", Modifier.alignByBaseline(), color = muted, style = MaterialTheme.typography.labelMedium)
                            Text(stamp, Modifier.alignByBaseline(), color = muted, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                        }
                    }
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            sections.forEach { label ->
                                ShadowFilterChip(selected = savedSection == label, onClick = { section = label }, label = { Text(label) })
                            }
                        }
                    }
                    when (savedSection) {
                        "指数" -> {
                            val rows = data.quoteRows("indices")
                            if (rows.size > 1) item { IndexBreadth(rows) }
                            if (rows.isEmpty()) item { ShadowEmptyState(Mark.Investment, "这份晨报没有指数行情。") }
                            if (rows.isNotEmpty()) item {
                                ShadowCard(padding = 14.dp) {
                                    rows.forEachIndexed { index, row ->
                                        if (index > 0) HorizontalDivider(thickness = .5.dp)
                                        IndexQuote(row)
                                    }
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
                            if (rows.isEmpty()) item { ShadowEmptyState(Mark.Investment, "这份晨报没有多因子候选股。") }
                            items(rows) { row ->
                                val code = row.quoteLabel("code").orEmpty()
                                val name = row.quoteLabel("name")
                                val rank = row.folioNumber("rank")?.investmentText()
                                val open = code.takeIf(String::isNotBlank)?.let { symbol -> openStock?.let { { it(symbol) } } }
                                ShadowCard(onClick = open, onClickLabel = "查看证券记录", padding = 16.dp) {
                                    ShadowSplitRow(leading = {
                                        rank?.let { FolioBadge("第${it}名", rank == "1") }
                                        Text(name ?: code, style = MaterialTheme.typography.titleMedium)
                                        if (name != null) Text(code, style = MaterialTheme.typography.bodySmall)
                                    }, trailing = {
                                        Text("综合分 ${row.folioNumber("score").investmentText()}", style = MaterialTheme.typography.titleLarge)
                                        Text("记录价格（元） ${row.folioNumber("price")?.investmentAmount() ?: "—"}",
                                            style = MaterialTheme.typography.bodyMedium)
                                    })
                                }
                            }
                        }
                        "持仓提醒" -> {
                            val sell = data.quoteRows("sell")
                            val add = data.quoteRows("hold_buy")
                            when (data.folioText("holding_signals_status")) {
                                "partial" -> item { DataCaption("部分持仓未完成扫描。") }
                                "unavailable" -> item { DataCaption("这份晨报未能核对全部持仓提醒。") }
                                "complete" -> if (sell.isEmpty() && add.isEmpty()) item {
                                    ShadowEmptyState(Mark.Investment, "这份晨报没有新增持仓提醒。")
                                }
                            }
                            holdingBriefingRows("持仓卖出预警", sell, openStock)
                            holdingBriefingRows("持仓买点与企稳", add, openStock)
                        }
                    }
                } else item { ShadowEmptyState(Mark.Investment, "暂时没有已保存的晨报。") }
            }
        }
    }
}

private fun LazyListScope.holdingBriefingRows(title: String, rows: List<JSONObject>, openStock: ((String) -> Unit)?) {
    if (rows.isEmpty()) return
    item { Text(title, style = MaterialTheme.typography.titleMedium) }
    items(rows) { row ->
        val code = row.quoteLabel("code").orEmpty()
        val details = row.optJSONArray("reasons")?.let { reasons ->
            (0 until reasons.length()).mapNotNull { reasons.opt(it) as? String }.joinToString(" · ").takeIf(String::isNotBlank)
        } ?: row.quoteLabel("reason")
        val score = row.folioNumber("score")?.investmentText()
        ShadowCard(padding = 14.dp, onClick = code.takeIf(String::isNotBlank)?.let { symbol ->
            openStock?.let { { it(symbol) } }
        }, onClickLabel = "查看证券记录") {
            Text(listOfNotNull(row.quoteLabel("name"), code.takeIf(String::isNotBlank)).joinToString(" · "),
                style = MaterialTheme.typography.titleSmall)
            score?.let { Text("风险分 $it", style = MaterialTheme.typography.bodyMedium) }
            details?.let { DataCaption(it) }
        }
    }
}

@Composable private fun IndexBreadth(rows: List<JSONObject>) {
    val counts = remember(rows) { rows.groupingBy { it.folioNumber("change_pct")?.roundedChange()?.signum() }.eachCount() }
    val categories = listOf(1 to "上涨", 0 to "持平", -1 to "下跌", null to "未提供")
    ShadowCard(padding = 14.dp) {
        Text("已收录指数 · ${rows.size}", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            for ((direction, _) in categories) {
                val count = counts[direction] ?: continue
                val color = investmentChangeColor(direction?.toBigDecimal())
                Spacer(Modifier.weight(count.toFloat()).fillMaxHeight().background(color))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((direction, label) in categories) {
                val count = counts[direction] ?: continue
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Spacer(Modifier.size(7.dp).background(investmentChangeColor(direction?.toBigDecimal()), CircleShape))
                    Text("$label $count", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private fun LazyListScope.sectorQuotes(title: String, rows: List<JSONObject>, max: BigDecimal?) {
    item {
        ShadowCard(padding = 16.dp) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (rows.isEmpty()) Text("未记录板块行情。", style = MaterialTheme.typography.bodyMedium)
            rows.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(thickness = .5.dp)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(row.quoteLabel("name").orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Text("涨跌幅 ${row.quotePercent()}", color = investmentChangeColor(row.folioNumber("change_pct")),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                    }
                    PercentBar(row.folioNumber("change_pct"), max)
                    row.quoteLabel("leader")?.let { Text("领涨股 · $it", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

@Composable private fun IndexQuote(row: JSONObject) {
    val change = row.folioNumber("change_pct")
    val ink = investmentChangeColor(change)
    val percent = row.quotePercent()
    ShadowSplitRow(leading = {
        Text(row.quoteLabel("name").orEmpty(), style = MaterialTheme.typography.titleMedium)
    }, trailing = {
        Text(row.folioNumber("value").investmentText(),
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
        Surface(shape = CircleShape, border = BorderStroke(1.dp, ink), contentColor = ink) {
            Text(percent, Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                .clearAndSetSemantics { contentDescription = "涨跌幅 $percent" },
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
        }
    })
}
