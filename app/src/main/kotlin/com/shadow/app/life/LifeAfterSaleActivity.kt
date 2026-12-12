package com.shadow.app.life

import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowFilterChip
import androidx.compose.runtime.saveable.rememberSaveable
import com.shadow.app.Mark
import com.shadow.app.ShadowTone
import com.shadow.app.ShadowDateField
import com.shadow.app.shortDay

import com.shadow.app.ShadowTextField

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class LifeAfterSaleActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, recordId: String? = null, itemId: String? = null, caseId: String? = null): Intent {
            listOfNotNull(recordId,itemId,caseId).forEach(::afterSaleId)
            return Intent(context,LifeAfterSaleActivity::class.java).putExtra("owner",owner.accountId)
                .putExtra("subject",owner.subjectId).putExtra("generation",owner.generation)
                .putExtra("record",recordId).putExtra("item",itemId).putExtra("case",caseId)
        }
    }
    private val model by viewModels<LifeAfterSaleModel>()
    override fun onResume() { super.onResume(); model.resume() }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            val launch = rememberLifeChildLauncher(this@LifeAfterSaleActivity)
            val owner = model.owner
            var pendingOnly by rememberSaveable { mutableStateOf(false) }
            val back = com.shadow.app.rememberDraftBack(
                owner != null && model.draftChanged && model.receipt == null, model.draft != null && model.busy,
            ) {
                if (model.draft != null && model.receipt == null && owner != null) model.cancelDraft() else finish()
            }
            BackHandler(onBack = back)
            val title = when {
                owner == null -> "购买售后"
                model.draft != null -> if (model.draft?.has("case") == true) "编辑售后" else "新建售后"
                model.detail != null -> "售后详情"
                model.picker || model.recordId != null && model.itemId == null -> "选择购买商品"
                model.itemId != null -> "商品售后"
                else -> "购买售后"
            }
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = { ShadowTopAppBar(title = { Text(title) }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }, scrollBehavior = scroll) }) { padding ->
                val canRefresh = owner != null && model.draft == null && model.receipt == null
                ShadowRefresh(canRefresh && !model.ready && model.error == null, model::resume, "刷新售后", Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                    enabled = canRefresh && !model.busy) {
                    key(model.draft != null, model.detail?.case?.id) {
                        LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            if (owner == null || !model.ready) {
                                item { model.error?.let { JournalError(it, model::resume) } ?: LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                return@LazyColumn
                            }
                            val status = model.receipt
                            val detail = model.detail
                            val form = model.draft
                            if (status != null && form != null) {
                                item { Text(if (status.status == JournalStatus.COMMITTED) "服务端已确认，正在核对售后原单" else status.message,style = MaterialTheme.typography.titleMedium) }
                                if (status.conflict) item { Text("其他更改或最新到账金额影响了这次保存，请从当前商品和退款金额重新填写。") }
                                if (status.conflict || status.canCorrect) item { OutlinedButton(onClick = model::reloadDraft, enabled = !model.busy) { Text("从最新资料重新填写") } }
                                if (status.status != JournalStatus.COMMITTED || model.error != null) item {
                                    OutlinedButton(onClick = model::retry, enabled = !model.busy) {
                                        Text(if (status.status == JournalStatus.COMMITTED) "重新读取售后" else "重新同步")
                                    }
                                }
                            } else if (form != null) {
                                afterSaleForm(model,form)
                            } else if (detail != null) {
                                val c = detail.case
                                if (model.verified) item { Text("已保存到 Life",color = MaterialTheme.colorScheme.primary) }
                                item { Text(c.product.name,style = MaterialTheme.typography.headlineSmall); Text(c.progress,style = MaterialTheme.typography.titleMedium) }
                                item { MoneySummary(c) }
                                if (c.returned.isNotEmpty()) item { Text("寄回日期 · ${shortDay(c.returned) ?: c.returned}") }
                                if (c.note.isNotEmpty()) item { Text(c.note) }
                                item { Button(onClick = model::edit, enabled = !model.busy) { Text("编辑售后与到账分摊") } }
                                item { OutlinedButton(onClick = { launch(LifeDayDetailActivity.intent(this@LifeAfterSaleActivity,owner,
                                    DayRecordTarget("money","purchase",c.product.record,null))) }) { Text("查看原购买") } }
                                DayRecordTarget("money","return_case",c.id,null).cardRef()?.let { ref ->
                                    item { LifeRecordDiscussion(this@LifeAfterSaleActivity,owner,ref) }
                                }
                                if (c.refunds.isNotEmpty()) item { Text("本单已到账退款",style = MaterialTheme.typography.titleMedium) }
                                items(c.refunds,key = { it.id }) { refund ->
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        val currency = c.product.currency
                                        ShadowCard(padding = 12.dp) {
                                            Text("到账 ${lifeMoneyText(refund.total,currency)}", style = MaterialTheme.typography.titleMedium)
                                            DataCaption("本案分摊 ${lifeMoneyText(refund.allocated,currency)}")
                                        }
                                        if (refund.needsReview) Text("当前分摊超过这笔退款的可用金额。",color = MaterialTheme.colorScheme.error)
                                        TextButton(onClick = { launch(LifeDayDetailActivity.intent(this@LifeAfterSaleActivity,owner,
                                            DayRecordTarget("money","money_entry",refund.id,null))) }) { Text("查看这笔退款") }
                                    }
                                }
                                if (c.inactive.isNotEmpty()) item { Text("已失效退款的历史分摊",style = MaterialTheme.typography.titleMedium) }
                                items(c.inactive,key = { "inactive_${it.first}" }) { (_, amount) ->
                                    Text("历史分摊 ${lifeMoneyText(amount, c.product.currency)}")
                                }
                                item { Text("修订记录",style = MaterialTheme.typography.titleMedium) }
                                if (detail.history.isEmpty()) item { Text("服务端暂无修订回执。") }
                                items(detail.history,key = { "revision_${it.revision}" }) { event ->
                                    val time = event.recordedAt.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                                    Text("第 ${event.revision} 版 · $time")
                                }
                                if (detail.before != null) item { OutlinedButton(onClick = model::more, enabled = !model.busy) { Text("更早的修订") } }
                            } else if (model.picker || model.recordId != null && model.itemId == null) {
                                if (model.products.isEmpty()) item { ShadowEmptyState(Mark.Money, "暂无可选择的购买商品。") }
                                items(model.products,key = { it.id }) { product ->
                                    ShadowCard(onClick = { launch(intent(this@LifeAfterSaleActivity,owner,product.record,product.id)) }, padding = 0.dp) {
                                        Column(Modifier.padding(16.dp)) { Text(product.name,style = MaterialTheme.typography.titleMedium)
                                            product.lineAmount?.let { Text(lifeMoneyText(it,product.currency)) } }
                                    }
                                }
                                if (model.nextProducts != null) item { OutlinedButton(onClick = model::more, enabled = !model.busy) { Text("更多商品") } }
                            } else {
                                val product = model.product
                                if (product != null) item {
                                    Text(product.name,style = MaterialTheme.typography.headlineSmall)
                                    product.lineAmount?.let { Text("商品金额  ${lifeMoneyText(it,product.currency)}") }
                                }
                                val startCase: @Composable () -> Unit = {
                                    if (product == null) Button(onClick = { launch(intent(this@LifeAfterSaleActivity,owner).putExtra("picker",true)) }) {
                                        Text("选择商品办理售后")
                                    } else Button(onClick = model::edit,enabled = !model.busy) { Text("新建售后") }
                                }
                                item {
                                    if (model.cases.isEmpty()) ShadowEmptyState(Mark.Money, "暂无售后单。", startCase)
                                    else startCase()
                                }
                                val pending = model.cases.filter { it.progress != "已足额到账" }
                                if (model.cases.isNotEmpty()) item {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ShadowFilterChip(!pendingOnly, { pendingOnly = false }, { Text("全部售后") })
                                        ShadowFilterChip(pendingOnly, { pendingOnly = true }, { Text("待跟进 · ${pending.size}") })
                                    }
                                    if (pendingOnly && pending.isEmpty()) ShadowEmptyState(Mark.Money, "当前已加载的售后均已足额到账。")
                                }
                                items(if (pendingOnly) pending else model.cases,key = { it.id }) { c ->
                                    val currency = c.product.currency
                                    val reliable = c.refunds.none { it.needsReview }
                                    val remaining = c.remaining.toBigDecimal()
                                    val amounts = if (reliable && remaining.signum() != 0) listOf(
                                        (if (remaining.signum() < 0) "多到账" else "待到账") to lifeMoneyText(remaining.abs().toPlainString(),currency)
                                    ) else emptyList()
                                    ValueEntry(c.product.name, c.progress, listOfNotNull(
                                        c.returned.takeIf(String::isNotBlank)?.let { "寄回 $it" }, c.note.takeIf(String::isNotBlank)
                                    ).joinToString(" · "), if (reliable) valueFraction(c.received.toBigDecimal(),c.expected.toBigDecimal()) else null,
                                        warning = !reliable || remaining.signum() < 0, mark = Mark.Money,
                                        tone = if (c.progress == "已足额到账") ShadowTone.Green else ShadowTone.Gold,
                                        measurements = listOf("预计退款" to lifeMoneyText(c.expected,currency)) + amounts) {
                                        launch(intent(this@LifeAfterSaleActivity,owner,c.product.record,c.product.id,c.id))
                                    }
                                }
                                if (model.nextCases != null) item { OutlinedButton(onClick = model::more,enabled = !model.busy) { Text("更多售后单") } }
                            }
                            model.error?.let { message -> item { Text(message,color = MaterialTheme.colorScheme.error)
                                if (form == null) TextButton(onClick = model::resume) { Text("重新读取") }
                            } }
                        }
                    }
                }
            }
        } }
    }
}

@Composable private fun MoneySummary(c: AfterSaleCase) {
    val code = c.product.currency
    val needsReview = c.refunds.any { it.needsReview }
    val remaining = c.remaining.toBigDecimal()
    ValuePanel(if (needsReview) "预计退款" else if (remaining.signum() < 0) "多到账" else "待到账",
        lifeMoneyText(if (needsReview) c.expected else remaining.abs().toPlainString(),code)) {
        ValueFacts(listOf("预计退款" to lifeMoneyText(c.expected,code),
            (if (needsReview) "原分摊合计" else "已分摊到账") to lifeMoneyText(c.received,code))) { ledgerTone(it)?.ink }
        if (needsReview) Text("请核对这笔退款的分摊金额后再确认差额。")
        else ValueBar(valueFraction(c.received.toBigDecimal(), c.expected.toBigDecimal()), color = when {
            remaining.signum() < 0 -> ShadowTone.Orange.accent
            remaining.signum() == 0 -> ShadowTone.Green.accent
            else -> ShadowTone.Gold.accent
        })
    }
}

private fun LazyListScope.afterSaleForm(model: LifeAfterSaleModel, form: JSONObject) {
    val currency = form.getString("currency")
    val source = model.detail?.case
    val stale = source != null && source.revision != form.optInt("revision")
    val enabled = !model.busy && !stale
    item { Text(form.getString("name"),style = MaterialTheme.typography.titleLarge) }
    if (stale) item { JournalError("售后已有新版本，请按最新金额重新填写。",model::reloadDraft) }
    item { ShadowTextField(form.getString("expected"),{ if (it.length <= 25) model.change("expected",it) },Modifier.fillMaxWidth(),enabled = enabled,
        singleLine = true,label = { Text("预计退款（$currency）") },keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)) }
    item { ShadowDateField(form.getString("returned"), "寄回日期", enabled) { model.change("returned", it) } }
    item { ShadowTextField(form.getString("note"),{ if (it.length <= 2000) model.change("note",it) },Modifier.fillMaxWidth(),
        enabled = enabled,label = { Text("售后备注") }) }
    if (source == null) item { Text("保存售后单后，可分配这笔购买已到账的退款。") }
    else {
        item { Text("分配已到账退款",style = MaterialTheme.typography.titleMedium) }
        if (source.refunds.isEmpty()) item { Text("原购买暂无已关联的到账退款。") }
        itemsIndexed(source.refunds, key = { _, row -> row.id }) { index, row ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val delta = form.getJSONObject("changes")
                Text("第 ${index + 1} 笔 · 到账 ${lifeMoneyText(row.total, currency)}")
                ShadowTextField(if (delta.has(row.id)) delta.getString(row.id) else row.allocated.toBigDecimal().stripTrailingZeros().toPlainString(),
                    { if (it.length <= 25) model.allocate(row.id,it) },Modifier.fillMaxWidth(),enabled = enabled,singleLine = true,
                    label = { Text("分给本案的金额") },supportingText = { Text("本案最多可用 ${lifeMoneyText(row.available.toBigDecimal().max(java.math.BigDecimal.ZERO).toPlainString(),currency)}") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        }
    }
    item { Button(onClick = model::save,enabled = enabled && form.getString("expected").isNotBlank(),modifier = Modifier.fillMaxWidth()) { Text("保存售后") } }
}
