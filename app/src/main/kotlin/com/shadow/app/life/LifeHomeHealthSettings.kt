package com.shadow.app.life

import com.shadow.app.commitChanges
import com.shadow.life.LocalHandoff
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ScalePreferences
import com.shadow.life.ShadowApp
import com.shadow.life.handoffOwner
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.Period

internal data class HomeHealthRange(val low:Double?,val high:Double?,val unit:String,val basis:String,val highExclusive:Boolean=false){
    init{require(unit.isNotBlank() && unit.length<=40 && (low!=null || high!=null) && listOfNotNull(low,high).all{it.isFinite() && it>=0} && (low==null || high==null || low<=high)){"请填写有效的单位、下限或上限。"}}
    fun json()=JSONObject().put("low",low).put("high",high).put("unit",unit).put("basis",basis).put("exclusive",highExclusive)
    fun description(): String {
        fun label(value: Double) = value.toBigDecimal().round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()
        val bounds = listOfNotNull(low?.let { "≥ " + label(it) },
            high?.let { (if (highExclusive) "< " else "≤ ") + label(it) })
        return "$basis · ${bounds.joinToString("，")} $unit"
    }
    companion object {fun read(o:JSONObject)=HomeHealthRange(o.mealText("low")?.toDouble(),o.mealText("high")?.toDouble(),o.getString("unit"),o.optString("basis","自定参考"),o.optBoolean("exclusive"))}
}
internal val homeMetricUnits=linkedMapOf("weight" to "kg","bmi" to "kg/m²","body_fat" to "%","heart_rate" to "bpm","blood_pressure_systolic" to "mmHg",
    "blood_pressure_diastolic" to "mmHg","spo2" to "%","temperature" to "°C","steps" to "步","active_minutes" to "分钟","active_calories" to "kcal","sleep_minutes" to "分钟")
internal fun homeMetricLabel(key:String):String = bodyMetrics[key] ?: when(key){
    "steps" -> "步数"
    "active_minutes" -> "活跃分钟"
    "sleep_minutes" -> "睡眠时长"
    "active_calories","calories_kcal" -> "活动热量"
    "exercise_minutes" -> "运动时长"
    else -> lifeRecordLabel(key) ?: key
}
internal val homeGoals=setOf("steps","active_minutes","calories_kcal","active_calories","exercise_minutes")
internal class HealthScale(val range: HomeHealthRange, key: String) {
    private val below = when {
        key in homeGoals -> HealthStatus.NotMet
        key == "sleep_minutes" -> HealthStatus.Insufficient
        else -> HealthStatus.Below
    }
    private val within = when {
        key in homeGoals -> HealthStatus.Met
        range.low == null || range.high == null -> HealthStatus.Within
        else -> HealthStatus.Normal
    }
    private val above = when {
        key in homeGoals -> HealthStatus.OverGoal
        key == "sleep_minutes" -> HealthStatus.Excess
        else -> HealthStatus.Above
    }
    fun labels() = listOfNotNull(below.takeIf { range.low != null }, within, above.takeIf { range.high != null })
    fun status(value: Double?, unit: String): HealthStatus? = when {
        value == null || !value.isFinite() || !unit.equals(range.unit, true) -> null
        range.low != null && value < range.low -> below
        range.high != null && (value > range.high || range.highExclusive && value == range.high) -> above
        else -> within
    }
}

internal data class HomeHealthSettings(val hidden:Set<String>,val custom:Map<String,HomeHealthRange>,val weight:HomeHealthRange?=null){
    fun reference(key:String)=custom[key] ?: when(key){
        "bmi"->HomeHealthRange(18.5,24.0,"kg/m²","中国成人 BMI 参考",true)
        "sleep_minutes"->HomeHealthRange(420.0,null,"分钟","18–60 岁成人睡眠参考")
        "weight"->weight
        "active_calories"->custom["calories_kcal"]
        "body_fat_pct"->custom["body_fat"]
        else->null
    }
    // A single generic lab or fitness series can contain different tests with the same unit.
    fun scale(key: String) = if (key == "lab_value" || key == "fitness_value") null
        else reference(key)?.let { HealthScale(it, key) }
    fun status(key:String,value:Double?,unit:String):HealthStatus? = scale(key)?.status(value, unit)
    fun annotation(key:String,value:Double?,unit:String):String? =
        scale(key)?.run { status(value, unit)?.let { it.annotation+" · "+range.basis } }
}

internal class HomeHealthPreferences(private val app:ShadowApp,private val owner:ProductSession){
    private val prefs=app.getSharedPreferences("shadow_life_health_display",0)
    private val id=importHash(handoffOwner(owner).toString().toByteArray())
    private val crypto=QueueCrypto()
    private fun checked(){app.checkLifeAccount(owner)}
    fun read():HomeHealthSettings=synchronized(lock){
        checked()
        val local=prefs.getString(id,null)?.let{JSONObject(crypto.decryptLocal(owner.accountId,owner.subjectId,id,it))}
        val previous=if(local==null)LocalHandoff(app,app.database,app.queue,app.sessions::active).importedFields(owner) else emptyMap()
        val rawRefs=local?.optJSONObject("refs") ?: previous["display/references"]?.let(::JSONObject) ?: JSONObject()
        val references=decodeRanges(rawRefs)
        val hidden=local?.optJSONArray("hidden")?.trainingStrings()?.toSet() ?: previous["display/hidden"].orEmpty().split(',').filter{metric.matches(it)}.toSet()
        val profile=ScalePreferences(app).bodyProfile(owner)
        val meters=profile.heightCm.toDoubleOrNull()?.div(100)?.takeIf{it in 1.0..2.5}
        val age=runCatching{Period.between(LocalDate.parse(profile.birthDate),LocalDate.now()).years}.getOrNull()
        val weight=if(meters!=null && age!=null && age in 18..120)HomeHealthRange(18.5*meters*meters,24*meters*meters,"kg","按已设置身高的成人 BMI 参考",true) else null
        HomeHealthSettings(hidden,references,weight)
    }
    fun update(key:String,before:HomeHealthSettings,visible:Boolean,range:HomeHealthRange?):HomeHealthSettings=synchronized(lock){
        require(metric.matches(key)){"指标编号无效。"}
        val current=read()
        check((key in current.hidden)==(key in before.hidden) && before.custom[key]==current.custom[key]){"另一页面修改了此指标，请重新读取。"}
        val hidden=current.hidden.toMutableSet().apply{if(visible)remove(key) else add(key)}
        val refs=current.custom.toMutableMap().apply{if(range==null)remove(key) else put(key,range)}
        write(hidden,refs)
        HomeHealthSettings(hidden,refs,current.weight)
    }
    fun adopt(group:HandoffGroup):HomeHealthSettings=synchronized(lock){
        val current=read()
        val value=group.values.getValue("value")
        val result=when(group.key.substringBefore('~')){
            "display/hidden" -> current.copy(hidden=value.split(',').filter(String::isNotBlank).onEach{require(metric.matches(it))}.toSet())
            "display/references" -> current.copy(custom=decodeRanges(JSONObject(value)))
            else -> error("交接内容没有这项健康设置。")
        }
        write(result.hidden,result.custom)
        result
    }
    private fun decodeRanges(obj:JSONObject)=obj.keys().asSequence().onEach{require(metric.matches(it))}.associateWith{HomeHealthRange.read(obj.getJSONObject(it))}
    private fun write(hidden:Set<String>,refs:Map<String,HomeHealthRange>){
        val obj=JSONObject().put("hidden",JSONArray(hidden.sorted())).put("refs",JSONObject().apply{refs.forEach{(k,v)->put(k,v.json())}})
        checked()
        val encrypted = crypto.encryptLocal(owner.accountId, owner.subjectId, id, obj.toString())
        check(prefs.commitChanges { putString(id, encrypted) })
    }
    companion object { private val lock=Any();internal val metric=Regex("[a-z][a-z0-9_]{0,99}") }
}
