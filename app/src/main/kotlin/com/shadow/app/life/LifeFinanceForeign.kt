package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class FinanceStatsOptions(
    val months: Int = 3, val scene: String = "", val merchants: String = "orders",
    val items: String = "purchased_orders", val currency: String = "CNY",
) {
    init{
        require(months in setOf(1,3,6,12) && scene in financeScenes && merchants in merchantRanks && items in itemRanks)
        require(Regex("[A-Z]{3}").matches(currency))
    }
    fun parameters()=buildString{
        if(scene.isNotEmpty())append("&scopes=").append(scene)
        append("&merchant_rank_by=").append(merchants).append("&item_rank_by=").append(items)
        if (currency != "CNY" || merchants != "orders" || items == "line_spend") append("&currency=").append(currency)
    }
}
internal val financeScenes=linkedMapOf("" to "全部","restaurant_delivery" to "餐饮外卖","grocery_delivery" to "商超到家","dine_in" to "到店餐饮","physical_retail" to "线下零售","drink_snack" to "饮品零食","unknown" to "待识别")
internal val merchantRanks=linkedMapOf("orders" to "订单数","gross_spend" to "消费总额","net_spend" to "退款后净额")
internal val itemRanks=linkedMapOf("purchased_orders" to "购买订单","confirmed_consumptions" to "实际食用","line_spend" to "购买金额")

internal fun foreignCommand(mode:FinanceEdit,d:JSONObject):JournalCommand{
    fun str(key:String)=d.reviewText(key)?:error("请填写完整的交易和日期。")
    fun day(key:String)=LocalDate.parse(str(key))
    val input=when(mode){
        FinanceEdit.Foreign->{
            val draft=LifeMoneyInput(day("occurred_on"),str("entry_type"),str("amount"),str("currency"),
                d.optString("counterparty"),d.optString("category"),d.optString("note"))
            val command=draft.command(ZoneId.of(str("time_zone")))
            require(command.capability==mode.capability){"请使用 CNY 以外的原币。"}
            val body=command.input
            val original=body.getString("amount").toBigDecimal()
            d.reviewText("rate")?.let{r->
                require(r.matches(Regex("[0-9]{1,18}(?:\\.[0-9]{1,12})?")) && r.toBigDecimal().signum()>0){"汇率须为正数，最多 12 位小数。"}
                val base=lifePositiveAmount(str("base_amount"),"USD")
                require((original*r.toBigDecimal()-base).abs()<=BigDecimal("0.000001")){"参考换算和原币乘汇率不一致。"}
                val fx=JSONObject().put("rate",r).put("base_amount",base.toPlainString()).put("base_currency","CNY")
                    .put("source_kind","manual").put("quoted_at",Instant.parse(str("quoted_at")).toString())
                d.reviewText("source_ref")?.let{fx.put("source_ref",it)}
                body.put("conversion",fx)
            }
            if(draft.type=="expense"){
                val rows=d.reviewRows("allocations")
                require(rows.size<=20 && rows.map{it.getString("participant_label").trim().lowercase()}.distinct().size==rows.size){"分摊人须唯一，最多 20 人。"}
                val allocations=JSONArray();var total=BigDecimal.ZERO
                for(row in rows){
                    val label=row.getString("participant_label").trim();require(label.length in 1..100){"请填写分摊人。"}
                    val amount=lifePositiveAmount(row.getString("original_amount"),body.getString("currency"))
                    total+=amount;allocations.put(JSONObject().put("participant_label",label).put("original_amount",amount.toPlainString()).put("state","unsettled"))
                }
                require(total<=original){"分摊合计不能超过原币金额。"};body.put("allocations",allocations)
            }
            body
        }
        FinanceEdit.Settlement->{
            require(day("settled_on")>=day("occurred_on")){"结算日期早于交易日期。"}
            JSONObject().put("money_entry_id",reviewId(str("id"))).put("expected_revision",d.getInt("expected_revision"))
                .put("amount",lifePositiveAmount(str("amount"),"CNY").toPlainString()).put("settled_on",str("settled_on"))
                .apply{d.reviewText("source_ref")?.let{put("source_ref",it)}}
        }
        FinanceEdit.Allocation->{
            val state=str("state");require(state in setOf("settled","waived"))
            JSONObject().put("allocation_id",reviewId(str("allocation_id"))).put("expected_revision",d.getInt("allocation_revision"))
                .put("state",state).apply{if(state=="settled")put("settled_on",day("settled_on").toString())}
        }
        else->error("未知外币操作。")
    }
    return JournalCommand(mode.capability,input)
}
internal fun foreignReceipt(mode:FinanceEdit,d:JSONObject,values:JSONObject,refs:List<JSONObject>):Pair<String,Int>{
    val type=when(mode){FinanceEdit.Foreign->"money_entry";FinanceEdit.Settlement->"money_fx_settlement";else->"shared_expense_allocation"}
    val key=when(mode){FinanceEdit.Foreign->"money_entry_id";FinanceEdit.Settlement->"settlement_id";else->"allocation_id"}
    val resource=refs.single{it.getString("type")==type};check(resource.getString("id")==values.getString(key)&&resource.getInt("revision")>0)
    val id=if(mode==FinanceEdit.Allocation){check(values.getString(key)==d.getString("allocation_id"));d.getString("id")}else values.getString("money_entry_id")
    if(mode!=FinanceEdit.Foreign)check(id==d.getString("id"))
    return reviewId(id) to resource.getInt("revision")
}
internal fun foreignReadback(mode:FinanceEdit,d:JSONObject,row:JSONObject,revision:Int){
    check(row.getString("id")==d.getString("id"))
    if(mode==FinanceEdit.Settlement){
        val actual=row.getJSONObject("settlement");check(actual.getString("settled_on")==d.getString("settled_on") &&
            actual.getString("amount").toBigDecimal().compareTo(d.getString("amount").toBigDecimal())==0)
    }else{
        val part=row.reviewRows("allocations").single{it.getString("id")==d.getString("allocation_id")}
        check(part.getInt("revision")>=revision && (part.getInt("revision")>revision || part.getString("state")==d.getString("state")))
    }
}
