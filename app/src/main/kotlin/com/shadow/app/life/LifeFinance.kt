package com.shadow.app.life

import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal enum class LifeFinanceSection(val title:String,val kind:String?=null,val table:String?=null) {
    Overview("月度账本"), Budgets("预算","budget","budgets"), Recurring("订阅与周期计划","recurring_plan","recurring_plans"),
    Occurrences("周期期次","recurring_occurrence","occurrences"), Wishes("心愿清单","spending_intent","spending_intents"),
    Cards("服务次卡","service_card","items"), Consumables("耗材","use_cycle","use_cycles"), Prices("常购比价"), Stats("消费统计"), Foreign("外币与分摊")
}
internal enum class FinanceEdit(val title:String,val capability:String,val section:LifeFinanceSection,val resultId:String) {
    Foreign("记外币款项","money.record_foreign_entry",LifeFinanceSection.Foreign,"money_entry_id"),
    Settlement("登记实际结算","money.settle_foreign_entry",LifeFinanceSection.Foreign,"money_entry_id"),
    Allocation("更新分摊","money.update_shared_allocation",LifeFinanceSection.Foreign,"allocation_id"),
    Budget("设置预算","money.set_budget",LifeFinanceSection.Budgets,"budget_id"),
    Recurring("周期计划","money.set_recurring_plan",LifeFinanceSection.Recurring,"recurring_plan_id"),
    Occurrence("更新期次","money.set_occurrence_state",LifeFinanceSection.Occurrences,"recurring_occurrence_id"),
    Wish("消费心愿","money.set_spending_intent",LifeFinanceSection.Wishes,"spending_intent_id"),
    Card("服务次卡","money.save_service_card",LifeFinanceSection.Cards,"card_id"),
    Redeem("登记次卡使用","money.record_service_card_use",LifeFinanceSection.Cards,"card_id"),
    Supply("耗材周期","money.set_use_cycle",LifeFinanceSection.Consumables,"use_cycle_id"),
    Use("记录实际消耗","money.record_consumable_use",LifeFinanceSection.Consumables,"use_cycle_id"),
    Spec("填写比价规格","life.set_price_spec",LifeFinanceSection.Prices,"purchase_item_id")
}
internal fun writableBudget(record: JSONObject): Boolean =
    record.reviewText("currency")?.let { it == "CNY" } ?: !record.has("id")

internal fun financeDraft(mode:FinanceEdit,period:YearMonth,date:LocalDate,zone:ZoneId,record:JSONObject?,use:JSONObject?=null):JSONObject {
    val d=JSONObject().put("time_zone",zone.id).put("period",period.toString())
    fun take(row:JSONObject?,vararg keys:String) { if(row!=null) for(k in keys) if(!row.isNull(k)) d.put(k,row.get(k)) }
    when(mode) {
        FinanceEdit.Foreign->d.put("entry_type","expense").put("currency","USD").put("occurred_on",date.toString()).put("quoted_at",java.time.Instant.now().toString())
        FinanceEdit.Settlement,FinanceEdit.Allocation->{
            d.put("settled_on",date.toString());take(record,"occurred_on","currency")
            if(use!=null)d.put("allocation_id",use.getString("id")).put("allocation_revision",use.getInt("revision")).put("state","settled")
        }
        FinanceEdit.Budget -> {
            if (record == null) d.put("currency", "CNY") else take(record, "category", "amount", "currency")
        }
        FinanceEdit.Recurring -> {
            d.put("cadence","monthly").put("state","active").put("next_due_on",date.toString())
            take(record,"title","category","amount","currency","cadence","time_zone","next_due_on","anchor_on","local_time","interval_days","missing_date_policy","recurrence_rule","state","ended_on")
        }
        FinanceEdit.Occurrence -> take(record,"effective_due_on","state","snoozed_until","linked_record_id","feedback")
        FinanceEdit.Wish -> {
            d.put("state","planned").put("currency","CNY")
            if(record==null)d.put("intended_on",date.toString())
            take(record,"title","expected_amount","currency","intended_on","state","linked_record_id")
        }
        FinanceEdit.Card -> {
            d.put("started_on",date.toString()).put("unit_label","次").put("state","active")
            take(record,"name","merchant_name","purchase_record_id","total_units","unit_label","started_on","expires_on","time_zone","state","note")
        }
        FinanceEdit.Supply -> {
            d.put("started_on",date.toString()).put("match_mode","none").put("state","active").put("usage_state","in_use")
            if(record==null) d.put("quantity_unit","count")
            take(record,"purchase_record_id","purchase_item_id","usage_state","quantity_label","note","item_name","started_on","ended_on","state",
                "initial_quantity","quantity_unit","expected_daily_usage","replenish_threshold","replenish_lead_days","time_zone","match_mode","match_value","reminder_enabled")
        }
        FinanceEdit.Redeem,FinanceEdit.Use -> {
            d.put("occurred_on",date.toString()).put("state","active")
            if(mode==FinanceEdit.Redeem) d.put("units",1)
            take(use,"occurred_on","units","quantity","note","state")
            use?.let { d.put("use_id",it.getString("id")) }
        }
        FinanceEdit.Spec -> {
            requireNotNull(record)
            d.put("purchase_item_id",reviewId(record.getString("id")))
            take(record,"product","pack_count","pack_size","unit","price_basis","discount","revision")
            if (d.reviewText("product")==null)d.put("product",record.getString("raw_name"))
        }
    }
    record?.let { d.put("id",reviewId(it.getString("id"))); if(!it.isNull("revision"))d.put("expected_revision",it.getInt("revision")) }
    return d
}

internal fun fillRecurringSuggestion(draft: JSONObject, suggestion: JSONObject) {
    for (key in listOf("title","amount","anchor_on","next_due_on")) draft.put(key,suggestion.getString(key))
    draft.put("cadence","monthly").put("missing_date_policy","last_day")
}

internal fun financeCommand(mode:FinanceEdit,d:JSONObject):JournalCommand {
    if(mode in setOf(FinanceEdit.Foreign,FinanceEdit.Settlement,FinanceEdit.Allocation)) return foreignCommand(mode,d)
    val input=JSONObject()
    fun text(key:String,label:String,max:Int=200,required:Boolean=true):String? {
        val v=d.reviewText(key)
        require(!required||v!=null){"请填写$label。"};require(v==null||v.length<=max){"${label}最多 $max 字。"}
        if(v!=null) input.put(key,v)
        return v
    }
    fun keep(vararg keys:String){for(k in keys)if(!d.isNull(k))input.put(k,d.get(k))}
    fun date(key:String,label:String,required:Boolean=true):LocalDate? {
        val value=text(key,label,10,required)?:return null
        return runCatching{LocalDate.parse(value)}.getOrNull()?:error("${label}请按年-月-日填写。")
    }
    fun quantity(key:String,label:String,required:Boolean=true,cny:Boolean=false,allowZero:Boolean=false):String? {
        val value=d.reviewText(key)
        require(!required||value!=null){"请填写$label。"}
        if(value==null)return null
        val n=value.toBigDecimalOrNull()
        require(n!=null && !value.contains("e",true) && n.signum()>=(if(allowZero) 0 else 1) && n.precision()<=24){"${label}的数值无效。"}
        val stripped=n.stripTrailingZeros()
        require(stripped.scale() <= (if(cny)2 else 6)){"${label}的小数位过多。"}
        val s=if(cny)n.setScale(2,RoundingMode.UNNECESSARY).toPlainString() else stripped.toPlainString()
        input.put(key,s);return s
    }
    fun integer(key:String,label:String,min:Int,max:Int,required:Boolean=true) {
        val s=d.reviewText(key)
        if(s==null&&!required)return
        val n=s?.toIntOrNull();require(n!=null&&n in min..max){"${label}应为 $min 到 $max 的整数。"};input.put(key,n)
    }
    fun original(key:String){d.reviewText("id")?.let{input.put(key,reviewId(it))};keep("expected_revision")}
    when(mode){
        FinanceEdit.Foreign,FinanceEdit.Settlement,FinanceEdit.Allocation -> error("外币操作已单独处理。")
        FinanceEdit.Budget->{
            require(writableBudget(d)) { "只能修改已确认以人民币计价的预算。" }
            val period=YearMonth.parse(d.getString("period"))
            input.put("period",period.toString()).put("currency","CNY")
            quantity("amount","预算金额",cny=true);text("category","分类",80,false)
            if(d.has("id"))keep("expected_revision") else input.put("if_absent",true)
        }
        FinanceEdit.Recurring->{
            require(d.reviewText("currency") in listOf(null,"CNY")){"当前只能编辑人民币周期计划。"}
            original("plan_id");text("title","事项名称");text("category","分类",80,false)
            if(quantity("amount","预计金额",false,cny=true)!=null)input.put("currency","CNY")
            date("next_due_on","下次日期");keep("time_zone","cadence","anchor_on","missing_date_policy","recurrence_rule","state")
            text("local_time","当地时间",8,false); if(d.optString("cadence")=="interval") integer("interval_days","间隔天数",1,366)
            if(d.optString("state")=="ended")date("ended_on","终止日期")
        }
        FinanceEdit.Occurrence->{
            original("occurrence_id");keep("state","linked_record_id","feedback");date("effective_due_on","实际提醒日期")
            if(d.getString("state")=="snoozed"){
                val raw=text("snoozed_until","延至时刻",48)!!
                val t=runCatching{java.time.Instant.parse(raw)}.getOrElse { java.time.LocalDateTime.parse(raw).atZone(ZoneId.of(d.getString("time_zone"))).toInstant() }
                input.put("snoozed_until",t.toString())
            }
        }
        FinanceEdit.Wish->{
            original("intent_id");text("title","心愿名称");keep("state","linked_record_id")
            if(d.getString("state")=="purchased")require(d.reviewText("linked_record_id")!=null){"请选择已发生的消费记录。"}
            val total=quantity("expected_amount","预计金额",false,allowZero=true)
            if(total!=null) {
                val currency=d.reviewText("currency")?.uppercase();require(currency!=null && currency.matches(Regex("[A-Z]{3}"))){"币种应为三位字母。"};input.put("currency",currency)
            } else input.put("expected_amount",JSONObject.NULL).put("currency",JSONObject.NULL)
            date("intended_on","期望日期",false)
        }
        FinanceEdit.Card->{
            original("card_id");text("name","卡名");text("merchant_name","商户",200,false)
            integer("total_units","总次数",1,1_000_000);text("unit_label","单位",8)
            val start=date("started_on","启用日期")!!;val end=date("expires_on","到期日期",false)
            require(end==null||end>=start){"到期日期早于启用日期。"}
            keep("time_zone","state","purchase_record_id");text("note","备注",2000,false)
            if(d.has("id"))input.put("reason","本人更新次卡资料")
        }
        FinanceEdit.Supply->{
            original("cycle_id");text("item_name","耗材名称")
            val start=date("started_on","启用日期")!!;val end=date("ended_on","结束日期",d.optString("state")!="active")
            require(end==null||end>=start){"结束日期早于启用日期。"}
            keep("state","usage_state","time_zone","match_mode","reminder_enabled","purchase_record_id","purchase_item_id")
            d.reviewText("quantity_unit")?.let{ input.put("quantity_unit",it) }
            if(d.reviewText("quantity_unit")=="count")text("quantity_label","单位名",16,false)
            quantity("initial_quantity","初始数量",false);quantity("expected_daily_usage","预计日用量",false)
            quantity("replenish_threshold","补货阈值",false);integer("replenish_lead_days","补货提前天数",0,365,false)
            if(d.optBoolean("reminder_enabled")){
                require(d.optString("usage_state")!="pending"){"开封后才能启用提醒。"}
                require(input.has("replenish_threshold")||input.has("replenish_lead_days")){"请填写补货阈值或提前天数。"}
                if(d.optString("match_mode")=="none")require(input.has("initial_quantity")&&
                    (input.has("replenish_threshold")||input.has("expected_daily_usage"))){"手动提醒需填写初始数量，仅按天数提醒还需预计日用量。"}
            }
            if(d.reviewText("match_mode")!="none")text("match_value","对应名称或食物",200)
            text("note","备注",2000,false)
        }
        FinanceEdit.Redeem,FinanceEdit.Use->{
            original(if(mode==FinanceEdit.Use)"cycle_id" else "card_id")
            date("occurred_on","实际使用日期");text("note","备注",2000,false);keep("use_id","state")
            if(mode==FinanceEdit.Use)quantity("quantity","实际用量") else integer("units","使用次数",1,1_000_000)
            if(d.has("use_id"))input.put("reason","本人更正使用记录")
        }
        FinanceEdit.Spec->{
            keep("purchase_item_id","expected_revision");text("product","同款商品名")
            quantity("pack_count","包装数");quantity("pack_size","每包数量");keep("unit","price_basis")
            val discount=quantity("discount","已知行优惠",false,allowZero=true)
            require(d.optString("price_basis")!="paid"||discount==null||BigDecimal(discount).signum()==0){"实付行价已包含优惠。"}
        }
    }
    return JournalCommand(mode.capability,input)
}
