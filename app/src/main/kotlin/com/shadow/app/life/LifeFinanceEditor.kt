package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.shadow.app.ShadowCheckRow
import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowLocalDateTimeField
import com.shadow.app.ShadowTimeField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import java.time.ZoneId

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FinanceEditor(m:FinanceModel,store:FinanceStore){
    val d=m.draft?:return;val mode=m.edit?:return;val can=!m.locked&&!m.busy
    if (mode == FinanceEdit.Budget && !writableBudget(d)) {
        d.reviewText("currency")?.let { Text("原预算以 $it 计价，仅供查看。") }
        OutlinedButton(onClick = m::discard) { Text("返回预算明细") }
        return
    }
    @Composable fun field(key:String,label:String,max:Int=200,active:Boolean=can,next:Boolean=false){
        val value = if (d.isNull(key)) "" else d.optString(key)
        val change: (String) -> Unit = { m.change(key, it.take(max)) }
        when (key) {
            "occurred_on", "settled_on", "next_due_on", "ended_on", "effective_due_on", "intended_on",
            "started_on", "expires_on" -> ShadowDateField(value, label, active, change = change)
            "local_time" -> ShadowTimeField(value, label, active, change = change)
            "snoozed_until" -> ShadowLocalDateTimeField(value, label, active, ZoneId.of(d.getString("time_zone")),
                change = change)
            else -> {
                val keyboard = when (key) {
                    "interval_days", "replenish_lead_days", "total_units", "units" -> KeyboardType.Number
                    "amount", "rate", "base_amount", "expected_amount", "initial_quantity", "expected_daily_usage",
                    "replenish_threshold", "quantity", "pack_count", "pack_size", "discount" -> KeyboardType.Decimal
                    else -> KeyboardType.Text
                }
                ShadowTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) },
                    singleLine = key != "note", enabled = active,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard,
                        capitalization = if (key == "currency") KeyboardCapitalization.Characters else KeyboardCapitalization.Unspecified),
                    imeAction = if (next) ImeAction.Next else ImeAction.Unspecified)
            }
        }
    }
    @Composable fun choose(key:String,label:String,list:Map<String,String>,active:Boolean=can){
        Text(label,style=MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
            for((k,v) in list)ShadowFilterChip(selected=(d.reviewText(key) ?: "skip".takeIf { key == "missing_date_policy" }) == k,onClick={m.change(key,k)},label={Text(v)},enabled=active)
        }
    }
    fun states(vararg keys:String)=keys.associateWith(::financeLabel)
    @Composable fun link(){
        var selecting by rememberSaveable{mutableStateOf(false)}
        if(d.has("linked_record_id"))Text(d.reviewText("recordTitle") ?: "已关联原收支")
        OutlinedButton(onClick={selecting=!selecting},enabled=can){Text(if(d.has("linked_record_id"))"更换实际支出" else "选择实际支出")}
        if(selecting) FinanceExpensePicker(store){record,_,title->m.change("linked_record_id",record);m.change("recordTitle",title);selecting=false}
    }
    when(mode){
        FinanceEdit.Foreign->{
            choose("entry_type","收支",mapOf("expense" to "支出","income" to "收入"))
            field("occurred_on","交易日期",10);field("currency","原币（三位代码）",3,next=true);field("amount","原币金额",27,next=true)
            field("counterparty","交易方（可选）",next=true);field("category","分类（可选）",80,next=true);field("note","备注（可选）",2000)
            field("rate","参考汇率（人民币 / 原币，可选）",28,next=d.reviewText("rate")!=null)
            if(d.reviewText("rate")!=null){field("base_amount","参考人民币金额",27,next=true);field("quoted_at","报价时刻（带时区）",35,next=true);field("source_ref","报价来源（可选）",500)}
            if(d.optString("entry_type")=="expense")ForeignAllocations(m,d,can)
        }
        FinanceEdit.Settlement->{field("amount","银行实际结算人民币金额",27);field("settled_on","账单结算日期",10);field("source_ref","账单来源（可选）",500)}
        FinanceEdit.Allocation->{choose("state","分摊状态",mapOf("settled" to "已结清","waived" to "免除"));if(d.optString("state")=="settled")field("settled_on","结清日期",10)}
        FinanceEdit.Budget->{
            Text("预算月 ${d.getString("period")}");field("category","分类（留空为总预算）",80,can&&!d.has("id"),next=true)
            field("amount","预算金额（CNY）",27)
        }
        FinanceEdit.Recurring->{
            field("title","周期事项",next=true);field("amount","预计金额（CNY，可选）",27,next=true);field("category","分类",80)
            choose("cadence","重复频率",states("daily","weekly","monthly","yearly","interval"),can&&!d.has("id"))
            if(d.optString("cadence")=="interval")field("interval_days","间隔天数",3,can&&!d.has("id"))
            field("next_due_on","下次日期",10);field("local_time","当地提醒时间（可选）",8)
            if (!d.has("id") && d.reviewText("cadence") in setOf("monthly", "yearly")) {
                d.reviewText("anchor_on")?.let { DataCaption("按每月 ${it.takeLast(2).toInt()} 日续期，修改下次日期后以新日期为准。") }
                choose("missing_date_policy","当月没有这一天",mapOf("skip" to "跳过该期","last_day" to "使用当月最后一天"))
            }
            choose("state","计划状态",states("active","paused","ended"))
            if(d.optString("state")=="ended")field("ended_on","终止日期",10)
            Text("时区 ${d.getString("time_zone")}");d.reviewText("recurrence_rule")?.let{Text("既有规则 $it")}
        }
        FinanceEdit.Occurrence->{
            choose("state","期次状态",states("pending","handled","dismissed","snoozed"))
            field("effective_due_on","调整后的到期日期",10)
            if(d.getString("state")=="snoozed")field("snoozed_until","延至（${d.getString("time_zone")}）",48)
            link()
        }
        FinanceEdit.Wish->{
            field("title","想买什么");field("intended_on","期望日期（可选）",10);field("expected_amount","预计金额（可选）",27,next=!d.reviewText("expected_amount").isNullOrBlank())
            if(!d.reviewText("expected_amount").isNullOrBlank())field("currency","原币（如 CNY）",3)
            choose("state","状态",states("planned","purchased","cancelled"));if(d.optString("state")=="purchased")link()
        }
        FinanceEdit.Card->{
            field("name","卡名",next=true);field("merchant_name","商户（可选）",next=true);field("total_units","总次数",7,next=true);field("unit_label","单位",8)
            field("started_on","启用日期",10);field("expires_on","到期日（可选）",10);choose("state","状态",states("active","closed"));field("note","备注",2000)
        }
        FinanceEdit.Supply->{
            field("item_name","耗材名称");field("started_on","开始日期",10)
            choose("usage_state","使用阶段",mapOf("in_use" to "已开封","pending" to "待开封"))
            choose("quantity_unit","单位",mapOf("g" to "克","ml" to "毫升","count" to "计数"))
            if(d.optString("quantity_unit")=="count")field("quantity_label","数量单位（如 卷）",16,next=true)
            field("initial_quantity","初始数量（可选）",27,next=true);field("expected_daily_usage","预计每日用量（可选）",27)
            choose("state","周期状态",states("active","completed","replenished","discarded"))
            if(d.optString("state")!="active"||d.has("ended_on"))field("ended_on","结束日期",10)
            if(d.optString("usage_state")=="in_use"){
                choose("match_mode","扣减依据",mapOf("none" to "手工登记","exact_name" to "按摄入名称匹配")+
                    (if(d.optString("match_mode")=="food_ref")mapOf("food_ref" to "保留原食物关联") else emptyMap()))
                if(d.optString("match_mode")=="exact_name")field("match_value","摄入的准确名称",next=true)
                field("replenish_threshold","补货阈值（可选）",27,next=true);field("replenish_lead_days","补货提前天数（可选）",3)
                ShadowCheckRow("启用补货提醒", d.optBoolean("reminder_enabled"), { m.change("reminder_enabled", it) }, enabled = can)
            }
            field("note","备注",2000)
        }
        FinanceEdit.Redeem,FinanceEdit.Use->{
            field("occurred_on","使用日期",10)
            if(mode==FinanceEdit.Use)field("quantity","实际用量",27,next=true) else field("units","实际次数",7,next=true)
            field("note","备注",2000);if(d.has("use_id"))choose("state","这次使用",mapOf("active" to "有效","voided" to "撤销误记"))
        }
        FinanceEdit.Spec->{
            field("product","同款商品名",next=true);field("pack_count","包装数",23,next=true);field("pack_size","每包净含量",23)
            choose("unit","规格单位",mapOf("g" to "克","kg" to "千克","ml" to "毫升","L" to "升","件" to "件"))
            choose("price_basis","行价口径",mapOf("listed" to "标价","paid" to "实付"))
            if (d.optString("price_basis") == "paid") DataCaption("实付行价已包含优惠，保存时不再扣减。")
            else field("discount","已知该行优惠",27)
        }
    }
    Button(onClick = m::save, enabled = !m.busy) { Text(if (m.busy) "正在保存…" else if (m.locked) "继续提交" else "保存") }
}

@Composable internal fun FinanceExpensePicker(store:FinanceStore,choose:(recordId:String,entryId:String,label:String)->Unit){
    var text by rememberSaveable{mutableStateOf("")};var query by rememberSaveable{mutableStateOf("")};var cursor by rememberSaveable{mutableStateOf<String?>(null)}
    var page by remember(store,query,cursor){mutableStateOf<FinancePage?>(null)};var error by remember(store,query,cursor){mutableStateOf<String?>(null)}
    var attempt by remember{mutableIntStateOf(0)};val scope=rememberCoroutineScope()
    LaunchedEffect(store,query,cursor,attempt){error=null;try{page=store.actualRecords(query,cursor)}catch(c:CancellationException){throw c}catch(e:Exception){error=e.message}}
    fun search(value: String) { query = value.trim(); cursor = null; attempt++ }
    ShadowSearchBar(text, { text = it.take(200) }, "查找已确认支出", onSubmit = { search(text) }, onClear = { text = ""; search("") })
    error?.let{JournalError(it){attempt++}}
    for(row in page?.rows.orEmpty()){
        val description=listOfNotNull(row.reviewText("occurred_on"),moneyLine(row,"amount")).joinToString(" · ")
        ReviewRow(row.getString("title"),description){
            scope.launch{try{choose(store.expenseSource(row),row.getString("id"),listOf(row.getString("title"),description).joinToString(" · "))}catch(c:CancellationException){throw c}catch(e:Exception){error=e.message}}
        }
    }
    if(page?.rows?.isEmpty()==true)Text("没有匹配的支出。")
    page?.next?.let{next->TextButton(onClick={cursor=next}){Text("更多支出")}}
}
