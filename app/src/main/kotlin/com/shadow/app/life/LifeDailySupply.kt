package com.shadow.app.life

import android.net.Uri
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.YearMonth
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

internal enum class SupplyView(val label:String,val query:String){
    Open("未结束","&state=active"), Low("建议补货 / 已耗尽","&balance_status=replenish"),
    Pending("待开封","&state=active&usage_state=pending"), Using("使用中","&state=active&usage_state=in_use"), All("全部","")
}

internal fun supplyPath(view:SupplyView,query:String,cursor:String?) =
    "/api/money/use-cycles?limit=30"+view.query+
        (if(query.isBlank())"" else "&q=${Uri.encode(query.trim())}")+
        (cursor?.let{"&offset=${it.toInt()}"} ?: "")

internal fun supplyPercent(row:JSONObject):String?{
    val initial=row.reviewText("initial_quantity")?.toBigDecimalOrNull()?.takeIf{it.signum()>0} ?: return null
    val left=row.reviewText("remaining_quantity")?.toBigDecimalOrNull() ?: return null
    val percent=left.multiply(BigDecimal(100)).divide(initial,0,RoundingMode.DOWN)
    return if(left.signum()>0 && percent.signum()==0)"剩余 < 1%" else "剩余约 ${percent.min(BigDecimal(100))}%"
}

internal fun supplyOpeningDraft(row:JSONObject, now:Instant=Instant.now()):JSONObject? {
    if(row.optString("usage_state")!="pending" || row.optString("state")!="active")return null
    val zone=ZoneId.of(row.getString("time_zone"))
    val today=now.atZone(zone).toLocalDate()
    return financeDraft(FinanceEdit.Supply,YearMonth.from(today),today,zone,row)
        .put("usage_state","in_use").put("started_on",today.toString())
}

internal fun supplyDeadline(row:JSONObject):String?{
    if(row.optString("state")!="active")return null
    val due=row.reviewText("projected_depletion_on")?.let(LocalDate::parse) ?: return null
    val today=LocalDate.now(row.reviewText("time_zone")?.let(ZoneId::of) ?: ZoneId.systemDefault())
    val days=due.toEpochDay()-today.toEpochDay()
    return when{
        days<0 -> "已过预计耗尽日 ${-days} 天"
        days==0L -> "预计今天耗尽"
        else -> "预计 $days 天后耗尽 · $due"
    }
}

internal data class SpendingTotals(val gross:String,val refund:String,val net:String)
internal fun spendingTotals(body:JSONObject,code:String):SpendingTotals?{
    if(body.optJSONObject("coverage")?.optBoolean("money_authorized")!=true)return null
    val rows=body.reviewRows("monthly").flatMap{it.reviewRows("spend")}.filter{it.optString("currency")==code}
    if(rows.isEmpty())return null
    fun sum(key:String)=rows.sumOf{it.getString(key).toBigDecimal()}.stripTrailingZeros().toPlainString()
    return SpendingTotals(sum("gross"),sum("refund"),sum("net"))
}
