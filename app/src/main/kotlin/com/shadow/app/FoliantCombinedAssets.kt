package com.shadow.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.math.RoundingMode
import org.json.JSONObject

internal const val COMBINED_ASSET_PATH = "portfolio/combined"
internal const val COMBINED_ASSET_VIEW = "combined-assets"

@Composable internal fun CombinedAssetsCard(data: JSONObject?, error: String?, refresh: () -> Unit) {
    val rows = remember(data) {
        if (data?.folioText("currency") == "CNY") runCatching { data.folioRows("components").associateBy { it.getString("kind") } }.getOrNull()
        else null
    }
    if (rows == null) {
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
    val total = data?.folioNumber("total")
    val known = data?.folioNumber("known_total")
    val visibleTotal = total ?: known
    val details = if (total == null) listOf("部分资产待核对，以下为已有金额及其估值日期。")
        else listOf("股票、基金和已核验现金按各自数据日期汇总。")
    FolioBanner(if (total == null) "已知资产合计" else "合并总资产", visibleTotal?.let { "¥" + it.investmentAmount() },
        details, emptyLabel = "暂无可汇总金额", emphasizedAmount = true, highlight = visibleTotal != null) {
        HorizontalDivider(thickness = .5.dp)
        for ((kind, label) in listOf("stocks" to "股票", "funds" to "基金", "cash" to "现金")) {
            val row = rows[kind]
            val amount = row?.folioNumber("amount")
            val weight = if (known != null && known.signum() > 0 && amount != null) amount.movePointRight(2).divide(known, 1, RoundingMode.HALF_UP) else null
            ShadowSplitRow(leading = {
                Text(label, style = MaterialTheme.typography.titleSmall)
                val note = combinedComponentNote(kind, row)
                if (note.isNotEmpty()) {
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }, trailing = {
                Text(amount?.let { "¥" + it.investmentAmount() } ?: "待核对",
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
                if (weight != null) Text("${weight.investmentText()}%${if (total == null) " 已知占比" else ""}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            })
        }
        if (error != null) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("显示上次读取的数据 · $error", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = refresh) { Text("重试合并总览") }
        }
    }
}

private fun combinedComponentNote(kind: String, row: JSONObject?): String {
    if (row == null) return "数据待提供"
    if (kind == "cash") return when (row.folioText("reason")) {
        "confirmed" -> row.folioText("as_of_to")?.let { "余额日期 $it" } ?: "现金余额待核验"
        "ambiguous" -> "同日有多笔余额待核对"
        "missing" -> "暂无已核验现金余额"
        else -> "现金余额暂不可读"
    }
    val count = row.optInt("position_count", -1)
    if (count == 0) return "暂无持仓"
    if (count < 0) return "持仓暂不可读"
    val known = row.optInt("valued_count")
    val excluded = row.optInt("excluded_count")
    val from = row.folioText("as_of_from")
    val to = row.folioText("as_of_to")
    return listOfNotNull(
        "有估值 $known / $count 只",
        if (excluded > 0) "$excluded 只跨账本待核对" else null,
        if (to != null) if (from != null && from != to) "$from 至 $to" else to else null,
        if (row.optInt("dated_count") < known) "部分估值日期未提供" else null,
    ).joinToString(" · ")
}
