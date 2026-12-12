package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowTone
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.YearMonth

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RecurringSuggestions(
    period: YearMonth, read: suspend () -> JSONObject, open: (DayRecordTarget) -> Unit, choose: (JSONObject) -> Unit
) {
    var expanded by rememberSaveable(period.toString()) { mutableStateOf(false) }
    ShadowCard(padding = 14.dp) {
        ShadowRow(Mark.Calendar, "从账单找周期费用", "近六个月 · 月付与变价", expanded = expanded, open = { expanded = !expanded })
    }
    if (!expanded) return
    var attempt by remember { mutableIntStateOf(0) }
    var body by remember(period, attempt) { mutableStateOf<JSONObject?>(null) }
    var error by remember(period, attempt) { mutableStateOf<String?>(null) }
    LaunchedEffect(period, attempt) {
        try { body = read() }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { error = "暂时无法分析本期账单。" }
    }
    DataCaption("同一商户、同一导入账号或付款方式，至少连续三个月各支出一笔人民币。已关联退款或已有计划的记录会排除。")
    error?.let { JournalError(it) { attempt++ } }
    val result = body
    if (result == null) {
        if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val rows = result.reviewRows("items")
    if (rows.isEmpty()) DataCaption("没有符合条件的月付记录。")
    for (row in rows) {
        val evidence = row.reviewRows("evidence")
        val amount = ledgerAmount(row.getString("amount"), "CNY")
        ShadowCard(padding = 16.dp) {
            Text(row.getString("title"), style = MaterialTheme.typography.titleLarge)
            Text("$amount / 月", color = ShadowTone.Gold.ink, style = MaterialTheme.typography.headlineSmall)
            row.reviewText("previous_amount")?.let { DataCaption("金额变化  ${ledgerAmount(it,"CNY")} → $amount") }
            Text("预计下次 ${row.getString("next_due_on")}", style = MaterialTheme.typography.titleSmall)
            var show by rememberSaveable(evidence.firstOrNull()?.reviewText("record_id")) { mutableStateOf(false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { choose(row) }) { Text("填入周期事项") }
                TextButton(onClick = { show = !show }) { Text(if (show) "收起原账" else "核对 ${evidence.size} 笔原账") }
            }
            if (show) for (entry in evidence) {
                ShadowRow(Mark.Money, entry.getString("occurred_on"), value = ledgerAmount(entry.getString("amount"), "CNY"),
                    open = { open(DayRecordTarget("money","money_entry",entry.getString("record_id"),null)) })
            }
        }
    }
    if (result.optBoolean("truncated")) DataCaption("仅展示前 50 项。")
}
