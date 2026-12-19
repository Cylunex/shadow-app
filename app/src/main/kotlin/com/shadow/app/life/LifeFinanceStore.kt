package com.shadow.app.life

import android.net.Uri
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import org.json.JSONObject
import java.time.YearMonth
import java.time.ZoneId

internal fun wishlistPath(id:String?,query:String,cursor:String?,scope:String,state:String,today:java.time.LocalDate):String {
    val root = "/api/money/spending-intents"
    if (id!=null) return "$root?id=${reviewId(id)}&limit=1"
    return buildString {
        append("$root?limit=30&scope=${Uri.encode(scope)}&on=$today")
        if (query.isNotBlank()) append("&q=${Uri.encode(query.trim())}")
        if (state.isNotEmpty()) append("&state=${Uri.encode(state)}")
        if (cursor!=null) append("&offset=${cursor.toInt()}")
    }
}

internal data class FinancePage(val rows:List<JSONObject> = emptyList(),val body:JSONObject = JSONObject(),val next:String?=null,
    val nextDay:String?=null,val truncated:Boolean=false,val period:YearMonth?=null)
internal class FinanceStore(private val app:ShadowApp,private val owner:ProductSession){
    private suspend fun get(path:String)=readLifeApi(app,owner,path){it.readLifeJson()}
    suspend fun read(section:LifeFinanceSection,period:YearMonth,zone:ZoneId,id:String?,query:String="",cursor:String?=null,before:String?=null,
                     parent:String?=null,category:String?=null,stats:FinanceStatsOptions=FinanceStatsOptions(), comparableOnly:Boolean=false, exactProduct:Boolean=false, cardView:CardView=CardView.All, supplyView: SupplyView=SupplyView.Open,
                     wishScope:String="all",wishState:String=""):FinancePage {
        id?.let(::reviewId)
        val limit=50
        if(section==LifeFinanceSection.Wishes){
            val data=get(wishlistPath(id,query,cursor,wishScope,wishState,java.time.LocalDate.now(zone)))
            val rows=data.reviewRows("items")
            if(id!=null)check(rows.singleOrNull()?.getString("id")==id){"当前账号已无法查看这项心愿。"}
            return FinancePage(rows,data,next=data.reviewText("next_offset"))
        }
        if(section==LifeFinanceSection.Foreign){
            val request="/api/money/foreign?limit="+(if(id==null)100 else 1)+(id?.let{"&id=$it"}.orEmpty())+
                (query.takeIf { id==null && it in setOf("pending","settled") }?.let{"&settlement_state=$it"}.orEmpty())
            val data=get(request)
            var rows=data.reviewRows("items")
            if(id!=null && rows.isNotEmpty() && rows.singleOrNull()?.getString("id")!=id)
                rows=get("/api/money/foreign?limit=100").reviewRows("items").filter{it.getString("id")==id}
            if(id!=null)check(rows.singleOrNull()?.getString("id")==id){"当前外币流水已不可用。"}
            return FinancePage(rows,data,truncated=id==null && rows.size==100)
        }
        if(section==LifeFinanceSection.Cards) {
            val path=if(id!=null) "/api/money/service-cards?id=$id"+(cursor?.let{"&uses_before_id=${reviewId(it)}"}.orEmpty())
                else "/api/money/service-cards?limit=$limit&query=${Uri.encode(query)}"+cardView.parameter+(cursor?.let{"&after_id=${reviewId(it)}"}.orEmpty())
            val data=get(path);val rows=data.reviewRows("items")
            if(id!=null)check(rows.singleOrNull()?.getString("id")==id){"当前账号已无法读取这张次卡。"}
            return FinancePage(rows,data,if(id==null)data.reviewText("next_after_id") else rows.single().reviewText("next_uses_before_id"))
        }
        if(section==LifeFinanceSection.Prices){
            val batchSize = if (comparableOnly && id == null) 100 else limit
            val path = purchasePricePath(id, query, exactProduct, batchSize)
            var next = cursor
            var nextDay = before
            val visited = mutableSetOf<Pair<String?,String?>>()
            val matches = mutableListOf<JSONObject>()
            while (true) {
                check(visited.add(next to nextDay)) { "比价分页未能继续，请重新读取。" }
                val after = next?.let { "&before_id=${reviewId(it)}&before_on=${java.time.LocalDate.parse(nextDay)}" }.orEmpty()
                val data = get(path + after)
                val rows = data.reviewRows("items")
                if (id != null) check(rows.singleOrNull()?.getString("id") == id) { "原购买行已不可用。" }
                next = data.optJSONObject("next")?.reviewText("before_id")
                nextDay = data.optJSONObject("next")?.reviewText("before_on")
                if (!comparableOnly || id != null) return FinancePage(rows, data, next, nextDay)
                matches += rows.filter { !it.isNull("unit_price") }
                if (matches.size > limit) {
                    val last = matches[limit - 1]
                    return FinancePage(matches.take(limit), data, last.getString("id"), last.getString("occurred_on"))
                }
                val total = data.optJSONObject("coverage")?.optInt("comparable", -1)
                if (next == null || cursor == null && matches.size == total) return FinancePage(matches, data)
            }
        }
        if(section==LifeFinanceSection.Overview)return FinancePage(body=get("/api/money/summary?period=$period"))
        if(section==LifeFinanceSection.Stats){
            val request="/api/life/consumption-stats?from_on=${period.minusMonths(stats.months-1L).atDay(1)}&to_on_exclusive=${period.plusMonths(1).atDay(1)}&time_zone=${Uri.encode(zone.id)}&limit=40"+
                (if(query.isBlank())"" else "&merchant=${Uri.encode(query)}&order_offset=${cursor?.toInt() ?: 0}")+
                (category?.let{"&categories=${Uri.encode(it)}"}.orEmpty())+stats.parameters()
            val data=get(request)
            return FinancePage(body=data,next=data.optJSONObject("order_page")?.reviewText("next_offset"))
        }
        if(section==LifeFinanceSection.Consumables && id==null){
            val data=get(supplyPath(supplyView,query,cursor))
            return FinancePage(data.reviewRows("items"),data,data.reviewText("next_offset"))
        }
        val table=requireNotNull(section.table)
        if(id!=null){
            val exact=try{get("/api/money/planning-records/${section.kind}/$id")}catch(e:IllegalStateException){
                // A server predating the exact route can still open an original in the selected month.
                if(e.message!="这条生活记录已不存在。")throw e
                null
            }
            if(exact!=null){
                check(exact.getString("kind")==section.kind&&exact.getString("id")==id)
                val record=exact.getJSONObject("record")
                check(record.getString("id")==id&&record.getInt("revision")>0)
                return FinancePage(listOf(record),exact,period=YearMonth.parse(exact.getString("period")))
            }
        }
        val data=get("/api/money/planning?period=$period");var rows=data.reviewRows(table)
        if(id!=null)rows=listOf(rows.singleOrNull{it.getString("id")==id}?:error("当前账号在这个月没有这条记录。"))
        if(parent!=null && section==LifeFinanceSection.Occurrences)rows=rows.filter{it.getString("plan_id")==parent}
        return FinancePage(rows,data,truncated=data.optJSONObject("truncated")?.optBoolean(table)==true,period=period)
    }
    suspend fun recurringSuggestions(period: YearMonth) = get("/api/money/recurring-suggestions?period=$period")

    suspend fun actualRecords(query:String,cursor:String?):FinancePage {
        val body=get(LifeCollection.Money.path(query,cursor,expensesOnly=true))
        return FinancePage(body.reviewRows("items").filter{it.reviewText("kind")=="money_entry"&&it.reviewText("entry_type")=="expense"},
            body,next=body.reviewText("next_cursor"))
    }
    suspend fun expenseSource(row:JSONObject):String {
        val id=reviewId(row.getString("id"));val detail=get("/api/life/records/$id?sections=money")
        val entry=detail.getJSONObject("money_entry")
        check(detail.getString("state")=="confirmed" && entry.getString("id")==id && entry.getString("entry_type")=="expense") { "这条支出已不可用。" }
        return reviewId(detail.getString("record_id"))
    }

}

internal fun financeReceipt(mode:FinanceEdit,command:String,d:JSONObject,reply:JSONObject):Pair<String,Int>{
    check(reply.getString("protocol")=="shadow.execution-result" && reply.getString("command_id")==command &&
        reply.getString("capability")==mode.capability && reply.getString("status")=="committed")
    val values=reply.getJSONObject("actual_values")
    if(mode in setOf(FinanceEdit.Foreign,FinanceEdit.Settlement,FinanceEdit.Allocation))return foreignReceipt(mode,d,values,reply.reviewRows("resources"))
    val id=reviewId(values.getString(mode.resultId));val revision=values.getInt("revision")
    val key=if(mode==FinanceEdit.Spec)"purchase_price_spec" else mode.section.kind
    val ref=reply.reviewRows("resources").single {it.getString("type")==key}
    check(revision>0 && ref.getInt("revision")==revision && (mode==FinanceEdit.Spec || ref.getString("id")==id))
    check(d.reviewText("id")?.let{it==id}!=false)
    return id to revision
}
