package com.shadow.app.life

import org.json.JSONObject
import java.time.LocalDate

internal enum class VoidKind(val title:String,val capability:String,val section:String){
    Meal("餐食","life.void_meal","meal"),Purchase("购买","life.void_purchase","purchase"),Money("收支","money.void_entry","money")
}
internal data class VoidSource(val id:String,val revision:Int,val state:String,val title:String,val day:LocalDate,val payments:Boolean,val purchaseId:String?=null)
internal fun voidSource(kind:VoidKind,requested:String,json:JSONObject):VoidSource{
    val meal=kind==VoidKind.Meal
    val id=reviewId(json.getString(if(meal)"meal_id" else "record_id"))
    val base=if(meal)json else json.getJSONObject(if(kind==VoidKind.Money)"money_entry" else "purchase")
    check((requested==id || (!meal&&base.getString("id")==requested)) && (meal||base.getString("record_id")==id)){"原记录编号不符。"}
    val title=when(kind){
        VoidKind.Meal->listOfNotNull(mealLabels[json.getString("meal_type")],json.reviewRows("items").take(4).joinToString("、"){it.getString("name")}.takeIf(String::isNotBlank)).joinToString(" · ")
        VoidKind.Money->listOfNotNull(base.reviewText("counterparty"),base.getString("amount")+" "+base.getString("currency")).joinToString(" · ")
        VoidKind.Purchase->listOfNotNull(base.reviewText("merchant"),base.reviewText("amount")?.let{"$it ${base.getString("currency")}"}).joinToString(" · ").ifBlank{"购买记录"}
    }
    val linked=meal && (json.reviewRows("payments").isNotEmpty()||json.reviewRows("related_records").any{it.reviewText("domain")=="money"&&it.reviewText("kind")=="money_entry"})
    return VoidSource(id,json.getInt("revision"),json.getString("state"),title,LocalDate.parse(json.getString("occurred_on")),linked,
        json.optJSONObject("purchase")?.takeIf { kind==VoidKind.Money && it.reviewText("record_id")==id }?.reviewText("id"))
}
internal fun voidCommand(kind:VoidKind,base:VoidSource,reason:String,retain:String?):JournalCommand{
    require(base.purchaseId==null){"请从原购买记录作废这笔关联金额。"}
    val why=reason.trim()
    require(base.state==if(kind==VoidKind.Meal)"active" else "confirmed"){"这条记录已经作废或尚未确认。"}
    require(why.length in 1..500){"请填写 1 至 500 字的作废原因。"}
    val input=JSONObject().put(if(kind==VoidKind.Meal)"meal_id" else "record_id",reviewId(base.id)).put("expected_revision",base.revision).put("reason",why)
    if(kind==VoidKind.Meal && (base.payments || retain!=null)){
        require(retain!=null && retain!=base.id){"选择同日保留的餐次，实际付款必须已关联到该餐。"}
        input.put("retained_meal_id",reviewId(retain))
    }
    return JournalCommand(kind.capability,input)
}
internal fun voidReceipt(kind:VoidKind,command:String,id:String,originalRevision:Int,reply:JSONObject):Int{
    val key=if(kind==VoidKind.Meal)"meal_id" else "record_id"
    check(reply.getString("protocol")=="shadow.execution-result"&&reply.getString("command_id")==command&&reply.getString("capability")==kind.capability&&reply.getString("status")=="committed")
    val values=reply.getJSONObject("actual_values");val rev=values.getInt("revision")
    check(values.getString(key)==id&&values.getString("state")=="voided"&&rev>originalRevision)
    val resource=if(kind==VoidKind.Meal)"meal" else "consumption_record"
    check(reply.reviewRows("resources").any{it.getString("type")==resource&&it.getString("id")==id&&it.getInt("revision")==rev})
    return rev
}
