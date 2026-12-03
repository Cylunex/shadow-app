package com.shadow.app.life

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowFilterChip
import com.shadow.life.MoneyImportBatchSummary
import com.shadow.life.MoneyImportMonthSummary
import com.shadow.life.MoneyPendingPreview
import com.shadow.life.ProductSession
import java.time.YearMonth
import org.json.JSONObject

internal fun importMonthSummary(body: JSONObject, month: YearMonth): MoneyImportMonthSummary {
    check(body.getString("period") == month.toString()) { "服务返回了其他月份，请重新读取。" }
    val totals = body.getJSONObject("totals")
    val batches = body.getJSONArray("batches").mealRows().map { row ->
        MoneyImportBatchSummary(importId(row.getString("id")), row.getString("source_name"), row.getInt("total"),
            row.getInt("unconfirmed"), row.getInt("duplicates"), row.getInt("uncategorized"), row.getInt("refunds_unlinked"),
            row.optString("platform"), row.optString("source_account"))
    }
    val pending = body.optJSONArray("pending_preview")?.mealRows().orEmpty().map { row ->
        MoneyPendingPreview(importId(row.getString("id")), importId(row.getString("batch_id")), row.getString("source_name"),
            row.getString("platform"), row.getString("source_account"), row.getString("counterparty"),
            row.getString("occurred_on"), row.getString("amount"), row.getBoolean("is_duplicate"),
            row.getBoolean("category_missing"), row.getBoolean("refund_unlinked"), row.getBoolean("needs_data"))
    }
    return MoneyImportMonthSummary(month.toString(), totals.getInt("unconfirmed"), totals.getInt("duplicates"),
        totals.getInt("uncategorized"), totals.getInt("refunds_unlinked"), batches, pending, body.optBoolean("truncated"))
}

@Composable internal fun ImportMonthPage(
    modifier: Modifier, owner: ProductSession, initialMonth: String?,
    load: suspend (ProductSession, YearMonth) -> MoneyImportMonthSummary, open: (String, String?) -> Unit,
) {
    var period by rememberSaveable { mutableStateOf(initialMonth ?: YearMonth.now().toString()) }
    val month = YearMonth.parse(period)
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { period = month.minusMonths(1).toString() }) { Text("上月") }
            Text(period, style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { period = month.plusMonths(1).toString() }) { Text("下月") }
        }
        InsightRead(owner to month, { load(owner, month) }) { data ->
            var issue by rememberSaveable(month.toString()) { mutableStateOf("全部") }
            val visible = data.pending.filter { row -> when (issue) {
                "疑似重复" -> row.duplicate
                "未分类" -> row.categoryMissing
                "退款待关联" -> row.refund
                "需补全" -> row.needsData
                else -> true
            } }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                item {
                    ValuePanel("本月核账","待核对 ${data.unconfirmed} 笔") {
                        ValueFacts(listOf("疑似重复" to "${data.duplicates} 笔", "未分类" to "${data.uncategorized} 笔",
                            "退款待关联" to "${data.refundsUnlinked} 笔"))
                    }
                }
                if (data.truncated) item { Text("本月明细较多，仅显示部分批次和候选。可从导入历史查看全部批次。") }
                if (data.pending.isNotEmpty()) item {
                    Text("待处理候选", style = MaterialTheme.typography.titleMedium)
                    val types = listOfNotNull("全部", "疑似重复".takeIf { data.duplicates > 0 }, "未分类".takeIf { data.uncategorized > 0 },
                        "退款待关联".takeIf { data.refundsUnlinked > 0 }, "需补全".takeIf { data.pending.any { row -> row.needsData } })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (type in types) ShadowFilterChip(type == issue, { issue = type }, { Text(type) })
                    }
                    if (visible.isEmpty()) Text("当前候选预览中没有这类记录。", style = MaterialTheme.typography.bodySmall)
                }
                items(visible, key = { "candidate/" + it.id }) { row ->
                    val issues = listOfNotNull("疑似重复".takeIf { row.duplicate }, "未分类".takeIf { row.categoryMissing },
                        "退款待关联".takeIf { row.refund }, "需补全".takeIf { row.needsData })
                    ReviewRow(listOf(row.counterparty, row.amount).filter(String::isNotBlank).joinToString(" · ").ifBlank { row.source },
                        (listOf(row.on, row.source) + issues).filter(String::isNotBlank).joinToString(" · ")) { open(row.batchId, row.id) }
                }
                if (data.batches.isEmpty()) item { ShadowEmptyState(Mark.Money, "本月没有导入批次。") }
                else item { Text("本月批次", style = MaterialTheme.typography.titleMedium) }
                items(data.batches, key = { "batch/" + it.id }) { batch ->
                    ValueEntry(batch.name, "待核对 ${batch.unconfirmed} 笔", "共 ${batch.total} 笔",
                        valueFraction(batch.unconfirmed.toBigDecimal(),batch.total.toBigDecimal())) { open(batch.id, null) }
                }
            }
        }
    }
}
