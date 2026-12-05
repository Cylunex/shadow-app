package com.shadow.app.life

import com.shadow.app.localTimestampLabel

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

@Composable internal fun ForeignAllocations(m:FinanceModel,d:JSONObject,enabled:Boolean){
    val rows=d.reviewRows("allocations")
    Text("分摊人及原币份额",style=MaterialTheme.typography.titleMedium)
    fun write(updated:List<JSONObject>){m.change("allocations",JSONArray(updated))}
    rows.forEachIndexed{index,row->
        fun update(key:String,value:String){write(rows.mapIndexed{i,r->if(i==index)JSONObject(r.toString()).put(key,value) else r})}
        ShadowTextField(row.optString("participant_label"), { update("participant_label", it.take(100)) },
            Modifier.fillMaxWidth(), label = { Text("分摊人") }, enabled = enabled)
        ShadowTextField(row.optString("original_amount"), { update("original_amount", it.take(27)) },
            Modifier.fillMaxWidth(), label = { Text("原币份额") }, enabled = enabled,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
        TextButton(onClick={write(rows.filterIndexed{i,_->i!=index})},enabled=enabled){Text("移除分摊人")}
    }
    if(rows.size<20)OutlinedButton(onClick={write(rows+JSONObject().put("participant_label","").put("original_amount",""))},enabled=enabled){Text("添加分摊人")}
}
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ForeignRecords(model:FinanceModel,page:FinancePage,open:(String)->Unit,source:(DayRecordTarget)->Unit){
    if(model.id==null){
        val addEntry: @Composable () -> Unit = {
            Button(onClick = { model.start(FinanceEdit.Foreign) }) { Text("记外币款项") }
        }
        if (page.rows.isNotEmpty()) addEntry()
        FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
            for((key,label) in mapOf("" to "全部","pending" to "待结算","settled" to "已结算"))ShadowFilterChip(model.query==key,{model.search(key)},label={Text(label)})
        }
        if(page.rows.isEmpty()) ShadowEmptyState(Mark.Money, "没有匹配的外币流水。", addEntry)
        for ((currency, rows) in page.rows.groupBy { it.getString("currency") }) {
            Text("$currency · ${rows.size} 笔", style = MaterialTheme.typography.titleMedium)
            for (r in rows) {
                val bank = r.optJSONObject("settlement")
                val status = when {
                    bank != null -> "已结算"
                    currency != "CNY" && r.has("settlement") -> "待结算"
                    else -> null
                }
                val split = r.reviewRows("allocations")
                val facts = listOfNotNull(bank?.let { "实际结算" to "${it.getString("amount").decimalText()} ${it.getString("currency")}" },
                    split.takeIf { it.isNotEmpty() }?.let { "待结清份额" to "${it.count { part -> part.getString("state") == "unsettled" }}/${it.size}" })
                ValueEntry(r.reviewText("counterparty") ?: "原币流水", lifeMoneyText(r.getString("amount"),currency),
                    listOfNotNull(r.getString("occurred_on"),r.reviewText("entry_type")?.let(::lifeRecordLabel),status).joinToString(" · "),
                    measurements = facts) { open(r.getString("id")) }
            }
        }
        if(page.truncated)Text("当前显示最近 100 笔。")
        return
    }
    val r=page.rows.single();Text(r.reviewText("counterparty")?:"原币流水",style=MaterialTheme.typography.headlineSmall)
    ValuePanel("原币 · " + r.getString("occurred_on"), lifeMoneyText(r.getString("amount"),r.getString("currency"))) {
        r.reviewText("entry_type")?.let { Text(lifeRecordLabel(it) ?: it) }
    }
    val settlement=r.optJSONObject("settlement")
    if (settlement != null) {
        ValuePanel("银行实际结算", moneyLine(settlement, "amount").orEmpty()) {
            DataCaption(listOfNotNull(settlement.getString("settled_on"), settlement.reviewText("source_ref")?.let { "账单来源 $it" }).joinToString(" · "))
        }
    } else if (r.getString("currency") != "CNY") OutlinedButton(onClick = { model.start(FinanceEdit.Settlement, r) }) { Text("补银行实际结算") }
    r.reviewText("base_amount")?.let { amount ->
        ValuePanel("报价参考换算", "${amount.decimalText()} ${r.getString("base_currency")}") {
            DataCaption("汇率 ${r.getString("rate").decimalText()}")
            localTimestampLabel(r.reviewText("quoted_at"), recordZone(r.reviewText("time_zone")))?.let { DataCaption("报价时间 $it") }
            r.reviewText("source_ref")?.let { DataCaption("报价来源 $it") }
        }
    }
    OutlinedButton(onClick={source(DayRecordTarget("money","money_entry",r.getString("id"),null))}){Text("打开原收支记录与卡片")}
    r.reviewText("trip_id")?.let{trip->TextButton(onClick={source(DayRecordTarget("travel","trip",trip,null))}){Text("查看关联旅程")}}
    val allocations = r.reviewRows("allocations")
    if (allocations.isNotEmpty()) LifeSectionTitle("分摊明细")
    for(a in allocations){
        val state=a.getString("state")
        ReviewRow(a.getString("participant_label"),a.getString("original_amount").decimalText()+" "+r.getString("currency")+" · "+when(state){"settled"->"已结清";"waived"->"已免除";else->"待结清"})
        if(state=="unsettled")TextButton(onClick={model.start(FinanceEdit.Allocation,r,a)}){Text("更新分摊状态")}
    }
}
