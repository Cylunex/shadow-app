package com.shadow.app.life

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
    r.proposed.importText("amount")?.let { "${r.proposed.importText("currency") ?: ""} $it".trim() },r.proposed.importText("counterparty")).joinToString(" · ").ifBlank { "待补全账目" }
private fun rowLabel(r: ImportCandidate) = "第 ${r.position + 1} 行 · ${importStatuses[r.status]}"
private val ImportCandidate.duplicate get() = duplicateCandidate != null || duplicateRecord != null || warnings.any { it.contains("duplicate") || it.contains("changed_external") }
@Composable
internal fun ImportBatchPage(m: LifeImportModel,b: ImportBatch,open: (String)->Unit) {
    var status by rememberSaveable(b.id) { mutableStateOf("") }
    var page by rememberSaveable(b.id,status) { mutableIntStateOf(0) }
    var chosen by rememberSaveable(b.id) { mutableStateOf("{}") }
    var decision by rememberSaveable(b.id,chosen) { mutableStateOf("") }
    val selected = JSONObject(chosen)
    val rows = b.rows.filter { status.isEmpty() || it.status == status || status == "duplicate" && it.duplicate }
    val pages = ((rows.size + 19) / 20).coerceAtLeast(1)
    val index = page.coerceIn(0,pages-1)
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        ImportChoice("候选状态",status,importStatuses) { status=it }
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
        if(rows.isEmpty()) Text("此筛选下没有候选账目。")
        rows.drop(index*20).take(20).forEach { r -> key(r.id) {
            OutlinedCard(modifier=Modifier.fillMaxWidth(),onClick={ open(r.id) }) {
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
        listOf("occurred_on" to "交易日期","occurred_at" to "交易时刻","time_zone" to "交易时区","category" to "分类","note" to "备注").forEach { (k,label) ->
            r.proposed.importText(k)?.let { Text("$label  $it") }
        }
        r.proposed.importText("payment_method")?.let { Text("支付方式  ${importPayments[it] ?: it}") }
        (r.issues+r.warnings).distinct().forEach { Text(importIssue(it),color=MaterialTheme.colorScheme.tertiary) }
        r.original?.let { OutlinedButton(onClick={ ledger(it) }) { Text("查看已记账交易") } }
        r.duplicateRecord?.let { OutlinedButton(onClick={ ledger(it) }) { Text("查看重复交易原记录") } }
        r.duplicateCandidate?.let { TextButton(enabled=!m.busy,onClick={ prior(it) }) { Text("查看对应的重复候选") } }
        TextButton(onClick={ showRaw=!showRaw }) { Text(if(showRaw) "收起来源内容" else "查看平台原始行") }
        if(showRaw) {
            val raw = r.raw.getJSONObject("raw")
            raw.keys().forEach { k -> Text("$k  ${raw.opt(k)}",style=MaterialTheme.typography.bodySmall) }
        }
        if(!r.editable) return@Column
        TextButton(onClick={ editing=!editing }) { Text(if(editing) "收起更正" else "更正候选字段") }
        if(editing) {
            ImportChoice("收支类型",value("entry_type"),importKinds) { set("entry_type",it) }
            for ((k,label) in listOf("amount" to "人民币金额","occurred_on" to "交易日期（年-月-日）","time_zone" to "交易时区","occurred_at" to "交易时刻（可空）","category" to "分类","counterparty" to "交易对方","note" to "交易备注")) {
                OutlinedTextField(value(k),{ set(k,it) },Modifier.fillMaxWidth(),label={ Text(label) },singleLine=k!="note")
            }
            if(value("currency")!="CNY" || "unsupported_currency" in r.issues) {
                Row { Checkbox(checked=edits.importText("currency")=="CNY",onCheckedChange={ c -> if(c) set("currency","CNY") else changes=JSONObject(changes).also { it.remove("currency") }.toString() })
                    Text("我已核对人民币折算金额",Modifier.padding(top=12.dp)) }
            }
            ImportChoice("支付方式",value("payment_method"),importPayments) { set("payment_method",it) }
            if(value("entry_type") in setOf("expense","income")) Row {
                Checkbox(checked=rememberRule,onCheckedChange={ rememberRule=it })
                Text("记住适用于同一交易对方的更正规则",Modifier.padding(top=12.dp))
            }
        }
        if(value("entry_type")=="refund") {
            Text("退款对应的原支出",style=MaterialTheme.typography.titleMedium)
            if(original!=null) Text("已选  $originalLabel")
            OutlinedTextField(query,{ query=it },Modifier.fillMaxWidth(),label={ Text("按交易内容查找原支出") },singleLine=true)
            TextButton(enabled=!m.busy,onClick={ m.searchExpenses(query) }) { Text("查找原支出") }
            m.expenses.forEach { e -> OutlinedButton(onClick={ original=e.id; originalLabel=listOf(e.title,e.subtitle).filter(String::isNotBlank).joinToString(" · ") }) {
                Text(listOf(e.title,e.subtitle).filter(String::isNotBlank).joinToString(" · "))
            } }
            if(m.expenseCursor!=null) TextButton(enabled=!m.busy,onClick={ m.searchExpenses(query,true) }) { Text("更多支出") }
        }
        OutlinedTextField(reason,{ reason=it.take(500) },Modifier.fillMaxWidth(),label={ Text("处理说明（选填）") })
        Button(enabled=!m.busy && r.duplicateRecord==null,onClick={
            m.decide(mapOf(r.id to r.revision),"confirm",edits,original.takeIf { value("entry_type")=="refund" },rememberRule && value("entry_type")!="refund",reason.ifBlank { "在 Shadow 核对并确认入账" })
        }) { Text("确认这笔账目") }
        OutlinedButton(enabled=!m.busy,onClick={ m.decide(mapOf(r.id to r.revision),"ignore",JSONObject(),null,false,reason.ifBlank { "在 Shadow 核对后忽略此行" }) }) { Text("忽略这笔候选") }
    }
}
