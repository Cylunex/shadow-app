package com.shadow.app.life

import android.net.Uri
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal val insightTabs=linkedMapOf("body" to "身体指标","activity" to "日常活动","sleep" to "睡眠","diet" to "饮食复盘","labs" to "体检报告")
internal val bodyMetrics=linkedMapOf(
    "weight" to "体重","height" to "身高","bmi" to "BMI","body_fat" to "体脂率","fat_mass" to "脂肪量","lean_mass" to "去脂体重",
    "skeletal_muscle" to "骨骼肌","muscle_mass" to "肌肉量","muscle_rate" to "肌肉率","body_water" to "身体水分量",
    "body_water_rate" to "身体水分率","bone_mass" to "骨量","bone_rate" to "骨量率","visceral_fat" to "内脏脂肪等级",
    "bmr" to "基础代谢","impedance_low" to "低频阻抗","impedance_high" to "高频阻抗","waist" to "腰围","chest" to "胸围",
    "hip" to "臀围","heart_rate" to "心率","blood_pressure_systolic" to "收缩压","blood_pressure_diastolic" to "舒张压",
    "temperature" to "体温","spo2" to "血氧","blood_glucose" to "血糖","lab_value" to "检验指标","fitness_value" to "体能测试")
private val providerMetrics=mapOf("heart_rate_daily_min" to "全天最低心率","heart_rate_daily_max" to "全天最高心率","skin_temperature" to "皮肤温度",
    "skin_temperature_min" to "最低皮肤温度","skin_temperature_max" to "最高皮肤温度","spo2_min" to "最低血氧","spo2_max" to "最高血氧")
internal data class InsightPoint(val day:LocalDate,val value:Double,val text:String,val id:String,val source:String,val time:String?=null,val otherId:String?=null) {
    val instant = time?.let { runCatching { Instant.parse(it) }.getOrNull() }
}
private val measurementOrder = compareBy(InsightPoint::day, InsightPoint::instant)
internal data class InsightSeries(val key:String,val label:String,val unit:String,val points:List<InsightPoint>)
internal data class InsightTrend(val series:List<InsightSeries>,val truncated:Boolean)
internal fun providerMetricKey(key: String, field: String?): String = when {
    key=="heart_rate" && field=="samsung:daily_min"->"heart_rate_daily_min"
    key=="heart_rate" && field=="samsung:daily_max"->"heart_rate_daily_max"
    key=="temperature" && field?.contains("skin_temperature")==true->when { field.contains("min_")->"skin_temperature_min";field.contains("max_")->"skin_temperature_max";else->"skin_temperature" }
    key=="spo2" && field?.contains("min_oxygen")==true->"spo2_min"
    key=="spo2" && field?.contains("max_oxygen")==true->"spo2_max"
    else->key
}
internal fun insightTrend(key:String,raw:JSONObject):InsightTrend {
    require(key in bodyMetrics && raw.getString("metric_key")==key)
    val separateFields = key == "lab_value" || key == "fitness_value"
    val parts=raw.reviewRows("points").groupBy {
        val field=it.reviewText("original_field")
        val variant=providerMetricKey(key, field)
        // Lab and fitness values can describe different analytes or tests even with a matching unit.
        Triple(variant,if(separateFields) field ?: it.getString("id") else null,it.getString("unit"))
    }
    val series=parts.map { (part,rows)->
        val (variant,field,unit)=part
        val label=providerMetrics[variant] ?: bodyMetrics.getValue(key)
        val points=rows.map{r->
            val number=r.getString("value")
            InsightPoint(LocalDate.parse(r.getString("occurred_on")),number.toDouble().also{require(it.isFinite())},number.healthNumberText(key),
                reviewId(r.getString("id")),r.getString("source_kind"),r.reviewText("occurred_at"))
        }.sortedWith(measurementOrder)
        InsightSeries(variant,if(field==null || field==points.singleOrNull()?.id) label else "$label · $field",unit,points)
    }
    return InsightTrend(series,raw.getJSONObject("coverage").getBoolean("truncated"))
}

private val derivedSources=mapOf("fat_mass" to ("weight" to "body_fat"),"lean_mass" to ("weight" to "body_fat"),
    "muscle_rate" to ("muscle_mass" to "weight"),"body_water_rate" to ("body_water" to "weight"))
internal fun deriveTrend(key:String,left:InsightTrend,right:InsightTrend):InsightTrend {
    val mass=key == "fat_mass" || key == "lean_mass"
    val unit=if(mass)"kg" else "%"
    val inputUnit=if(mass)"%" else "kg"
    val leftDays=left.series.filter{it.unit.equals("kg",true)}.flatMap{it.points}.groupBy{it.day}
    val rightDays=right.series.filter{it.unit.equals(inputUnit,true)}.flatMap{it.points}.groupBy{it.day}
    val calculated=leftDays.flatMap { (day,rows)->
        val partners=rightDays[day].orEmpty()
        if (partners.isEmpty()) return@flatMap emptyList()
        // A day alone identifies a pair only when both sides have exactly one reading.
        val single = if (rows.size == 1) partners.singleOrNull() else null
        val counts = if (single == null) rows.groupingBy { it.instant }.eachCount() else emptyMap()
        val byTime = if (single == null) partners.groupBy { it.instant } else emptyMap()
        rows.mapNotNull { a->
            val b = single ?: a.instant?.takeIf { counts[it] == 1 }?.let { byTime[it]?.singleOrNull() }
            if(b==null || a.value<=0 || b.value<=0 || mass && b.value>100)return@mapNotNull null
            val v=when(key){"fat_mass"->a.value*b.value/100;"lean_mass"->a.value*(1-b.value/100);else->a.value/b.value*100}
            val text=v.toString().healthNumberText()
            InsightPoint(day,v,text,a.id,"同日测量推算",a.time,b.id)
        }
    }.sortedWith(measurementOrder)
    return InsightTrend(if(calculated.isEmpty())emptyList() else listOf(InsightSeries(key,bodyMetrics.getValue(key),unit,calculated)),left.truncated || right.truncated)
}
internal fun asleepMinutes(source:JSONObject):Int?{
    val total=source.getInt("total_minutes")
    if(source.reviewText("source_type")!="samsung")return total
    val stages=listOf("light_minutes","deep_minutes","rem_minutes").map {source.reviewText(it)?.toIntOrNull() ?: return null}
    return stages.sum().takeIf{it in 1..total}
}
internal val dietGroups=mapOf("vegetables" to "蔬菜","fruit" to "水果","dairy" to "奶类","soy" to "豆类","whole_grains" to "全谷物")
internal val dietNutrients=linkedMapOf("energy_kcal" to ("能量" to "kcal"),"protein_g" to ("蛋白质" to "g"),"fat_g" to ("脂肪" to "g"),
    "carb_g" to ("碳水化合物" to "g"),"fiber_g" to ("膳食纤维" to "g"),"sodium_mg" to ("钠" to "mg"),"calcium_mg" to ("钙" to "mg"),"iron_mg" to ("铁" to "mg"))
internal fun nutrientSummary(key:String,r:JSONObject):String {
    val (name,unit)=dietNutrients.getValue(key)
    val total=r.reviewText("known_total")?.let{"${it.decimalText()} $unit"} ?: "未记录"
    return "$name  $total · 有值 ${r.getInt("known_items")} 项，含估算 ${r.getInt("estimated_items")} 项"
}
internal data class InsightDay(val date:LocalDate,val data:JSONObject?,val error:String?=null)

internal fun parseInsightWeek(end:LocalDate,raw:JSONObject, period:Int = 7):List<InsightDay>{
    require(period in 1..com.shadow.app.MAX_TREND_DAYS)
    check(raw.optInt("period_days", 7) == period) { "当前服务只返回了部分日期，请更新服务后重试。" }
    require(raw.getString("to")==end.toString())
    val days=(period-1L downTo 0L).map{end.minusDays(it)}
    val results=mutableMapOf<LocalDate,JSONObject>()
    val rows=raw.getJSONArray("days")
    require(rows.length()<=period)
    for(index in 0 until rows.length()){
        val row=rows.getJSONObject(index)
        val day=LocalDate.parse(row.getString("occurred_on"))
        require(day in days.first()..end && day !in results)
        val result=row.getJSONObject("result")
        for(key in listOf("activity","sleep"))require(result.has(key) && (result.isNull(key) || result.optJSONObject(key)!=null))
        results[day]=result
    }
    return days.map{InsightDay(it,results[it])}
}

internal suspend fun readInsightWeek(end:LocalDate,read:suspend (String)->JSONObject,knownEnd:InsightDay?=null):List<InsightDay>{
    try {
        return parseInsightWeek(end,read("/api/health/week?to=$end"))
    }catch(e:LifeHttpFailure){if(e.status!=404)throw e}
    // Servers released before the weekly endpoint only expose day summaries.
    return coroutineScope {
        val gate=kotlinx.coroutines.sync.Semaphore(3)
        (6L downTo 0L).map {offset->async {
            val date=end.minusDays(offset)
            if (knownEnd != null && knownEnd.date == date) return@async knownEnd
            try {
                val raw=gate.withPermit{read("/api/health/daily/$date")}
                require(raw.getString("occurred_on")==date.toString())
                InsightDay(date,raw.getJSONObject("result"))
            }catch(c:kotlinx.coroutines.CancellationException){throw c}
            catch(e:LifeHttpFailure){if(e.status==404) InsightDay(date,null) else throw e}
            catch(e:Exception){InsightDay(date,null,e.message ?: "读取失败")}
        }}.awaitAll()
    }
}

internal class LifeInsightStore(private val app:ShadowApp,private val owner:ProductSession) {
    private suspend fun get(path:String)=readLifeApi(app,owner,path){
        if (path.startsWith("/api/life/diet-review?")) it.readLifeJson(12 * 1024 * 1024) else it.readLifeJson()
    }
    suspend fun trend(key:String,day:LocalDate,days:Int):InsightTrend = withContext(Dispatchers.Default) {
        require(key in bodyMetrics)
        suspend fun trends(keys:List<String>):Map<String,InsightTrend>{
            return readTrendRange(day, days, keys) { range ->
                try { get("/api/health/trends?"+keys.joinToString("&"){"metric_key=$it"}+"&$range").reviewRows("items") }
                catch(e:LifeHttpFailure){if(e.status!=404)throw e;keys.map{k->get("/api/health/trend?metric_key=$k&$range")}}
            }.mapValues { (key, page) -> insightTrend(key, page) }
        }
        val pair=derivedSources[key]
        val all=trends(listOfNotNull(key,pair?.first,pair?.second))
        val direct=all.getValue(key)
        if(direct.series.isNotEmpty() || pair==null)direct else deriveTrend(key,all.getValue(pair.first),all.getValue(pair.second))
    }
    suspend fun daily(end:LocalDate, days:Int): List<InsightDay> {
        val rows = if (days == 7) readInsightWeek(end,::get)
            else parseInsightWeek(end,get("/api/health/week?to=$end&days=$days"),days)
        app.checkLifeAccount(owner)
        return rows
    }
    suspend fun sleep(day:LocalDate,days:Int)=get("/api/health/sleep-insights?to=$day&days=$days").also{require(it.getString("to")==day.toString())}
    suspend fun diet(day:LocalDate,days:Int,zone:ZoneId)=get("/api/life/diet-review?to=$day&days=$days&time_zone=${Uri.encode(zone.id)}").also{
        require(it.getJSONObject("wellness").getJSONObject("current").getString("to")==day.toString() && it.getString("time_zone")==zone.id)
    }
    suspend fun meal(id:String)=get("/api/life/meals/${reviewId(id)}/diet-review").also {require(it.getString("id")==id)}
    suspend fun labs(report:String?,offset:Int)=get("/api/health/lab-results?limit=40&offset=$offset"+(report?.let{"&report_id=${reviewId(it)}"}.orEmpty())).also {
        require(it.reviewRows("items").all{r->report==null || r.getString("report_id")==report})
        require(it.reviewText("next_offset")?.toInt()?.let{n->n>offset}!=false)
    }
}
