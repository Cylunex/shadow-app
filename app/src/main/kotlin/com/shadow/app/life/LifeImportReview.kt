package com.shadow.app.life

import com.shadow.app.recordAmountText
import com.shadow.app.localTimestampLabel

import com.shadow.app.ShadowCard
import com.shadow.app.ShadowCheckRow
import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowLocalDateTimeField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import java.time.LocalDate
import java.time.ZoneId

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowSearchBar

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private val importStatuses = linkedMapOf("" to "全部","pending" to "待核对","invalid" to "需补全","confirmed" to "已记账","ignored" to "已忽略","duplicate" to "重复提示")
private val importIssues = mapOf(
    "invalid_amount" to "金额格式无效", "missing_amount" to "缺金额", "invalid_date" to "无效交易日期", "missing_date" to "缺交易日期",
    "invalid_entry_type" to "无法识别收支类型", "missing_entry_type" to "缺收支类型", "missing_stable_external_id" to "缺来源交易号",
    "unsupported_currency" to "来源币种需人工折算", "refund_unlinked" to "退款待关联原支出", "duplicate_external_id" to "来源交易已入账",
    "duplicate_pending_external_id" to "另有候选使用相同来源交易号", "changed_external_id" to "同一交易号的来源内容有变化",
    "non_completed_transaction" to "交易尚未完成", "unsettled_transaction" to "交易尚未结算", "missing_transaction_status" to "缺平台交易状态",
    "orphan_order_item" to "商品行缺主订单", "zero_amount" to "零金额", "unmapped_payment_method" to "支付方式未能识别",
    "import_rule_applied" to "使用了已有导入规则", "cross_platform_ambiguity" to "不同平台的账目需要核对", "source_or_accounting_conflict" to "来源或账务存在冲突",
    "needs_source_information" to "需要补充来源信息", "timestamp_date_in_requested_time_zone" to "已按交易时区确定日期",
    "type_inferred_from_negative_amount" to "根据负数金额推断收支类型", "platform_excluded_from_balance" to "平台标注不计收支",
    "source_amount_annotation" to "原金额含附注", "refund_status_is_not_refund_event" to "来源只有退款状态", "order_paid_total_used" to "采用了订单实付金额"
)
internal fun importIssue(s: String) = importIssues[s] ?: s
private fun rowTitle(r: ImportCandidate): String = listOfNotNull(importKinds[r.proposed.importText("entry_type")],
    r.proposed.importText("amount")?.let { recordAmountText(it, r.proposed.importText("currency")) },
    r.proposed.importText("counterparty")).joinToString(" · ").ifBlank { "待补全账目" }
private fun rowLabel(r: ImportCandidate) = "第 ${r.position + 1} 行 · ${importStatuses[r.status]}"
private val ImportCandidate.duplicate get() = duplicateCandidate != null || duplicateRecord != null || warnings.any { it.contains("duplicate") || it.contains("changed_external") }
@Composable
internal fun ImportBatchPage(m: LifeImportModel,b: ImportBatch,open: (String)->Unit) {
    var status by rememberSaveable(b.id) { mutableStateOf("") }
    var page by rememberSaveable(b.id,status) { mutableIntStateOf(0) }
    var chosen by rememberSaveable(b.id, status) { mutableStateOf("{}") }
    var decision by rememberSaveable(b.id,chosen) { mutableStateOf("") }
    val selected = JSONObject(chosen)
    val rows = b.rows.filter { status.isEmpty() || it.status == status || status == "duplicate" && it.duplicate }
    val pages = ((rows.size + 19) / 20).coerceAtLeast(1)
    val index = page.coerceIn(0,pages-1)
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        com.shadow.app.ShadowChipRow {
            importStatuses.forEach { (key, label) ->
                com.shadow.app.ShadowFilterChip(status == key, { status = key }, { Text(label) })
            }
        }
        if (selected.length()>0) {
            Text("选中 ${selected.length()} 笔",style=MaterialTheme.typography.titleMedium)
            val allow = selected.keys().asSequence().all { id -> b.rows.singleOrNull { it.id==id && it.revision==selected.getInt(id) }?.bulkConfirmable==true }
            Row { TextButton(enabled=allow && !m.busy,onClick={ decision="confirm" }) { Text("选中项记账") }
                TextButton(enabled=!m.busy,onClick={ decision="ignore" }) { Text("忽略选中项") }
                TextButton(onClick={ chosen="{}" }) { Text("清空选择") } }
            if (!allow) Text("有疑问、退款或已变化的行请点进详情逐笔核对。")
            if (decision.isNotEmpty()) Button(enabled=!m.busy,onClick={
                m.decide(selected.keys().asSequence().associateWith(selected::getInt),decision,JSONObject(),null,false,
                    if(decision=="confirm") "在 Shadow 核对选中账目并确认入账" else "在 Shadow 核对后忽略选中账目")
            }) { Text(if(decision=="confirm") "确认将选中 ${selected.length()} 笔记入账本" else "确认忽略选中 ${selected.length()} 笔") }
        }
        if(rows.isEmpty()) ShadowEmptyState(Mark.Money, "此筛选下没有候选账目。")
        rows.drop(index*20).take(20).forEach { r -> key(r.id) {
            ShadowCard(onClick = { open(r.id) }, padding = 0.dp) {
                Row(Modifier.padding(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(rowTitle(r),style=MaterialTheme.typography.titleMedium)
                        Text(listOfNotNull(rowLabel(r),r.proposed.importText("occurred_on")).joinToString(" · "))
                        (r.issues+r.warnings).distinct().forEach { Text(importIssue(it),style=MaterialTheme.typography.bodySmall) }
                    }
                    if(r.editable) Checkbox(checked=selected.has(r.id),onCheckedChange={ value ->
                        chosen = JSONObject(chosen).apply { if(value) put(r.id,r.revision) else remove(r.id) }.toString()
                    },modifier=Modifier.widthIn(min=48.dp))
                }
            }
        } }
        if(pages>1) {
            Text("第 ${index+1} / $pages 页，当前筛选 ${rows.size} 笔")
            Row { TextButton(enabled=index>0,onClick={ page=index-1 }) { Text("上一页") }
                TextButton(enabled=index<pages-1,onClick={ page=index+1 }) { Text("下一页") } }
        }
    }
}
@Composable
internal fun ImportCandidatePage(m: LifeImportModel,b: ImportBatch,r: ImportCandidate,ledger: (String)->Unit,prior: (String)->Unit) {
    var showRaw by rememberSaveable(r.id) { mutableStateOf(false) }
    var editing by rememberSaveable(r.id,r.revision) { mutableStateOf(false) }
    var changes by rememberSaveable(r.id,r.revision) { mutableStateOf("{}") }
    var original by rememberSaveable(r.id,r.revision) { mutableStateOf<String?>(null) }
    var originalLabel by rememberSaveable(r.id,r.revision) { mutableStateOf("") }
    var query by rememberSaveable(r.id) { mutableStateOf("") }
    var rememberRule by rememberSaveable(r.id,r.revision) { mutableStateOf(false) }
    var reason by rememberSaveable(r.id,r.revision) { mutableStateOf("") }
    val edits = JSONObject(changes)
    fun value(k: String) = (if(edits.has(k)) edits.importText(k) else r.proposed.importText(k)).orEmpty()
    fun set(k: String,v: String) { changes=JSONObject(changes).put(k,v).toString() }
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(rowTitle(r),style=MaterialTheme.typography.headlineSmall)
        Text("${b.header.getString("source_name")} · ${rowLabel(r)}")
        r.raw.importText("external_id")?.let { Text("来源交易号  $it") }
        val proposedZone = recordZone(r.proposed.importText("time_zone"))
        listOf("occurred_on" to "交易日期","occurred_at" to "交易时刻","time_zone" to "交易时区","category" to "分类","note" to "备注").forEach { (k,label) ->
            val raw = r.proposed.importText(k)
            val display = if (k == "occurred_at") localTimestampLabel(raw, proposedZone) else raw
            display?.let { Text("$label  $it") }
        }
        r.proposed.importText("payment_method")?.let { Text("支付方式  ${importPayments[it] ?: it}") }
        (r.issues+r.warnings).distinct().forEach { Text(importIssue(it),color=MaterialTheme.colorScheme.tertiary) }
        r.original?.let { OutlinedButton(onClick={ ledger(it) }) { Text("查看已记账交易") } }
        r.duplicateRecord?.let { id ->
            var comparing by rememberSaveable(r.id, r.revision) { mutableStateOf(false) }
            TextButton(onClick = { comparing = !comparing }) { Text(if (comparing) "收起差异" else "对照已有流水") }
            val owner = m.owner
            if (comparing && owner != null) InsightRead(Triple(owner, id, r.revision), { m.matchedEntry(owner, id) }) { entry ->
                ImportDifferenceView(r.proposed, entry)
            }
            OutlinedButton(onClick={ ledger(id) }) { Text("查看重复交易原记录") }
        }
        b.rows.firstOrNull { it.id == r.duplicateCandidate }?.let { priorRow ->
            var comparing by rememberSaveable(r.id, r.revision) { mutableStateOf(false) }
            TextButton(onClick = { comparing = !comparing }) { Text(if (comparing) "收起差异" else "对照批次内候选") }
            if (comparing) ImportDifferenceView(r.proposed, priorRow.proposed, "第 ${priorRow.position + 1} 行")
        }
        r.duplicateCandidate?.let { TextButton(enabled=!m.busy,onClick={ prior(it) }) { Text("查看对应的重复候选") } }
        TextButton(onClick={ showRaw=!showRaw }) { Text(if(showRaw) "收起来源内容" else "查看平台原始行") }
        if(showRaw) {
            val raw = r.raw.getJSONObject("raw")
            raw.keys().forEach { key ->
                val label = comparisonFields[key] ?: rawImportLabels[key] ?: key
                if (!raw.isNull(key)) LabelValue(label, raw.get(key).toString())
            }
        }
        if(!r.editable) return@Column
        TextButton(onClick={ editing=!editing }) { Text(if(editing) "收起更正" else "更正候选字段") }
        if(editing) {
            ImportChoice("收支类型",value("entry_type"),importKinds) { set("entry_type",it) }
            ShadowTextField(value("amount"), { set("amount", it) }, Modifier.fillMaxWidth(), label = { Text("人民币金额") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), enabled = !m.busy)
            ShadowDateField(value("occurred_on"), "交易日期", !m.busy, clearable = false) { set("occurred_on", it) }
            ShadowTextField(value("time_zone"), { set("time_zone", it) }, Modifier.fillMaxWidth(), label = { Text("交易时区") },
                singleLine = true, enabled = !m.busy)
            val zone = runCatching { ZoneId.of(value("time_zone")) }.getOrNull()
            if (zone != null) {
                ShadowLocalDateTimeField(value("occurred_at"), "交易", !m.busy, zone,
                    fallbackDate = runCatching { LocalDate.parse(value("occurred_on")) }.getOrDefault(LocalDate.now(zone)),
                    chooseOffset = true, dateFieldLabel = "交易时刻所属日期") { stamp ->
                    if (stamp.isEmpty()) set("occurred_at", "")
                    else {
                        val time = runCatching { personalTime(stamp, zone) }.getOrNull()
                        set("occurred_at", time ?: stamp)
                    }
                }
            }
            for ((key, label) in listOf("category" to "分类", "counterparty" to "交易对方", "note" to "交易备注")) {
                ShadowTextField(value(key), { set(key, it) }, Modifier.fillMaxWidth(), label = { Text(label) },
                    singleLine = key != "note", enabled = !m.busy)
            }
            if(value("currency")!="CNY" || "unsupported_currency" in r.issues) {
                ShadowCheckRow("我已核对人民币折算金额", edits.importText("currency") == "CNY", { checked ->
                    if (checked) set("currency", "CNY")
                    else changes = JSONObject(changes).also { it.remove("currency") }.toString()
                }, enabled = !m.busy)
            }
            ImportChoice("支付方式",value("payment_method"),importPayments) { set("payment_method",it) }
            if (value("entry_type") in setOf("expense", "income")) {
                ShadowCheckRow("记住适用于同一交易对方的更正规则", rememberRule, { rememberRule = it }, enabled = !m.busy)
            }
        }
        if(value("entry_type")=="refund") {
            Text("退款对应的原支出",style=MaterialTheme.typography.titleMedium)
            if(original!=null) Text("已选  $originalLabel")
            ShadowSearchBar(query, { query = it }, "按交易内容查找原支出", submitEnabled = !m.busy, onSubmit = { m.searchExpenses(query) })
            m.expenses.forEach { e -> OutlinedButton(onClick={ original=e.id; originalLabel=listOf(e.title,e.subtitle).filter(String::isNotBlank).joinToString(" · ") }) {
                Text(listOf(e.title,e.subtitle).filter(String::isNotBlank).joinToString(" · "))
            } }
            if(m.expenseCursor!=null) TextButton(enabled=!m.busy,onClick={ m.searchExpenses(query,true) }) { Text("更多支出") }
        }
        ShadowTextField(reason,{ reason=it.take(500) },Modifier.fillMaxWidth(),label={ Text("处理说明（选填）") })
        Button(enabled=!m.busy && r.duplicateRecord==null,onClick={
            m.decide(mapOf(r.id to r.revision),"confirm",edits,original.takeIf { value("entry_type")=="refund" },rememberRule && value("entry_type")!="refund",reason.ifBlank { "在 Shadow 核对并确认入账" })
        }) { Text("确认这笔账目") }
        OutlinedButton(enabled=!m.busy,onClick={ m.decide(mapOf(r.id to r.revision),"ignore",JSONObject(),null,false,reason.ifBlank { "在 Shadow 核对后忽略此行" }) }) { Text("忽略这笔候选") }
    }
}

private val comparisonFields = linkedMapOf("amount" to "金额", "currency" to "币种", "entry_type" to "收支类型",
    "occurred_on" to "交易日期", "occurred_at" to "交易时刻", "time_zone" to "交易时区", "counterparty" to "交易对方",
    "category" to "分类", "payment_method" to "支付方式", "note" to "备注")
private val rawImportLabels = mapOf("external_id" to "平台交易号", "order_id" to "平台订单号", "merchant" to "商户",
    "status" to "交易状态", "product" to "商品", "description" to "描述", "direction" to "收支方向",
    "paid_amount" to "实付金额", "refund_amount" to "退款金额")

@Composable internal fun ImportDifferenceView(candidate: JSONObject, matched: JSONObject, source: String = "已有流水") {
    val fields = comparisonFields.keys.filter { candidate.importText(it) != null || matched.importText(it) != null }
    val (same, changed) = fields.partition { key ->
        val left = candidate.importText(key)
        val right = matched.importText(key)
        left == right || when {
            left == null || right == null -> false
            key == "amount" -> left.toBigDecimalOrNull()?.let { right.toBigDecimalOrNull()?.compareTo(it) == 0 } == true
            key == "occurred_at" -> runCatching { java.time.Instant.parse(left) == java.time.Instant.parse(right) }.getOrDefault(false)
            else -> false
        }
    }
    var all by rememberSaveable { mutableStateOf(false) }
    fun field(row: JSONObject, key: String): String {
        val raw = row.importText(key) ?: return "未提供"
        return when (key) { "entry_type" -> importKinds[raw]; "payment_method" -> importPayments[raw]; else -> raw } ?: raw
    }
    com.shadow.app.ShadowCard(padding = 14.dp) {
        Text("字段差异 · ${changed.size} 项", style = MaterialTheme.typography.titleMedium)
        for (key in changed) {
            Text(comparisonFields.getValue(key), style = MaterialTheme.typography.labelLarge)
            LifeMetricGrid(listOf("本条候选" to field(candidate, key), source to field(matched, key)))
        }
        if (fields.isEmpty()) Text("没有可对照的账目字段。")
        if (same.isNotEmpty()) {
            TextButton(onClick = { all = !all }) { Text(if (all) "收起相同字段" else "相同字段 · ${same.size} 项") }
            if (all) for (key in same) LabelValue(comparisonFields.getValue(key), field(candidate, key))
        }
    }
}
