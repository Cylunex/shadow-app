package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import java.time.LocalDate

class LifeMoneyCorrectionActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, recordId: String): Intent {
            require(DayRecordTarget("money","money_entry",recordId,null).path != null) { "账目链接无效。" }
            return Intent(context,LifeMoneyCorrectionActivity::class.java).putExtra("owner",owner.accountId)
                .putExtra("subject",owner.subjectId).putExtra("generation",owner.generation).putExtra("record",recordId)
        }
    }

    private val model by viewModels<LifeMoneyCorrectionModel>()
    override fun onResume() { super.onResume(); model.foreground() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { model.foreground() }
            val back = com.shadow.app.rememberDraftBack(
                model.original?.fields?.let { model.fields != it } == true && model.receipt == null && model.latest == null,
                model.original != null && model.busy, ::finish,
            )
            androidx.activity.compose.BackHandler(onBack = back)
            Scaffold(topBar = { ShadowTopAppBar(title = { Text("更正账目") }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }) }) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentPadding = PaddingValues(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val source = model.original
                    val latest = model.latest
                    val receipt = model.receipt
                    if (latest != null) {
                        item { Text("已保存到 Life",style = MaterialTheme.typography.titleLarge) }
                        item { Text("${latest.fields["currency"]} ${latest.fields["amount"]}",style = MaterialTheme.typography.headlineMedium) }
                        item { Text("${latest.fields["date"]} · ${lifeRecordLabel(latest.type)} · 第 ${latest.revision} 版") }
                        for (key in listOf("counterparty","category","note")) latest.fields[key]?.takeIf(String::isNotBlank)?.let { item { Text(it) } }
                        item { Button(onClick = ::finish) { Text("返回账目详情") } }
                    } else if (source == null || !model.ready) {
                        item {
                            model.error?.let { JournalError(it, model::foreground) }
                                ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    } else if (receipt != null) {
                        item { Text(if (receipt.status == JournalStatus.COMMITTED) "服务端已确认，正在核对原账目" else receipt.message,
                            style = MaterialTheme.typography.titleMedium) }
                        if (receipt.conflict) {
                            item { Text("账目可能已有新版本。支出不能低于已退金额，退款不能超过原交易余额；有关联汇率、分摊或银行结算时，金额与币种受限，交易日期也不能晚于结算日。") }
                        }
                        if (receipt.canCorrect || receipt.conflict) item { OutlinedButton(onClick = model::revise, enabled = !model.busy) {
                            Text(if (receipt.conflict) "从最新账目重新填写" else "修改更正内容")
                        } }
                        if (receipt.status != JournalStatus.COMMITTED || model.error != null) item {
                            TextButton(onClick = model::retry, enabled = !model.busy) {
                                Text(if (receipt.status == JournalStatus.COMMITTED) "重新读取账目" else "重新同步")
                            }
                        }
                        model.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                    } else {
                        correctionForm(source, model)
                    }
                }
            }
        } }
    }
}

private fun LazyListScope.correctionForm(source: MoneyCorrectionRecord, model: LifeMoneyCorrectionModel) {
    val values = model.fields
    fun input(key: String, label: String, limit: Int, multiline: Boolean = false, type: KeyboardType = KeyboardType.Text, next: Boolean = false) {
        item(key = key) {
            ShadowTextField(values.getValue(key), { if (it.length <= limit) model.field(key, if (key == "amount") normalizeLifeAmountInput(it) else it) },
                Modifier.fillMaxWidth(), enabled = !model.busy, singleLine = !multiline, label = { Text(label) },
                keyboardOptions = KeyboardOptions(keyboardType = type,
                    capitalization = if (key == "currency") KeyboardCapitalization.Characters else KeyboardCapitalization.Unspecified),
                imeAction = if (next) ImeAction.Next else ImeAction.Unspecified)
        }
    }
    item { Text("${lifeRecordLabel(source.type)} · 第 ${source.revision} 版",style = MaterialTheme.typography.titleMedium) }
    model.reloaded?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
    input("amount","原币金额",25,type = KeyboardType.Decimal,next=true)
    input("currency","币种",3)
    item {
        Text("交易日期 · ${source.zone.id}",style = MaterialTheme.typography.labelLarge)
        JournalDateSelector(LocalDate.parse(values.getValue("date")), { model.field("date",it.toString()) }, step = false)
    }
    input("time","当地时间（选填）",18)
    if (source.instant != null && values["date"] != source.fields["date"] && values["time"] == source.fields["time"]) {
        item { ShadowFilterChip(selected = values["move_time"] == "yes", enabled = !model.busy,
            onClick = { model.field("move_time",if (values["move_time"] == "yes") "" else "yes") },
            label = { Text("在新日期沿用 ${values["time"]}") }) }
    }
    input("category","分类（选填）",80,next=true)
    input("counterparty","交易对方（选填）",200)
    item {
        var expanded by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = !model.busy) {
                Text("支付方式 · ${correctionPaymentMethods[values["payment_method"]]}")
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                correctionPaymentMethods.forEach { (key,label) -> DropdownMenuItem(text = { Text(label) },
                    onClick = { model.field("payment_method",key); expanded = false }) }
            }
        }
    }
    input("note","备注（选填）",2000,multiline = true)
    item {
        Text("更正原因必填，可选择或自行填写", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (reason in listOf("金额有误", "日期有误", "调整分类")) {
                ShadowFilterChip(selected = values["reason"] == reason, enabled = !model.busy,
                    onClick = { model.field("reason", reason) }, label = { Text(reason) })
            }
        }
    }
    input("reason","更正原因",500,multiline = true)
    model.error?.let { item { Text(it,color = MaterialTheme.colorScheme.error) } }
    item {
        Button(onClick = model::save, enabled = !model.busy && values.getValue("reason").isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(if (model.busy) "正在提交…" else "保存更正")
        }
    }
}
