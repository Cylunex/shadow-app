package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.shadow.app.ShadowCheckRow
import com.shadow.app.ShadowLocalDateTimeField
import androidx.compose.material.icons.outlined.KeyboardArrowDown

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowCard
import com.shadow.app.Mark

import com.shadow.app.ShadowTextField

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

class LifeReservationActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, tripId: String, reservationId: String? = null) =
            Intent(context,LifeReservationActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("trip",mealIdValue(tripId)).putExtra("reservation",reservationId?.let(::mealIdValue))
    }
    private val model by viewModels<ReservationModel>()
    override fun onResume() { super.onResume(); model.resume() }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { model.resume() }
            val launchChild = rememberLifeChildLauncher(this@LifeReservationActivity)
            val current = model.record
            val account = model.owner
            val back = com.shadow.app.rememberDraftBack(
                model.owner != null && model.draftChanged && model.receipt == null, model.busy,
            ) {
                if (!model.busy) {
                    if (current?.row != null && model.draft != null && model.receipt == null) model.closeEditor()
                    else finish()
                }
            }
            androidx.activity.compose.BackHandler { back() }
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = { ShadowTopAppBar(title = { Text(if (current?.row == null) "新增预订" else "预订登记") }, navigationIcon = {
                IconButton(onClick = back, enabled = !model.busy) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }, scrollBehavior = scroll) }) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentPadding = PaddingValues(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val receipt = model.receipt
                    val error = model.error
                    if (account == null || !model.ready || current == null) {
                        item { if (error != null) JournalError(error,model::resume) else LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    } else {
                        item { Text(current.tripTitle,style = MaterialTheme.typography.titleLarge); Text("旅程时区 · ${current.zone.id}") }
                        if (receipt != null) item {
                            Text(receipt.message)
                            when {
                                receipt.conflict || receipt.canCorrect -> OutlinedButton(onClick = model::reloadForEdit) { Text("读取最新版本并重新编辑") }
                                receipt.status == JournalStatus.COMMITTED && !model.verified -> TextButton(onClick = model::verifyCommitted) { Text("重新核对预订") }
                                receipt.status != JournalStatus.COMMITTED -> TextButton(enabled = !model.busy,onClick = model::retry) { Text("按原记录重试") }
                            }
                        }
                        val row = current.row
                        if (model.verified && model.voiding) {
                            item {
                                Text("预订已作废", style = MaterialTheme.typography.titleLarge)
                                Button(onClick = ::finish) { Text("返回旅程") }
                            }
                        } else if ((model.draft == null || model.verified) && row != null) {
                            item {
                                ShadowCard(padding = 16.dp) {
                                    Text(listOfNotNull(reservationKinds[row.mealText("reservation_type")], reservationStates[row.mealText("state")],
                                        if (row.optString("visibility") == "private") "仅自己可见" else "同行可见").joinToString(" · "),
                                        color = Mark.Travel.ink, style = MaterialTheme.typography.labelLarge)
                                    Text(row.getString("title"), style = MaterialTheme.typography.headlineSmall)
                                    val legs = listOfNotNull(row.mealText("origin")?.let { "出发地" to it },
                                        row.mealText("destination")?.let { "目的地" to it })
                                    if (legs.isNotEmpty()) LifeMetricGrid(legs)
                                    val times = listOfNotNull(row.mealText("starts_at")?.let { "开始" to current.localStamp(it) },
                                        row.mealText("ends_at")?.let { "结束" to current.localStamp(it) })
                                    times.forEach { (label, value) -> Text("$label · $value", style = MaterialTheme.typography.bodyMedium) }
                                    val ticket = reservationFields.filterKeys { it !in setOf("origin", "destination") }.mapNotNull { (key, label) ->
                                        row.mealText(key)?.let { label to it }
                                    }
                                    if (ticket.isNotEmpty()) {
                                        HorizontalDivider()
                                        ValueFacts(ticket)
                                    }
                                }
                            }
                            row.mealText("fare_entry_id")?.let { fare -> item {
                                val target = DayRecordTarget("money", "money_entry", fare, null)
                                var amount by remember(account, fare) { mutableStateOf<String?>(null) }
                                LaunchedEffect(account, fare) {
                                    amount = try {
                                        readLifeApi(application as ShadowApp, account, requireNotNull(target.path)) { input ->
                                            target.readDetail(input.readLifeJson()).fields.firstOrNull { it.first == "金额" }?.second
                                        }
                                    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
                                }
                                OutlinedButton(onClick = { launchChild(LifeDayDetailActivity.intent(this@LifeReservationActivity, account, target)) }) {
                                    Text(amount?.let { "实付票价 · $it" } ?: "查看关联票价付款")
                                }
                            } }
                            if (row.mealText("source_id") != null) item { Text("已关联原始凭据") }
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (current.canEdit) {
                                        FilledTonalButton(onClick = { model.edit(false) }) { Text("修改预订") }
                                        if (row.optString("state") != "cancelled") TextButton(onClick = { model.edit(true) }) { Text("登记取消") }
                                        if (model.canVoid) TextButton(onClick = { model.edit(false, forVoid = true) }) { Text("作废误录") }
                                    }
                                    val ref = DayRecordTarget("travel","reservation",row.getString("id"),current.tripId).cardRef()
                                    if (ref != null) LifeRecordDiscussion(this@LifeReservationActivity,account,ref)
                                }
                            }
                        } else if (row == null && !current.canEdit) {
                            item { Text("你在这个旅程中只有查看权限。") }
                        } else if (model.voiding && receipt == null) {
                            val form = requireNotNull(model.draft)
                            item {
                                Text("作废 ${row?.getString("title").orEmpty()}", style = MaterialTheme.typography.titleLarge)
                                Text("这条误录将从旅程中移除。已关联的付款仍保留在账本。")
                            }
                            item { ReservationText("作废原因", form, "voidReason", !model.busy) { model.change("voidReason", it.take(500)) } }
                            item { Button(onClick = model::save, enabled = !model.busy && form.optString("voidReason").isNotBlank()) { Text("确认作废") } }
                        } else if (receipt == null) {
                            val form = model.draft
                            if (form != null) {
                                val active = !model.busy
                                item { ReservationChoice("预订类型",reservationKinds,form.optString("reservation_type"),active) { model.change("reservation_type",it) } }
                                item { ReservationText("预订名称",form,"title",active) { model.change("title",it) } }
                                item { ReservationChoice("状态",reservationStates,form.optString("state"),active) { model.change("state",it) } }
                                item { ReservationChoice("可见范围",mapOf("private" to "仅自己可见","shared" to "同行可见"),form.optString("visibility"),active) { model.change("visibility",it) } }
                                for ((key,label) in mapOf("starts_at" to "开始时间","ends_at" to "结束时间")) item {
                                    ShadowLocalDateTimeField(form.optString(key), label.removeSuffix("时间"),
                                        enabled = active, zone = current.zone, chooseOffset = true) { model.change(key, it) }
                                }
                                for ((key,label) in reservationFields) item {
                                    ReservationText(label, form, key, active, next = key != reservationFields.keys.last()) {
                                        model.change(key,it)
                                    }
                                }
                                if (row == null) {
                                    item { ShadowCheckRow("同时记录已实际支付的票价", form.optBoolean("hasFare"), { model.change("hasFare", it) }, enabled = active) }
                                    if (form.optBoolean("hasFare")) {
                                        if (model.foreignFare || form.has("fareCurrency")) item {
                                            val currency = form.optString("fareCurrency", "CNY")
                                            ShadowTextField(currency, { model.change("fareCurrency", it.uppercase(Locale.ROOT).take(3)) },
                                                Modifier.fillMaxWidth(), enabled = active, singleLine = true, label = { Text("实付币种") },
                                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                for (code in listOf("CNY", "USD", "JPY", "EUR", "HKD")) {
                                                    com.shadow.app.ShadowFilterChip(currency == code, { model.change("fareCurrency", code) },
                                                        enabled = active, label = { Text(code) })
                                                }
                                            }
                                        }
                                        item { ReservationText("实付金额",form,"fare",active,true) { model.change("fare",it) } }
                                        item {
                                            Text("实际付款日期")
                                            JournalDateSelector(LocalDate.parse(form.getString("fareDate")),{model.change("fareDate",it.toString())},step=false)
                                        }
                                    }
                                }
                                if (form.optString("state") == "cancelled") item { Text("这次更改只更新旅程中的预订状态。") }
                                item { Button(onClick = model::save,enabled = active) { Text(if (row == null) "保存预订" else "保存更改") } }
                            }
                        }
                        if (error != null) item { Text(error,color=MaterialTheme.colorScheme.error) }
                    }
                }
            }
        } }
    }
}
@Composable private fun ReservationChoice(label: String, choices: Map<String,String>, selected: String, active: Boolean, choose:(String)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = active) {
            Text("$label · ${choices[selected] ?: selected}")
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
            choices.forEach { (code,text) -> DropdownMenuItem(text={Text(text)},onClick={choose(code);expanded=false}) }
        }
    }
}
@Composable private fun ReservationText(label:String,form:JSONObject,key:String,active:Boolean,money:Boolean=false,next:Boolean=false,change:(String)->Unit) {
    ShadowTextField(form.optString(key),change,Modifier.fillMaxWidth(),enabled=active,singleLine=true,label={Text(label)},
        keyboardOptions = KeyboardOptions(keyboardType = if (money) KeyboardType.Decimal else KeyboardType.Text),
        imeAction = if (next) ImeAction.Next else ImeAction.Unspecified)
}
