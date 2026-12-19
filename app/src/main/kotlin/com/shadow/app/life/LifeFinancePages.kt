package com.shadow.app.life

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark
import com.shadow.app.ShadowTone
import com.shadow.app.localTimestampLabel

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowChipRow

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable internal fun FinanceDetail(m:FinanceModel,r:JSONObject,open:(LifeFinanceSection,String?,String?)->Unit,source:(DayRecordTarget)->Unit){
    @Composable fun line(label:String,key:String){r.reviewText(key)?.let {
        val value = when (key) {
            "snoozed_until" -> localTimestampLabel(it, recordZone(r.reviewText("time_zone"))) ?: return@let
            "expected_amount", "initial_quantity", "consumed_quantity", "estimated_remaining_quantity",
            "expected_daily_usage", "replenish_threshold", "line_amount", "pack_count", "pack_size", "discount" -> it.decimalText()
            else -> it
        }
        Text("$label $value")
    }}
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
        LifeFinanceSection.Cards->{line("商户","merchant_name");line("启用日期","started_on");line("有效至","expires_on");line("备注","note")
            CardSchedulePanel(r,m.page?.body?.reviewText("as_of"))
        }
        LifeFinanceSection.Consumables->{
            if(r.optString("usage_state")=="pending" && r.optString("state")=="active"){
                Button(onClick={m.start(FinanceEdit.Supply,r,openToday=true)},enabled=!m.busy){ Text("今天开封启用") }
            }
            supplyPercent(r)?.let{DataCaption(it)}
            supplyDeadline(r)?.let{DataCaption(it)}
            line(if(r.optString("usage_state")=="pending")"登记日期" else "启用日期","started_on");line("结束日期","ended_on");line("初始数量","initial_quantity");line("已消耗","consumed_quantity")
            line("估算剩余","estimated_remaining_quantity");line("预计日用量","expected_daily_usage");line("补货阈值","replenish_threshold")
            r.reviewText("match_value")?.let{Text("摄入匹配 $it")};line("备注","note")
        }
        LifeFinanceSection.Prices->{
            line("购买行原名","raw_name");line("行金额","line_amount");line("包装数","pack_count");line("每包数量","pack_size")
            line("规格单位","unit");line("已分摊优惠","discount")
            priceBasisLabel(r)?.let { DataCaption("计价方式 · $it") }
            OutlinedButton(onClick={source(DayRecordTarget("money","purchase",r.getString("record_id"),null))}){Text("查看原始购买记录")}
        }
        else->Unit
    }
    if(s==LifeFinanceSection.Wishes){
        if(r.reviewText("state")=="planned")Button(onClick={
            m.start(FinanceEdit.Wish,r,markPurchased=true)
        }){ Text("标记已购") }
        r.optJSONObject("expense")?.let { expense ->
            OutlinedButton(onClick={source(DayRecordTarget("money","money_entry",expense.getString("entry_id"),null))}){Text("查看关联支出")}
        }
    }
    if(s==LifeFinanceSection.Occurrences){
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
            val info=listOfNotNull(u.reviewText(if(card)"units" else "quantity")?.let{"${it.decimalText()} $unit"},u.reviewText("note"),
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
    val body = p.body
    val currencies = remember(body) {
        body.reviewRows("monthly").flatMap { it.reviewRows("spend") }
            .plus(body.reviewRows("items").flatMap { it.reviewRows("line_spend") })
            .plus(body.reviewRows("merchants").flatMap { it.reviewRows("spend") })
            .mapNotNull { it.reviewText("currency")?.takeIf { code -> code.matches(Regex("[A-Z]{3}")) } }
            .toSortedSet()
    }
    val preferredCurrency = settings.currency
    @Composable fun select(title:String,choices:Map<String,String>,key:String,update:(String)->Unit){
        Text(title,style=MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){for((value,label) in choices)ShadowFilterChip(key==value,{update(value)},label={Text(label)})}
    }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var report by rememberSaveable { mutableStateOf("merchants") }
    OutlinedButton(onClick = { showFilters = !showFilters }) { Text(if (showFilters) "收起统计条件" else "统计条件") }
    if (showFilters) {
    select("截至所选月份",listOf(1,3,6,12).associate{it.toString() to "$it 个月"},settings.months.toString()){m.stats(settings.copy(months=it.toInt()))}
    select("消费场景",financeScenes,settings.scene){m.stats(settings.copy(scene=it))}
    select("商户排序",merchantRanks,settings.merchants){m.stats(settings.copy(merchants=it, currency=preferredCurrency))}
    select("商品排序",itemRanks,settings.items){m.stats(settings.copy(items=it, currency=preferredCurrency))}
    Text("商品类别",style=MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
        ShadowFilterChip(selected=m.category==null,onClick={m.search(m.query,null)},label={Text("全部")})
        for((key,label) in financeCategories)ShadowFilterChip(selected=m.category==key,onClick={m.search(m.query,key)},label={Text(label)})
    }
    }
    val coverage = body.getJSONObject("coverage")
    val from = m.period.minusMonths(settings.months - 1L)
    ValuePanel(if (from == m.period) "$from · 消费覆盖" else "$from 至 ${m.period} · 消费覆盖",
        "${coverage.getInt("orders")} 笔订单") {
        ValueFacts(listOf("有商户" to "${coverage.getInt("merchant_known")} 笔") + if (coverage.optBoolean("money_authorized",true))
            listOf("有金额" to "${coverage.getInt("payment_known")} 笔") else emptyList()) {
            if (it == "有商户") ShadowTone.Purple.ink else Mark.Money.ink
        }
    }
    if(coverage.optBoolean("money_authorized")){
        val currency=settings.currency
        val totals=spendingTotals(body,currency)
        if(totals!=null){
            Text("区间净额 ${totals.net} $currency",style=MaterialTheme.typography.titleMedium)
            DataCaption("毛支出 ${totals.gross} · 退款 ${totals.refund} $currency")
        }else if(currencies.isNotEmpty()) DataCaption("当前范围没有 $currency 金额，请切换统计币种。")
        if ((currencies.size > 1 || currencies.any { it != currency })) {
            ShadowChipRow {
                for (code in (currencies + currency).sorted()) {
                    ShadowFilterChip(code == currency, { if (code != currency && !m.busy) m.stats(settings.copy(currency = code)) },
                        enabled = !m.busy, label = { Text(code) })
                }
            }
        }
    }
    val orders=body.optJSONObject("order_page")
    if(orders!=null){
        Text("订单明细 · ${orders.getInt("total")} 笔",style=MaterialTheme.typography.titleMedium)
        for(r in orders.reviewRows("items"))ReviewRow(r.getString("title"),listOfNotNull(r.getString("occurred_on"),moneyLine(r,"amount")).joinToString(" · ")){
            source(DayRecordTarget("money","purchase",r.getString("record_id"),null))
        }
    }
    val reports = linkedMapOf("merchants" to "商户排行", "items" to "商品排行")
    if (body.has("time_distribution")) reports["time_distribution"] = "时段"
    if (body.has("monthly")) reports["monthly"] = "月份"
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((key,label) in reports) ShadowFilterChip(selected = report == key,onClick = { report = key },label = { Text(label) })
    }
    val scope = listOfNotNull(financeScenes[settings.scene].takeIf { settings.scene.isNotEmpty() }, m.category?.let(financeCategories::get), m.query.takeIf(String::isNotBlank))
    val rows = body.reviewRows(report)
    if (rows.isEmpty()) ShadowEmptyState(Mark.Money, "当前条件下暂无统计。")
    val applied = body.optJSONObject("applied_filters")
    val merchantRank = applied?.reviewText("merchant_rank_by") ?: settings.merchants
    val itemRank = applied?.reviewText("item_rank_by") ?: settings.items
    val counts = when (report) {
        "merchants" -> if (merchantRank == "orders") "orders" else null
        "items" -> itemRank.takeIf { it == "purchased_orders" || it == "confirmed_consumptions" }
        else -> "orders"
    }
    val currency = applied?.reviewText("currency") ?: settings.currency
    val ordering = when (report) { "merchants" -> merchantRanks[merchantRank]; "items" -> itemRanks[itemRank]; else -> null }
    val orderLabel = ordering?.let { if (counts == null) "按 $currency $it 排序" else "按${it}排序" }
    if (orderLabel != null || scope.isNotEmpty()) Text((scope + listOfNotNull(orderLabel)).joinToString(" · "),
        style = MaterialTheme.typography.labelLarge)
    val moneyKey = if (report == "items") "amount" else if (merchantRank == "gross_spend") "gross" else "net"
    val moneyTable = if (report == "items") "line_spend" else "spend"
    val bucketNames = mapOf("morning" to "早晨", "lunch" to "午间", "afternoon" to "下午", "dinner" to "晚间", "late_night" to "深夜", "unknown" to "时段未知")
    val values = rows.map { row -> if (counts != null) row.reviewText(counts)?.toBigDecimalOrNull()
        else row.reviewRows(moneyTable).find { it.reviewText("currency") == currency }?.reviewText(moneyKey)?.toBigDecimalOrNull() }
    val maximum = values.filterNotNull().maxOrNull()
    for ((index,row) in rows.withIndex()) {
        val title = when (report) {
            "monthly" -> row.getString("month")
            "time_distribution" -> bucketNames[row.getString("bucket")] ?: row.getString("bucket")
            else -> row.getString("canonical_name")
        }
        val value = if (counts == null) values[index]?.let { lifeMoneyText(it.toPlainString(), currency) } ?: "无 $currency 金额"
            else row.getString(counts) + if (counts == "confirmed_consumptions") " 次确认摄入" else " 笔订单"
        val measurements = buildList {
            if (report == "items") {
                if (counts != "purchased_orders") add("购买订单" to "${row.getInt("purchased_orders")} 笔")
                if (counts != "confirmed_consumptions") add("确认摄入" to "${row.getInt("confirmed_consumptions")} 次")
                row.reviewRows("line_spend").forEach { entry ->
                    moneyLine(entry, "amount")?.let { amount -> add("商品金额" to amount) }
                }
            } else {
                if (counts != "orders") add("订单" to "${row.getInt("orders")} 笔")
                row.reviewText("confirmed_meals")?.let { add("确认餐食" to "$it 餐") }
                row.reviewRows("spend").forEach { entry ->
                    if (counts == null && entry.reviewText("currency") == currency && moneyKey == "net") return@forEach
                    moneyLine(entry, "net")?.let { amount -> add("净支出" to amount) }
                }
            }
        }
        val open: (() -> Unit)? = when(report) { "merchants" -> ({ m.search(title) }); "items" -> ({ product(title) }); else -> null }
        val tone = when (counts) {
            null -> ShadowTone.Gold
            "confirmed_consumptions" -> ShadowTone.Orange
            else -> ShadowTone.Blue
        }
        ValueEntry(title, value, fraction = valueFraction(values[index], maximum), measurements = measurements, tone = tone, open = open)
    }
}
