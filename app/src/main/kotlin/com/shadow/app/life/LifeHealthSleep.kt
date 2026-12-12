package com.shadow.app.life

import com.shadow.app.localTimestampLabel

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val evidenceKinds=mapOf("meal" to ("餐食" to ("meals" to "meal")),"money_entry" to ("收支" to ("money" to "money_entry")),
    "health_measurement" to ("健康测量" to ("health" to "measurement")),"health_workout_session" to ("训练" to ("health" to "workout_session")),
    "owned_item" to ("物品" to ("items" to "owned_item")),"library_item" to ("生活资料" to ("library" to "library_item")))
internal fun reviewEvidenceTarget(r:JSONObject):DayRecordTarget?{
    val kind=evidenceKinds[r.optString("type")]?.second?:return null
    return DayRecordTarget(kind.first,kind.second,r.getString("id"),null).takeIf{it.path!=null}
}
@Composable internal fun ReviewEvidence(row:JSONObject,open:(DayRecordTarget)->Unit){
    val evidence=row.reviewRows("evidence")
    var count by rememberSaveable(row.getString("id"), row.optInt("revision")){mutableIntStateOf(6)}
    Text("复盘使用的原记录 · ${evidence.size}",style=MaterialTheme.typography.titleMedium)
    localTimestampLabel(row.reviewText("generated_at"), recordZone(row.reviewText("time_zone")))?.let {
        Text("生成于 $it", style = MaterialTheme.typography.bodySmall)
    }
    if(evidence.isEmpty())Text("本次复盘没有可引用的原记录。")
    else DataCaption("下方显示生成时的修订号，点开可查看当前记录。")
    for((index,r) in evidence.take(count).withIndex()){
        val name=evidenceKinds[r.getString("type")]?.first ?: r.getString("type")
        ReviewRow("$name · ${index+1}","生成时引用第 ${r.getInt("revision")} 版",reviewEvidenceTarget(r)?.let{dest->{open(dest)}})
    }
    if(count<evidence.size)TextButton(onClick={count+=20}){Text("再看 ${minOf(20,evidence.size-count)} 条原记录")}
}

private val stages=mapOf("deep" to "深睡","light" to "浅睡","rem" to "快速眼动","awake" to "清醒")
internal fun sleepStageLabels(fact:JSONObject):List<Pair<String,String>>{
    val zone=fact.reviewText("time_zone")?.let{runCatching{ZoneId.of(it)}.getOrNull()}?:return emptyList()
    val fmt=DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone)
    return fact.reviewRows("stage_intervals").mapNotNull { row->
        val name=stages[row.reviewText("stage")]?:return@mapNotNull null
        val start=runCatching{Instant.parse(row.getString("start"))}.getOrNull()?:return@mapNotNull null
        val end=runCatching{Instant.parse(row.getString("end"))}.getOrNull()?:return@mapNotNull null
        if(end<=start)return@mapNotNull null
        name to "${fmt.format(start)} 至 ${fmt.format(end)}"
    }
}
@Composable internal fun LifeHealthSleepFacts(fact:JSONObject){
    val phases=remember(fact){sleepStageLabels(fact)}
    val totals = stages.mapNotNull { (key, label) -> durationLabel(fact.reviewText("${key}_minutes"))?.let { label to it } }
    if(totals.isNotEmpty()||phases.isNotEmpty()||!fact.isNull("provider_sleep_score")){
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("睡眠阶段",style=MaterialTheme.typography.titleMedium)
            if(totals.isNotEmpty())LifeMetricGrid(totals, itemColors = totals.map { sleepBandTone(it.first).ink })
            val recording = remember(fact) { sleepRecording(fact) }
            SleepRecordingChart(recording)
            var n by rememberSaveable(fact.optString("id")){mutableIntStateOf(0)}
            for((phase,range) in phases.take(n))Text("$phase · $range", color = sleepBandTone(phase).ink)
            if(phases.size>n)TextButton(onClick={n+=24}){Text(if(n==0)"展开阶段时段（${phases.size} 段）" else "查看更多阶段")}
        }
    }
}
@Composable internal fun EveningReview(model:LifeReviewModel,page:ReviewPage,open:(DayRecordTarget)->Unit){
    Text("近 14 天 · ${model.zone.id}",style=MaterialTheme.typography.titleMedium)
    for((key,title) in listOf("evening" to "晚间训练日","rest" to "明确休息日")){
        val row=page.info.getJSONObject(key)
        ReviewRow(title,listOfNotNull(durationLabel(row.reviewText("average_minutes"))?.let{"次晨平均睡眠 $it"} ?: "没有次晨睡眠样本",
            "${row.getInt("samples")} 个有效样本","${row.getInt("missing")} 天缺少睡眠").joinToString(" · "))
    }
    for(r in page.rows.asReversed()){
        val group=when(r.getString("group")){"rest"->"明确休息";"evening"->"18:00 后训练";"other"->"其他时段训练";else->"分组未知"}
        ReviewRow(r.getString("date"),listOfNotNull(group,durationLabel(r.reviewText("sleep_minutes"))?.let{"次晨睡眠 $it"}).joinToString(" · ")){model.begin(ReviewEdit.Rest,r)}
        r.reviewText("sleep_id")?.let{id->TextButton(onClick={open(DayRecordTarget("health","sleep_session",id,null))}){Text("查看 ${r.getString("wake_date")} 的睡眠")}}
        for(w in r.reviewRows("workouts"))TextButton(onClick={open(DayRecordTarget("health","workout_session",w.getString("id"),null))}){Text("查看当日训练")}
    }
}
