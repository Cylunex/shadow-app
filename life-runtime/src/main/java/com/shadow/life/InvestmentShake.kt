package com.shadow.life

import android.content.Context
import java.security.MessageDigest
import java.time.LocalDate
import java.time.MonthDay
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

enum class InvestmentScene(val title:String,val pkg:String,val markers:Set<String>) {
    Funds("支付宝基金持有列表","com.eg.android.AlipayGphone", setOf("我的基金","持有基金","基金持有","基金持仓","基金资产","基金持有列表","基金")),
    Watchlist("支付宝自选基金列表","com.eg.android.AlipayGphone", setOf("自选基金","基金自选","我的自选","自选")),
    Trades("同花顺成交列表","com.hexin.plat.android",setOf("当日成交","今日成交","历史成交","成交查询","成交记录","成交明细","成交")),
    Positions("同花顺持仓列表","com.hexin.plat.android",setOf("我的持仓","持仓查询","持仓明细","股票持仓","持仓"))
}

object InvestmentShake {
    private fun key(owner:ProductSession,scene:InvestmentScene)="investment_shake:"+investmentDigest(
        JSONArray(listOf(owner.accountId,owner.apiBase,owner.issuer,owner.environmentId,owner.subjectId,scene.name)).toString())
    fun enabled(context:Context,owner:ProductSession,scene:InvestmentScene):Boolean {
        val app=context.applicationContext as ShadowApp
        return app.activeCaptureSession().sameCaptureOwner(owner) && context.getSharedPreferences("activity_capture",0).getBoolean(key(owner,scene),false)
    }
    fun set(context:Context,owner:ProductSession,scene:InvestmentScene,enabled:Boolean) {
        check((context.applicationContext as ShadowApp).activeCaptureSession().sameCaptureOwner(owner)) { "生活账号已切换。" }
        check(context.getSharedPreferences("activity_capture",0).edit().putBoolean(key(owner,scene),enabled).commit()) { "未能保存摇一摇设置。" }
    }
}

internal fun investmentDigest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}
private val headerNames=mapOf(
    "基金名称" to "名称","基金" to "名称","基金简称" to "名称","证券名称" to "名称","股票名称" to "名称","名称" to "名称",
    "基金代码" to "代码","证券代码" to "代码","股票代码" to "代码","代码" to "代码",
    "持有金额" to "持有金额","持仓金额" to "持有金额","市值" to "市值","参考市值" to "市值",
    "持有收益" to "持有收益","持仓盈亏" to "持仓盈亏","盈亏" to "持仓盈亏","累计收益" to "累计收益",
    "昨日收益" to "昨日收益","日收益" to "日收益","持有收益率" to "持有收益率","收益率" to "收益率",
    "最新净值" to "最新净值","单位净值" to "单位净值","日涨跌幅" to "日涨跌幅","估算涨跌幅" to "估算涨跌幅",
    "近一年涨幅" to "近一年涨幅","近一月涨幅" to "近一月涨幅","净值日期" to "净值日期",
    "持仓数量" to "持仓数量","持仓股数" to "持仓股数","股票余额" to "股票余额","可用余额" to "可用余额",
    "成交时间" to "成交时间","时间" to "成交时间","成交日期" to "成交日期","日期" to "成交日期",
    "买卖方向" to "方向","操作" to "方向","买卖" to "方向","方向" to "方向","业务名称" to "方向",
    "价格" to "成交价","数量" to "成交数量","成交量" to "成交数量","成交价格" to "成交价","成交均价" to "成交均价","成交价" to "成交价","成交数量" to "成交数量","成交股数" to "成交股数",
    "成交金额" to "成交金额","成交额" to "成交金额","成交编号" to "成交编号","合同编号" to "合同编号"
)
private val money=Regex("[+−-]?(?:[¥￥]\\s*)?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?(?:元|万元|万|%)?")
private val quantity = Regex("[+−-]?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?(?:股|份)?")
private val price = Regex("(?:[¥￥]\\s*)?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?(?:元)?")
private val code=Regex("[0-9]{6}(?:\\.(?:SH|SZ|BJ))?")
private val datePattern=Regex("(?:[0-9]{4}[-/.])?[0-9]{1,2}[-/.][0-9]{1,2}")
private val clock=Regex("(?:[01]?[0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?")
private val namePattern=Regex("(?=.*[\\p{L}])[\\p{L}0-9（）()·* +\\-]{1,75}")
private val recordedTradeDirections = setOf(
    "买入", "卖出", "证券买入", "证券卖出", "买", "卖",
    "融资", "融资买入", "融券卖出", "卖券还款", "买券还券",
    "担保品划入", "担保品划出", "担保品转入", "担保品转出", "担保品买入", "担保品卖出",
    "逆回购", "国债逆回购", "债券买入", "债券卖出",
)
private data class Heading(val keys:List<String>,val labels:List<String>,val x:Double)
private val headings = Regex("(?:[（(](?:元|股|份|%)[）)])?$")
private fun header(text:String):String?=headerNames[headings.replace(text.trim(),"")]
private fun acceptable(key:String,text:String):Boolean=when(key){
    "名称"->namePattern.matches(text) && header(text)==null && text !in setOf("合计","总计","小计","总资产","合计市值","总市值","资产总额","全部持仓")
    "代码"->code.matches(text)
    "成交编号","合同编号"->text.matches(Regex("[A-Za-z0-9_-]{1,48}"))
    "方向"->text in recordedTradeDirections
    "成交时间"->clock.matches(text)
    "成交日期","净值日期"->datePattern.matches(text) && runCatching {
        val parts=text.split('-', '/', '.').map(String::toInt)
        if(parts.size==3) LocalDate.of(parts[0],parts[1],parts[2]) else MonthDay.of(parts[0],parts[1])
    }.isSuccess
    "成交数量","成交股数","持仓数量","持仓股数","股票余额","可用余额"->quantity.matches(text)
    "成交价","成交均价","最新净值","单位净值"->price.matches(text)
    else->money.matches(text)
}
private fun matchesScene(scene:InvestmentScene,keys:Set<String>):Boolean {
    if(keys.none{it in setOf("名称","代码")}) return false
    return when(scene){
        InvestmentScene.Funds->"持有金额" in keys || keys.containsAll(setOf("昨日收益","持有收益"))
        InvestmentScene.Watchlist->keys.any{it in setOf("最新净值","单位净值","日涨跌幅","估算涨跌幅","近一年涨幅","近一月涨幅")}
        InvestmentScene.Positions->keys.any{it in setOf("持仓股数","持仓数量","股票余额","市值","持仓盈亏")}
        InvestmentScene.Trades->"方向" in keys && ("成交价" in keys || "成交均价" in keys) && ("成交数量" in keys || "成交股数" in keys)
    }
}

internal data class InvestmentSnapshot(val scene:InvestmentScene,val columns:List<String>,val rows:List<List<String>>,
                                       val todayTrades: Boolean = false) {
    fun json()=JSONObject().put("version",1).put("scene",scene.name).put("columns",JSONArray(columns)).put("rows",JSONArray(rows.map{JSONArray(it)}))
        .apply { if (todayTrades) put("today_trades", true) }
}

private fun fundName(text:String)=namePattern.matches(text) && text !in InvestmentScene.Funds.markers &&
    listOf("指数","股票","债券","混合","联接","货币","基金","ETF","FOF","QDII","中证","沪深","成长").any{text.contains(it,true)}

private fun center(box: OrderTextBox) = box.y + box.height / 2.0

private val hexinDatedTime = Regex("([0-9]{8})\\s+(${clock.pattern})")

private fun compactHexinHistory(boxes: List<OrderTextBox>, headings: List<OrderTextBox>): InvestmentSnapshot? {
    val headerBottom = headings.maxOf { it.bottom }
    val body = boxes.filter { center(it) > headerBottom }
    val columns = body.groupBy { box ->
        headings.indices.minBy { abs(headings[it].x + headings[it].width / 2.0 - box.x - box.width / 2.0) }
    }
    val rows = columns[0].orEmpty().sortedBy(::center).mapNotNull { time ->
        val (compactDate, clock) = hexinDatedTime.matchEntire(time.text.trim())?.destructured ?: return@mapNotNull null
        val date = runCatching { LocalDate.parse(compactDate, java.time.format.DateTimeFormatter.BASIC_ISO_DATE) }
            .getOrNull() ?: return@mapNotNull null
        val tolerance = time.height * 0.4
        fun value(column: Int, field: String, sameRow: (OrderTextBox) -> Boolean): OrderTextBox? =
            columns[column].orEmpty().singleOrNull { sameRow(it) && acceptable(field, it.text.trim()) }
        val name = value(0, "名称") {
            center(it) < center(time) && abs(it.bottom - time.y) <= tolerance
        } ?: return@mapNotNull null
        val direction = value(3, "方向") { abs(center(it) - center(name)) <= tolerance } ?: return@mapNotNull null
        val amount = value(3, "成交金额") { abs(center(it) - center(time)) <= tolerance } ?: return@mapNotNull null
        val price = value(1, "成交价") { center(it) in center(name)..center(time) } ?: return@mapNotNull null
        val quantity = value(2, "成交数量") { abs(center(it) - center(price)) <= tolerance } ?: return@mapNotNull null
        listOf(name.text.trim(), clock, price.text.trim(), quantity.text.trim(), direction.text.trim(),
            amount.text.trim(), date.toString())
    }
    return rows.takeIf { it.isNotEmpty() }?.let {
        InvestmentSnapshot(InvestmentScene.Trades,
            listOf("证券名称", "成交时间", "成交价", "成交量", "买卖方向", "成交额", "成交日期"), it)
    }
}

private fun compactHexinTrades(boxes: List<OrderTextBox>, headerBottom: Int): InvestmentSnapshot? {
    // The stock and time share the left column; direction and amount share the right column.
    val fields = linkedMapOf("stock_name" to "证券名称", "deal_time" to "成交时间", "price" to "成交价",
        "amount" to "成交量", "opt_type" to "买卖方向", "deal_money" to "成交额")
    val prefix = "${InvestmentScene.Trades.pkg}:id/"
    val cells = fields.mapValues { (id, label) ->
        boxes.filter { it.viewId == prefix + id && center(it) > headerBottom && acceptable(requireNotNull(header(label)), it.text.trim()) }
    }
    val names = cells.getValue("stock_name").sortedBy(::center)
    val rows = names.mapIndexedNotNull { index, name ->
        val bottom = minOf(name.y + name.height * 2.2, names.getOrNull(index + 1)?.y?.toDouble() ?: Double.MAX_VALUE)
        val row = fields.keys.map { field ->
            cells.getValue(field).singleOrNull { center(it) >= name.y && center(it) < bottom } ?: return@mapIndexedNotNull null
        }
        val time = row[1]; val priceCell = row[2]; val quantityCell = row[3]; val direction = row[4]; val amount = row[5]
        val tolerance = name.height * 0.5
        if (time.x >= priceCell.x || priceCell.x >= quantityCell.x || quantityCell.x >= direction.x || quantityCell.x >= amount.x ||
            abs(center(direction) - center(name)) > tolerance || abs(center(time) - center(amount)) > tolerance ||
            abs(center(priceCell) - center(quantityCell)) > tolerance || center(priceCell) !in center(name)..center(time) ||
            center(time) - center(name) < tolerance) return@mapIndexedNotNull null
        row.map { it.text.trim() }
    }
    return rows.takeIf { it.isNotEmpty() }?.let { InvestmentSnapshot(InvestmentScene.Trades, fields.values.toList(), it) }
}

/** Keep complete visible rows in screen order, including repeated values. */
internal fun investmentSnapshot(pkg:String,boxes:List<OrderTextBox>):InvestmentSnapshot? {
    val candidates=InvestmentScene.entries.filter { s->s.pkg==pkg && boxes.any { it.text.trim() in s.markers } }
    if(candidates.isEmpty())return null
    val todayTabs = boxes.filter { it.text.trim() in setOf("当日成交", "今日成交") }
    val historyTabs = boxes.filter { it.text.trim() == "历史成交" }
    val historyPage = (historyTabs.isNotEmpty() && todayTabs.isEmpty()) || historyTabs.any { it.selected } || boxes.any {
        it.viewId == "${InvestmentScene.Trades.pkg}:id/qc_start_time"
    }
    val todayTrades = !historyPage && todayTabs.isNotEmpty() && (historyTabs.isEmpty() ||
        (todayTabs.any { it.selected } && historyTabs.none { it.selected }))
    val lines=mutableListOf<MutableList<OrderTextBox>>()
    for(box in boxes.sortedBy(::center)){
        val line=lines.lastOrNull()
        if(line!=null && abs(center(box)-center(line.first())) <= minOf(box.height,line.first().height)*.50)line.add(box)
        else lines.add(mutableListOf(box))
    }
    if (InvestmentScene.Trades in candidates) {
        val compactHeader = lines.firstOrNull { line ->
            line.sortedBy { it.x }.map { header(it.text) } == listOf("成交时间", "成交价", "成交数量", "成交金额")
        }
        if (compactHeader != null) {
            if (historyPage) {
                compactHexinHistory(boxes, compactHeader.sortedBy { it.x })?.let { return it }
            } else {
                // This native list exposes six current-day cells by ID and has no date filter.
                compactHexinTrades(boxes, compactHeader.maxOf { it.bottom })
                    ?.let { return it.copy(todayTrades = todayTabs.isNotEmpty()) }
            }
        }
    }
    fun parse(table:List<Heading>, row:List<OrderTextBox>, level:Int):List<String>? {
        val columns=table.filter { level<it.keys.size }
        val cells=row.sortedBy{it.x}
        if(cells.size!=columns.size || columns.isEmpty())return null
        return cells.zip(columns).map { (cell,column) ->
            val x=cell.x+cell.width*.5
            val value=cell.text.trim()
            if(table.minBy { abs(it.x-x) } != column || !acceptable(column.keys[level],value))return null
            value
        }
    }

    for((index,line) in lines.withIndex()){
        val ordered=line.sortedBy { it.x }
        val columns=ordered.mapNotNull { b->
            val labels=b.text.trim().split(Regex("[/／]")).map(String::trim)
            val keys=labels.mapNotNull(::header)
            if(keys.size==labels.size && keys.size in 1..2) Heading(keys,labels,b.x+b.width*.5) else null
        }
        val keys=columns.flatMap{it.keys}
        if(keys.size<3 || ordered.size!=columns.size || keys.distinct().size!=keys.size)continue
        val fundCards=candidates.contains(InvestmentScene.Funds) && keys.none{it in setOf("名称","代码")} &&
            columns.all { it.keys.size==1 } && "持有金额" in keys && keys.any{it.contains("收益")}
        val scene=if(fundCards) InvestmentScene.Funds else candidates.singleOrNull { matchesScene(it,keys.toSet()) }?:continue
        val stacked=columns.any{it.keys.size>1}
        val labels=columns.map{it.labels.first()} + columns.mapNotNull{it.labels.getOrNull(1)}
        val oldLabels=ordered.map{it.text.trim()}
        val rows=mutableListOf<List<String>>()
        for(i in (index+1) until lines.size){
            val currentLabels=lines[i].sortedBy{it.x}.map{it.text.trim()}
            if(currentLabels!=oldLabels && currentLabels.count{header(it)!=null}>=2)break
            val top=parse(columns,lines[i],0)?:continue
            if(fundCards){
                // Fund cards put the name on its own line above a row of money and return values.
                // Support one shared heading or a fresh set of headings inside each card.
                val previous=lines.getOrNull(i-1)
                val cardHeader=previous?.sortedBy{it.x}?.map{it.text.trim()}==oldLabels
                val prev=if(cardHeader)lines.getOrNull(i-2)?.singleOrNull() else previous?.singleOrNull()
                val name=prev?.text?.trim()?:continue
                if(!fundName(name))continue
                rows+=listOf(name)+top
            } else if(stacked){
                val next=lines.getOrNull(i+1)?.let{parse(columns,it,1)}?:continue
                rows+=top+next
            } else rows+=top
        }
        if(rows.isNotEmpty())return InvestmentSnapshot(scene,(if(fundCards)listOf("基金名称") else emptyList()) +labels,
            rows, scene == InvestmentScene.Trades && todayTrades)
    }
    return null
}

data class InvestmentEvidence(val scene:InvestmentScene,val columns:List<String>,val rows:List<List<String>>,
                              val date:LocalDate, val todayTrades: Boolean = false){
    val fieldNames: List<String> get() = columns.map { requireNotNull(header(it)) }
    companion object {
        fun from(encoded:String,on:String):InvestmentEvidence {
            require(encoded.length<=60_000)
            val obj=JSONObject(encoded);require(obj.getInt("version")==1)
            val scene=InvestmentScene.valueOf(obj.getString("scene"))
            fun strings(a:JSONArray)=List(a.length(),a::getString)
            val columns=strings(obj.getJSONArray("columns"))
            val keys=columns.map{requireNotNull(header(it))}
            require(keys.distinct().size==keys.size && matchesScene(scene,keys.toSet()))
            val rows=obj.getJSONArray("rows").let{a->List(a.length()){strings(a.getJSONArray(it))}}
            require(rows.size in 1..300 && rows.all{it.size==keys.size && it.zip(keys).all{(value,key)->acceptable(key,value)}})
            val todayTrades = scene == InvestmentScene.Trades && obj.optBoolean("today_trades")
            return InvestmentEvidence(scene,columns,rows,LocalDate.parse(on),todayTrades).also{require(it.originalSource().toString().length<=20_000)}
        }
    }
    fun originalSource():JSONObject=InvestmentSnapshot(scene,columns,rows,todayTrades).json().put("package",scene.pkg).put("captured_on",date.toString())
    fun command(owner:ProductSession):Pair<String,JSONObject> {
        val source=originalSource().toString()
        val key=investmentDigest(JSONArray(listOf(owner.apiBase,owner.issuer,owner.environmentId,owner.accountId,owner.subjectId,source)).toString())
        val title="${scene.title} · $date"
        val text=buildString {
            appendLine(title)
            appendLine("本次收存的可见行 · ${rows.size} 条")
            rows.forEachIndexed { index,row->
                appendLine()
                appendLine("第 ${index+1} 条")
                columns.zip(row).forEach{(label,value)->appendLine("$label　$value")}
            }
        }.trimEnd()
        return "cmd_shadow_journal_${key.take(32)}" to JSONObject().put("title",title).put("item_type","note").put("text",text)
            .put("tags",JSONArray(listOf("投资采集",scene.title)))
            .put("source",JSONObject().put("kind","text").put("external_id","shadow_invest_$key")
                .put("captured_on",date.toString()).put("original_text",source))
    }
}
