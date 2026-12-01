package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun domainLabels(row:JSONObject):String = row.getJSONArray("domains").let { a ->
    (0 until a.length()).mapNotNull { reviewDomains[a.getString(it)] }.joinToString("、")
}
internal fun limitations(row:JSONObject):List<String> = row.optJSONArray("limitations")?.let { a->List(a.length(),a::getString) }.orEmpty()
internal fun labValue(row:JSONObject)=listOfNotNull(row.getString("value"),row.reviewText("unit")).joinToString(" ")
internal fun pointTime(row:JSONObject,zone:String):String = Instant.parse(row.getString("at")).atZone(ZoneId.of(zone)).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
internal fun pointSummary(row:JSONObject)=listOfNotNull(row.reviewText("severity")?.let { "程度 $it/10" },row.reviewText("note")).joinToString(" · ")
internal fun outcome(value:String?)=when(value) { "completed"->"已完成"; "not_done"->"本人记录未完成";else->"尚未记录执行结果" }

@Composable internal fun ReviewFacts(row:JSONObject) {
    val metrics=row.getJSONObject("metrics")
    val coverage=row.getJSONObject("coverage")
    for ((domain,title) in reviewDomains) {
        val fact=metrics.optJSONObject(domain) ?: continue
        Text(title,style=MaterialTheme.typography.titleMedium)
        val c=coverage.optJSONObject(domain)
        if (c!=null) Text("覆盖 ${c.getInt("days_recorded")} / ${c.getInt("period_days")} 天 · ${c.getInt("records")} 条")
        when(domain) {
            "money" -> for (totals in fact.reviewRows("totals")) Text("${totals.getString("currency")} 支出 ${totals.getString("gross_expense")} · 退款 ${totals.getString("refund")} · 收入 ${totals.getString("income")}")
            "health" -> Text("${fact.optInt("measurements")} 次测量 · ${fact.optInt("workouts")} 次训练")
            "meals" -> Text("共 ${fact.optInt("records")} 餐")
            "items" -> Text("闲置持有物品 ${fact.optInt("idle_owned")} 件")
            "library" -> Text("收录 ${fact.optInt("captured")} 项 · 阅读活动 ${fact.optInt("reading_activity")} 次")
        }
    }
    limitations(row).forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
}
internal fun wellnessLines(r:JSONObject):List<String> = buildList {
    add("餐食 ${r.getInt("meals")} 餐 · 有记录 ${r.getInt("meal_days")} 天")
    val nutrition=r.getJSONObject("nutrients")
    val fields=mapOf("energy_kcal" to ("能量" to "kcal"),"protein_g" to ("蛋白质" to "g"),"fat_g" to ("脂肪" to "g"),
        "carb_g" to ("碳水" to "g"),"fiber_g" to ("膳食纤维" to "g"),"sodium_mg" to ("钠" to "mg"))
    for ((key,unit) in fields) {
        val n=nutrition.getJSONObject(key); val avg=n.reviewText("average_on_complete_days") ?: continue
        add("${unit.first}日均 $avg ${unit.second} · 完整 ${n.getInt("complete_days")} 天 · 含 ${n.getInt("estimated_items")} 项估算")
    }
    add(r.reviewText("average_weight_kg")?.let {"体重均值 $it kg · ${r.getInt("weight_days")} 天"} ?: "体重缺少记录")
    add(r.reviewText("average_sleep_minutes")?.let {"睡眠日均 $it 分钟 · ${r.getInt("sleep_days")} 天"} ?: "睡眠缺少记录")
    add("训练 ${r.getInt("workout_sessions")} 次"+(r.reviewText("workout_minutes")?.let{" · 已知时长 $it 分钟"} ?: ""))
}

internal fun agendaProject(row:JSONObject):DayRecordTarget? {
    val dest=row.optJSONObject("target") ?: return null
    val parent=dest.reviewText("project_id") ?: return null
    if (row.optString("source_kind")=="project_action" && dest.optString("kind")=="project" && dest.reviewText("id")==parent) {
        return DayRecordTarget("plans","action_completion",row.getString("source_id"),parent).takeIf { it.path!=null }
    }
    return DayRecordTarget("plans","project",parent,null).takeIf{it.path!=null}
}

@Composable internal fun WeekAgenda(store:LifeReviewStore,date:LocalDate,zone:ZoneId,open:(DayRecordTarget)->Unit,occurrence:(String)->Unit) {
    var data by remember(store,date) { mutableStateOf<JSONObject?>(null) }
    var error by remember(store,date) { mutableStateOf<String?>(null) }
    var retries by remember { mutableIntStateOf(0) }
    LaunchedEffect(store,date,retries) {
        error=null
        try { data=store.agenda(date,zone) } catch(cancel:CancellationException){throw cancel}
        catch (e:Exception){ error=e.message ?: "周安排读取失败。" }
    }
    HorizontalDivider()
    Text("本周日程",style=MaterialTheme.typography.titleLarge)
    error?.let { JournalError(it) { retries++ } }
    data?.let {
        if(it.reviewRows("items").isEmpty()) Text("本周没有到期安排。")
        for(row in it.reviewRows("items")) {
            val state=when(row.getString("state")){
                "open","pending"->"待办";"completed","handled"->"已完成";"reminded"->"已提醒";"snoozed"->"已延后"
                "dismissed"->"已忽略";"cancelled"->"已取消";else->"不适用"
            }
            val target=agendaProject(row)
            val kind=row.getJSONObject("target").getString("kind")
            val navigate:(()->Unit)?=if(kind=="money_occurrence") ({occurrence(row.getJSONObject("target").getString("id"))}) else target?.let { dest->{ open(dest) } }
            ReviewRow(row.getString("title"),"${row.getString("due_on")} · $state",navigate)
        }
        if(it.optBoolean("truncated")) Text("本周日程超过 200 条，仅显示前 200 条。")
    }
}

@Composable internal fun WellnessDayEvidence(period:JSONObject,end:LocalDate,meals:(LocalDate)->Unit,open:(DayRecordTarget)->Unit){
    val dates=period.reviewRows("days")
    val labels=dates.associate {row->
        val date=row.getString("date")
        val coverage=listOfNotNull("餐".takeIf{row.getInt("meals")>0},"秤".takeIf{!row.isNull("weight")},
            "眠".takeIf{!row.isNull("sleep")},"练".takeIf{row.getJSONObject("workouts").getInt("sessions")>0}).joinToString("")
        date to listOf(date.takeLast(5),coverage).filter(String::isNotBlank).joinToString(" ")
    }
    if(labels.isEmpty())return
    var picked by androidx.compose.runtime.saveable.rememberSaveable(end.toString()){mutableStateOf(end.toString())}
    val current=dates.firstOrNull{it.getString("date")==picked} ?: dates.last()
    val date=LocalDate.parse(current.getString("date"))
    Text("按日核对",style=MaterialTheme.typography.titleMedium)
    InsightChoices(labels,date.toString()){picked=it}
    val energy=current.getJSONObject("nutrients").getJSONObject("energy_kcal")
    ReviewRow("$date · ${current.getInt("meals")} 餐",nutrientSummary("energy_kcal",energy)){meals(date)}
    current.optJSONObject("weight")?.let{w->ReviewRow("当天体重 ${w.getString("value")} ${w.getString("unit")}","查看原测量"){
        open(DayRecordTarget("health",w.getString("kind"),w.getString("id"),null))}}
    current.optJSONObject("sleep")?.let{sleep->ReviewRow("主睡眠 ${sleep.getInt("minutes")} 分钟","查看这晚的原始记录"){
        open(DayRecordTarget("health","sleep_session",sleep.getString("id"),null))}}
    val training=current.getJSONObject("workouts")
    Text("实际训练 ${training.getInt("sessions")} 次 · "+(training.reviewText("minutes")?.let{"已知 $it 分钟"} ?: "时长未记录"))
}
