package com.shadow.app

import com.shadow.app.life.DataCaption

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import org.json.JSONObject

internal const val COMBINED_ASSET_PATH = "portfolio/combined"
internal const val COMBINED_ASSET_VIEW = "combined-assets"

internal data class CombinedAssetSummary(val total: BigDecimal?, val known: BigDecimal?, val rows: Map<String, JSONObject>,
    val scope: String? = null) {
    val label get() = when {
        total == null -> "已知资产合计"
        scope == "securities_only" -> "股票与基金合计"
        else -> "合并总资产"
    }
    val value get() = total ?: known
    val note get() = when {
        total == null -> "部分资产待核对"
        scope == "securities_only" -> "现金余额尚未记录"
        else -> "按各项数据日期汇总"
    }
}

internal data class AssetChange(val date: String, val amount: BigDecimal, val coverage: String, val metric: String) {
    val label get() = "$date $metric ${amount.signedInvestmentAmount()} 元$coverage"
}

internal fun JSONObject?.assetChange(): AssetChange? {
    val row = this ?: return null
    if (row.optString("kind") == "stocks") row.tradingChange()?.let { return it }
    val day = shortDay(row.folioText("daily_pnl_on")) ?: return null
    val amount = row.folioNumber("daily_pnl") ?: return null
    val coverage = row.optInt("daily_pnl_count")
    val count = row.optInt("daily_pnl_position_count", row.optInt("position_count") - row.optInt("excluded_count"))
    return AssetChange(day, amount, if (coverage in 1 until count) " · $coverage/$count 只" else "",
        if (row.optString("kind") == "stocks") "现持仓较昨收变动" else "盈亏")
}

internal fun JSONObject.combinedAssetSummary(): CombinedAssetSummary? {
    if (folioText("currency") != "CNY") return null
    val rows = runCatching { folioRows("components").associateBy { it.getString("kind") } }.getOrNull() ?: return null
    return CombinedAssetSummary(folioNumber("total"), folioNumber("known_total"), rows, folioText("total_scope"))
}

internal class AssetAllocation(summary: CombinedAssetSummary) {
    val assets = listOf("stocks" to "股票", "funds" to "基金", "cash" to "现金")
    val tones = listOf(ShadowTone.Blue, ShadowTone.Purple, ShadowTone.Gold)
    val segments = assets.map { (kind, _) -> summary.rows[kind]?.folioNumber("amount")?.max(BigDecimal.ZERO) ?: BigDecimal.ZERO }
    val hasNegative = assets.any { (kind, _) -> summary.rows[kind]?.folioNumber("amount")?.signum() == -1 }
    val segmentTotal = segments.sumOf { it }
    val note = when {
        hasNegative -> "${summary.note}，占比按正值分项计算"
        summary.total == null && segmentTotal.signum() > 0 -> "${summary.note}，占比按已知资产计算"
        else -> summary.note
    }
}

// Preserve the distinction between a small holding and a missing or zero amount.
internal fun allocationShare(amount: BigDecimal, total: BigDecimal): String {
    val percent = amount.movePointRight(2).divide(total, 1, RoundingMode.HALF_UP)
    return when {
        amount.signum() > 0 && percent.signum() == 0 -> "<0.1%"
        amount < total && percent >= BigDecimal(100) -> ">99.9%"
        else -> "${percent.investmentText()}%"
    }
}

@Composable internal fun AssetBar(allocation: AssetAllocation) {
    val palette = allocation.tones.map { it.accent }
    with(allocation) {
        if (segmentTotal.signum() > 0) {
            Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
                val gap = 1.5.dp.toPx()
                val available = (size.width - gap * (segments.count { it.signum() > 0 } - 1)).coerceAtLeast(0f)
                var left = 0f
                segments.forEachIndexed { index, amount ->
                    if (amount.signum() > 0) {
                        val width = amount.divide(segmentTotal, MathContext.DECIMAL64).toFloat() * available
                        if (width > 0f) drawRect(palette[index], Offset(left, 0f), Size(width, size.height))
                        left += width + gap
                    }
                }
            }
        } else HorizontalDivider(thickness = .5.dp)
    }
}

@Composable internal fun CombinedAssetsCard(data: JSONObject?, error: String?, openStocks: () -> Unit,
    openFunds: (() -> Unit)?, openCash: (() -> Unit)? = null, refresh: () -> Unit) {
    val summary = remember(data) { data?.combinedAssetSummary() }
    if (summary == null) {
        ShadowCard(padding = 16.dp) {
            Text("合并资产总览", style = MaterialTheme.typography.titleMedium)
            if (data == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                Text(error ?: "暂时无法解析合并资产。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = refresh) { Text("重试合并总览") }
            }
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    val allocation = remember(summary) { AssetAllocation(summary) }
    val segmentTotal = allocation.segmentTotal
    val assets = allocation.assets
    val palette = allocation.tones.map { it.accent }
    val note = allocation.note
    FolioBanner(summary.label, summary.value?.let { "¥" + it.investmentAmount() },
        listOf(note), emptyLabel = "暂无可汇总金额", emphasizedAmount = true, highlight = summary.value != null) {
        AssetBar(allocation)
        for ((index, entry) in assets.withIndex()) {
            val (kind, label) = entry
            val row = summary.rows[kind]
            val amount = row?.folioNumber("amount")
            val weight = if (segmentTotal.signum() > 0 && amount != null && amount.signum() >= 0) allocationShare(amount, segmentTotal) else null
            val open = when (kind) { "stocks" -> openStocks; "funds" -> openFunds; else -> openCash }
            val action = if (open == null) Modifier else Modifier.clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClickLabel = if (kind == "cash") "查看现金余额" else "查看${label}持仓",
                    onClick = open).heightIn(min = 48.dp)
            Column(Modifier.fillMaxWidth().then(action).padding(vertical = 4.dp)) {
                ShadowSplitRow(leading = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(palette[index], CircleShape))
                        Text(label, style = MaterialTheme.typography.titleSmall)
                        if (open != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    }
                    val note = combinedComponentNote(kind, row)
                    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (kind == "stocks" && (row?.folioText("reason") == "fund_overlap_unverified" ||
                            summary.rows["funds"]?.folioText("status") == "unavailable" && (row?.optInt("position_count") ?: 0) > 0)) {
                        DataCaption("基金数据不完整，场内基金与股票的重复持仓待核对。")
                    }
                    row.assetChange()?.let { change ->
                        Text(change.label, style = MaterialTheme.typography.bodySmall, color = investmentChangeColor(change.amount))
                    }
                }, trailing = {
                    Text(amount?.let { "¥" + it.investmentAmount() } ?: "待核对",
                        style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
                    if (weight != null) Text(weight,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = colors.onSurfaceVariant)
                })
            }
        }
        if (error != null || summary.rows.values.any { it.folioText("reason") in setOf("timeout", "busy", "unavailable") })
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (error != null) Text("显示上次读取的数据 · $error", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = refresh) { Text("重试合并总览") }
        }
    }
}

@Composable internal fun CombinedCashDetail(data: JSONObject) {
    val row = data.combinedAssetSummary()?.rows?.get("cash")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
        FolioBanner("账本现金余额", row?.folioNumber("amount")?.let { "¥" + it.investmentAmount() },
            listOf(combinedComponentNote("cash", row)), emptyLabel = "暂无可汇总金额")
        if (row?.folioText("cash_events_basis") == "calendar_unavailable") {
            DataCaption("交易日历暂不可用，账户流水按核算日查询。")
        }
        row?.optJSONObject("cash_events")?.let { events ->
            ShadowCard(padding = 14.dp) {
                Text("${events.folioText("date")} · 账户已确认流水", style = MaterialTheme.typography.titleMedium)
                events.folioNumber("dividend")?.let { InvestmentFact("分红", "${it.investmentAmount()} 元") }
                events.folioNumber("fee")?.let { InvestmentFact("账户费用", "${it.investmentAmount()} 元") }
                DataCaption("按账本已记录的流水列示，未计入股票损益。")
            }
        }
    }
}

private fun combinedComponentNote(kind: String, row: JSONObject?): String {
    if (row == null) return "数据待提供"
    when (row.folioText("reason")) {
        "timeout" -> return "读取超时"
        "busy" -> return "数据源繁忙"
    }
    if (kind == "cash") return when (row.folioText("reason")) {
        "confirmed" -> shortDay(row.folioText("as_of_to"))?.let { "余额日期 $it" } ?: "现金余额待核验"
        "ambiguous" -> "同日有多笔余额待核对"
        "missing" -> "暂无已核验现金余额"
        else -> "现金余额暂不可读"
    }
    val count = row.optInt("position_count", -1)
    if (count == 0) return "暂无持仓"
    if (count < 0) return "持仓暂不可读"
    val known = row.optInt("valued_count")
    val excluded = row.optInt("excluded_count")
    val from = shortDay(row.folioText("as_of_from"))
    val to = shortDay(row.folioText("as_of_to"))
    return listOfNotNull(
        "有估值 $known / $count 只",
        if (excluded > 0) "$excluded 只跨账本待核对" else null,
        row.optInt("anomaly_count").takeIf { it > 0 }?.let { "已忽略 $it 只异常报价" },
        if (to != null) if (from != null && from != to) "$from 至 $to" else to else null,
        if (row.optInt("dated_count") < known) "部分估值日期未提供" else null,
    ).joinToString(" · ")
}
