package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable internal fun FinanceDetail(m:FinanceModel,r:JSONObject,open:(LifeFinanceSection,String?,String?)->Unit,source:(DayRecordTarget)->Unit){
    @Composable fun line(label:String,key:String){r.reviewText(key)?.let{Text("$label $it")}}
    val s=m.section
    when(s){
        LifeFinanceSection.Budgets->{Text("预算月 ${m.period}");Text("已用额按同月同币种的支出原额计算。")}
        LifeFinanceSection.Recurring->{
            line("分类","category");line("起始日","anchor_on");line("当地时刻","local_time");line("时区","time_zone");line("计算规则","recurrence_rule")
            OutlinedButton(onClick={open(LifeFinanceSection.Occurrences,null,r.getString("id"))}){Text("查看这项计划的期次")}
        }
        LifeFinanceSection.Occurrences->{
            OutlinedButton(onClick={open(LifeFinanceSection.Recurring,r.getString("plan_id"),null)}){Text("打开所属周期计划")}
            line("提醒延至","snoozed_until")
        }
        LifeFinanceSection.Wishes->{line("期望日期","intended_on");line("预计金额","expected_amount")}
        LifeFinanceSection.Cards->{line("商户","merchant_name");line("启用日期","started_on");line("有效至","expires_on");line("备注","note")}
        LifeFinanceSection.Consumables->{
            line("启用日期","started_on");line("结束日期","ended_on");line("初始数量","initial_quantity");line("已消耗","consumed_quantity")
            line("估算剩余","estimated_remaining_quantity");line("预计日用量","expected_daily_usage");line("补货阈值","replenish_threshold")
            r.reviewText("match_value")?.let{Text("摄入匹配 $it")};line("备注","note")
        }
        LifeFinanceSection.Prices->{
            line("购买行原名","raw_name");line("行金额","line_amount");line("包装数","pack_count");line("每包数量","pack_size")
            line("规格单位","unit");line("已分摊优惠","discount")
            r.reviewText("unavailable_reason")?.let{Text(when(it){"unallocated_refund"->"退款尚未分摊到商品行";"missing_spec"->"缺少包装规格";"missing_line_amount"->"缺少单行金额";else->"扣减超过行金额"})}
            OutlinedButton(onClick={source(DayRecordTarget("money","purchase",r.getString("record_id"),null))}){Text("查看原始购买记录")}
        }
        else->Unit
    }
    if(s in listOf(LifeFinanceSection.Occurrences,LifeFinanceSection.Wishes)){
        r.reviewText("linked_record_id")?.let{record->OutlinedButton(onClick={source(DayRecordTarget("money","money_entry",record,null))}){Text("查看关联收支")}}
    }
    if(s==LifeFinanceSection.Cards||s==LifeFinanceSection.Consumables){
        r.reviewText("purchase_record_id")?.let{record->OutlinedButton(onClick={source(DayRecordTarget("money","purchase",record,null))}){Text("查看来源购买记录")}}
        val card=s==LifeFinanceSection.Cards
        val mode=if(card)FinanceEdit.Redeem else FinanceEdit.Use
        val manual=card||r.reviewText("match_mode")=="none"&&r.reviewText("usage_state")!="pending"&&r.reviewText("quantity_unit")!=null
        if(r.optString("state")=="active"&&manual)Button(onClick={m.start(mode,r)}){Text(if(card)"登记使用次数" else "登记实际用量")}
        Text("实际使用记录",style=MaterialTheme.typography.titleMedium)
        for(u in r.reviewRows("uses")){
            if(card) TextButton(onClick={source(dayRecordForCard("service_card_use",u.getString("id"),r.getString("id")))}) { Text("打开这次使用记录") }
            val unit=if(card)r.getString("unit_label") else r.reviewText("quantity_label")?:r.reviewText("quantity_unit").orEmpty()
            val info=listOfNotNull(u.reviewText(if(card)"units" else "quantity")?.let{"$it $unit"},u.reviewText("note"),
                if(u.reviewText("state")=="voided")"已撤销" else null).joinToString(" · ")
            ReviewRow(u.getString("occurred_on"),info,if(manual) ({m.start(mode,r,u)}) else null)
        }
        if(r.reviewRows("uses").isEmpty())Text("还没有手工使用记录。")
        if(r.optBoolean("uses_truncated"))Text("显示最近 50 条使用记录，余量仍按全部有效记录计算。")
    }
}

private val financeCategories=linkedMapOf("dish" to "菜品","staple" to "主食","snack" to "零食","beverage" to "饮品","fresh_food" to "生鲜","daily_goods" to "日用品","other" to "其他","unknown" to "未识别")
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FinanceStats(m:FinanceModel,p:FinancePage,source:(DayRecordTarget)->Unit,product:(String)->Unit){
    val settings=m.stats
    @Composable fun select(title:String,choices:Map<String,String>,key:String,update:(String)->Unit){
        Text(title,style=MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){for((value,label) in choices)FilterChip(key==value,{update(value)},label={Text(label)})}
    }
    select("截至所选月份",listOf(1,3,6,12).associate{it.toString() to "$it 个月"},settings.months.toString()){m.stats(settings.copy(months=it.toInt()))}
    select("消费场景",financeScenes,settings.scene){m.stats(settings.copy(scene=it))}
    select("商户排序",merchantRanks,settings.merchants){m.stats(settings.copy(merchants=it))}
    select("商品排序",itemRanks,settings.items){m.stats(settings.copy(items=it))}
    Text("商品类别",style=MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
        FilterChip(selected=m.category==null,onClick={m.search(m.query,null)},label={Text("全部")})
        for((key,label) in financeCategories)FilterChip(selected=m.category==key,onClick={m.search(m.query,key)},label={Text(label)})
    }
    val body=p.body;val coverage=body.getJSONObject("coverage")
    Text("覆盖 ${coverage.getInt("orders")} 笔订单 · ${coverage.getInt("merchant_known")} 笔有商户 · ${coverage.getInt("payment_known")} 笔有金额")
    val orders=body.optJSONObject("order_page")
    if(orders!=null){
        Text("订单明细 · ${orders.getInt("total")} 笔",style=MaterialTheme.typography.titleMedium)
        for(r in orders.reviewRows("items"))ReviewRow(r.getString("title"),listOfNotNull(r.getString("occurred_on"),moneyLine(r,"amount")).joinToString(" · ")){
            source(DayRecordTarget("money","purchase",r.getString("record_id"),null))
        }
    }
    Text("商户排行",style=MaterialTheme.typography.titleLarge)
    for(r in body.reviewRows("merchants")){
        val name=r.getString("canonical_name");val net=r.reviewRows("spend").mapNotNull{t->moneyLine(t,"net")}
        ReviewRow(name,(listOf("${r.getInt("orders")} 笔订单")+net).joinToString(" · ")){m.search(name)}
    }
    Text("商品排行",style=MaterialTheme.typography.titleLarge)
    for(r in body.reviewRows("items")){
        val spend=r.reviewRows("line_spend").mapNotNull{t->moneyLine(t,"amount")}
        ReviewRow(r.getString("canonical_name"),(listOf("${r.getInt("purchased_orders")} 笔购买","${r.getInt("confirmed_consumptions")} 次确认摄入")+spend).joinToString(" · ")){product(r.getString("canonical_name"))}
    }
}
