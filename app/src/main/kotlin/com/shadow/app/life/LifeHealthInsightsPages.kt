package com.shadow.app.life

import com.shadow.app.localTimestampLabel

import com.shadow.app.shortDay

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowCard
import com.shadow.app.TrendRangePicker
import com.shadow.app.ShadowFilterChip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import com.shadow.app.Mark
import com.shadow.app.ShadowTone
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

private fun JSONObject.labels(key:String):String=optJSONArray(key)?.let {arr->
    (0 until arr.length()).joinToString("、"){i-> val k=arr.getString(i);dietGroups[k] ?: k }
}.orEmpty()

private fun sleepDurationReading(record: JSONObject) =
    durationLabel(asleepMinutes(record)?.toString())?.let { "入睡时长" to it }
        ?: durationLabel(record.reviewText("total_minutes"))?.let { "记录时段" to it }

@Composable internal fun InsightDaily(store:LifeInsightStore,day:LocalDate,setEnd:(LocalDate)->Unit,sleep:Boolean,record:(String,String)->Unit,training:(LocalDate)->Unit,recovery:(LocalDate)->Unit,revision:Int=0,settings:HomeHealthSettings?=null){
    var metric by rememberSaveable{mutableStateOf("steps")}
    var sleepMetric by rememberSaveable { mutableStateOf("total") }
    val (days, pickRange) = rememberTrendDays(day, if (sleep) 30 else 7, setEnd)
    val period = "${day.minusDays(days - 1L)} 至 $day"
    var detailDate by rememberSaveable(day, days) { mutableStateOf(day.toString()) }
    val detailDay = LocalDate.parse(detailDate)
    var retry by remember{mutableIntStateOf(0)}
    var detailRetry by remember(detailDay) { mutableIntStateOf(0) }
    val stats=linkedMapOf("steps" to "步数","active_minutes" to "活动分钟","calories_kcal" to "活动千卡")
    LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=20.dp)){
        if (!sleep) item { InsightChoices(stats, metric) { metric = it } }
        item { TrendRangePicker(day, days, Modifier.padding(horizontal = 20.dp), onPick = pickRange) }
        if (sleep) item {
            ShadowCard(Modifier.padding(horizontal = 20.dp), padding = 16.dp) {
                LifeSectionTitle("睡眠概览")
                InsightRead(day to days, { store.sleep(day, days) }, revision) { v ->
                    val summary = listOfNotNull(durationLabel(v.reviewText("average_minutes"))?.let { "平均主睡眠" to it }) +
                        v.readings(Triple("at_least_seven_hours","满七小时","晚"),
                        Triple("average_efficiency_percent","平均睡眠效率","%"),Triple("efficiency_nights","有效效率记录","晚"),
                        Triple("deep_percent","深睡占比","%"),Triple("rem_percent","快速眼动占比","%"),Triple("average_bedtime","平均入睡",""),
                        Triple("bedtime_variation_minutes","入睡时间波动","分钟"))
                    DataCaption("共 ${v.getInt("nights")} 晚")
                    LifeMetricGrid(summary, itemColors = summary.map { (label, _) ->
                        when (label) {
                            "快速眼动占比" -> sleepBandTone("REM").ink
                            "深睡占比" -> sleepBandTone("深睡").ink
                            else -> null
                        }
                    })
                }
            }
        }
        item{InsightRead(day to days,{store.daily(day,days)},revision + retry){week->
            val hasTotals = sleep && week.any { it.data?.optJSONObject("sleep")?.reviewText("total_day_minutes") != null }
            val totalSleep = hasTotals && sleepMetric == "total"
            val points=week.mapNotNull{r->
                val v=when {
                    totalSleep -> r.data?.optJSONObject("sleep")?.reviewText("total_day_minutes")
                    sleep -> r.data?.optJSONObject("sleep")?.let(::asleepMinutes)?.toString()
                    else -> r.data?.optJSONObject("activity")?.reviewText(metric)
                }
                v?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { r.date to it }
            }
            ShadowCard(Modifier.padding(horizontal = 20.dp), padding = 16.dp) {
                LifeSectionTitle("$period · ${if (totalSleep) "总睡眠分钟" else if (sleep) "主睡眠分钟" else stats[metric]}")
                if (hasTotals) InsightChoices(mapOf("total" to "含小睡", "main" to "仅主睡眠"), sleepMetric, 0.dp) { sleepMetric = it }
                val ink = when {
                    sleep -> ShadowTone.Purple.ink
                    metric == "calories_kcal" -> ShadowTone.Pink.ink
                    metric == "active_minutes" -> ShadowTone.Blue.ink
                    else -> ShadowTone.Cyan.ink
                }
                if (points.isEmpty()) DataCaption("${period}暂无该指标的可显示数据。")
                else {
                    DataCaption("${points.size} 天有记录")
                    val unit = if (sleep || metric == "active_minutes") "分钟" else if (metric == "calories_kcal") "kcal" else "步"
                    // Daily references do not apply to a single main sleep or nap.
                    val key = if (totalSleep) "sleep_minutes" else if (metric == "calories_kcal") "active_calories" else metric
                    val references = settings.takeUnless { sleep && !totalSleep }
                    InsightChart(points, daily = true, ink = ink, selected = detailDay, dateRange = day.minusDays(days - 1L)..day,
                        valueUnit = unit, settings = references, metric = key, inspectedActions = { index ->
                            val picked = points[index].first
                            if (picked != detailDay) TextButton(onClick = { detailDate = picked.toString() }) {
                                Text("查看 $picked 明细")
                            }
                        })
                    references?.reference(key)?.takeIf { it.unit.equals(unit, true) }?.let { DataCaption(it.description()) }
                    if (points.size < week.size) DataCaption("未记录的日期留白")
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                if (detailDay != day) TextButton(onClick = { detailDate = day.toString() }) { Text("返回 $day 明细") }
                val showDetails: @Composable (List<InsightDay>) -> Unit = { records ->
                    for(r in records.filter { it.date == detailDay }) {
                        HorizontalDivider(Modifier.padding(vertical=8.dp))
                        Text(r.date.toString(),style=MaterialTheme.typography.titleMedium)
                        if(r.error!=null){Text(r.error);TextButton(onClick={ if (detailDay == day) retry++ else detailRetry++ }){Text("重新读取")};continue}
                        val data=r.data
                        if(sleep){
                            val main=data?.optJSONObject("sleep")
                            if(main==null){Text("没有主睡眠记录");continue}
                            val window=main.optJSONObject("window")
                            val zone = recordZone(window?.reviewText("time_zone"))
                            fun time(field: String) = localTimestampLabel(window?.reviewText(field), zone)
                            val details = listOf(
                                "deep_minutes" to "深睡", "rem_minutes" to "快速眼动", "light_minutes" to "浅睡",
                                "awake_minutes" to "清醒", "total_day_minutes" to "当日记录含小睡",
                            ).mapNotNull { (field, label) -> durationLabel(main.reviewText(field))?.let { label to it } }
                            val asleep = sleepDurationReading(main)
                            val interval = listOfNotNull(time("started_at"), time("ended_at")).joinToString(" 至 ")
                            val totalStatus = settings?.status("sleep_minutes", main.reviewText("total_day_minutes")?.toDoubleOrNull(), "分钟")
                            val readings = listOfNotNull(asleep) + details
                            val colors = readings.map { (label, _) -> when (label) {
                                "当日记录含小睡" -> totalStatus?.ink
                                "深睡", "浅睡", "清醒" -> sleepBandTone(label).ink
                                "快速眼动" -> sleepBandTone("REM").ink
                                else -> null
                            } }
                            InsightFactCard("主睡眠", interval, readings.map { (label, value) ->
                                if (label == "当日记录含小睡" && totalStatus != null) "$label · ${totalStatus.label}" to value else label to value
                            }, colors) { record("sleep_session", main.getString("id")) }
                            for (nap in main.reviewRows("naps")) {
                                InsightFactCard("小睡", syncLabel(nap.getString("source_type")),
                                    listOfNotNull(sleepDurationReading(nap))) { record("sleep_session", nap.getString("id")) }
                            }
                        }else{
                            val activity=data?.optJSONObject("activity")
                            val summary = activityReadings(activity, settings)
                            if (summary.isEmpty()) Text("没有活动汇总") else LifeMetricGrid(summary.map(ActivityReading::metric),
                                itemColors = summary.map { it.status?.ink })
                            activity?.optJSONObject("steps_reconciliation")?.reviewText("selected_origin")?.let {
                                Text("步数来源 · ${syncLabel(it)}")
                            }
                            activity?.reviewText("calories_source")?.let{Text("能量来源 "+mapOf("device_summary" to "设备汇总","workout_sum" to "训练合计","equal" to "设备与训练合计一致").getOrDefault(it,it))}
                            data?.optJSONObject("sleep")?.let { main ->
                                InsightFactCard("主睡眠", "按醒来日",
                                    listOfNotNull(sleepDurationReading(main))) { record("sleep_session", main.getString("id")) }
                            }
                            val weights = data?.reviewRows("facts").orEmpty().filter { it.reviewText("key") == "weight" }
                            for ((index, measure) in weights.withIndex()) {
                                val reading = measure.healthReadingText(settings).orEmpty()
                                val status = settings?.status("weight", measure.reviewText("value")?.toDoubleOrNull(), measure.reviewText("unit").orEmpty())
                                InsightFactCard("体重", if (weights.size > 1) "当天第 ${index + 1} 条记录" else "",
                                    listOf((status?.label ?: "读数") to reading), listOf(status?.ink)) { record(measure.getString("kind"), measure.getString("id")) }
                            }
                            for (workout in data?.reviewRows("workouts").orEmpty()) {
                                InsightFactCard(trainingType(workout.getString("session_type")), "",
                                    workout.readings(Triple("duration_minutes","用时","分钟"), Triple("distance_km","距离","km"),
                                        Triple("calories_kcal","消耗","kcal"))) {
                                    record("workout_session", workout.getString("id"))
                                }
                            }
                        }
                    }
                }
                if (detailDay == day) showDetails(week)
                else InsightRead(detailDay, { store.daily(detailDay, 7) }, revision + detailRetry, showDetails)
            }
        }}
        item {
            TextButton(modifier = Modifier.padding(start = 12.dp), onClick = { (if (sleep) recovery else training)(detailDay) }) {
                Text(if (sleep) "晨起恢复记录" else "训练计划与组次")
                Text(" · $detailDay")
            }
        }
    }
}

@Composable private fun InsightFactCard(title: String, caption: String, fields: List<Pair<String, String>>,
    colors: List<Color?> = emptyList(), open: () -> Unit) {
    ShadowCard(Modifier.padding(top = 8.dp), onClick = open, padding = 0.dp) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (caption.isNotBlank()) DataCaption(caption)
            LifeMetricGrid(fields, itemColors = colors)
        }
    }
}

@Composable internal fun MealNutritionRead(meal:JSONObject){
    val foods = meal.reviewRows("items")
    LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=12.dp)){
        item{
            Text("${meal.getString("date")} · ${mealLabels[meal.getString("type")] ?: "餐食"}",style=MaterialTheme.typography.titleLarge)
            Text("餐食第 ${meal.getInt("revision")} 版 · 实吃 ${meal.getInt("consumed_items")} 项")
            meal.reviewText("known_staple_grams")?.let{Text("已知主食 ${it.decimalText()} g · ${meal.getInt("staples_with_grams")}/${meal.getInt("staples")} 项有份量")}
        }
        val totals = meal.reviewRows("totals")
        if (totals.isNotEmpty()) item { ShadowCard(padding = 14.dp) {
            Text("全餐营养", style = MaterialTheme.typography.titleMedium)
            totals.forEachIndexed { index, row -> NutrientReading(row.getString("nutrient"), row, index < totals.lastIndex) }
        } }
        if (foods.isNotEmpty()) item { Text("各项食物 · ${foods.size}", style = MaterialTheme.typography.titleMedium) }
        items(foods){r-> ShadowCard(padding = 14.dp) {
            Text(r.getString("name"),style=MaterialTheme.typography.titleMedium)
            val portion=listOfNotNull(r.reviewText("quantity")?.let{"${it.decimalText()} ${r.reviewText("unit").orEmpty()}"},r.reviewText("grams")?.let{"${it.decimalText()} g"},
                r.reviewText("consumed_fraction")?.toDoubleOrNull()?.let{"吃了 ${insightNumber(it*100)}%"},r.labels("groups").ifBlank{null},
                if(r.getBoolean("staple"))"主食" else null)
            if(portion.isNotEmpty())Text(portion.joinToString(" · "))
            val basis = when (r.reviewText("weight_basis")) { "measured_net" -> "净重实称"; "payment_derived" -> "由付款折算"; else -> null }
            val evidence = listOfNotNull(if(r.getBoolean("estimated"))"含估算" else null, basis,
                r.reviewText("basis"),r.reviewText("merchant"),r.reviewText("stall")).joinToString(" · ")
            if (evidence.isNotBlank()) DataCaption(evidence)
            val data=r.getJSONObject("nutrients")
            val readings = dietNutrients.mapNotNull { (k, info) -> data.reviewText(k)?.let { info.first to "${it.decimalText()} ${info.second}" } }
            LifeMetricGrid(readings, itemColors = readings.map { nutrientInk(it.first) })
        } }
    }
}
@Composable internal fun DietPeriodRead(store:LifeInsightStore,day:LocalDate,setEnd:(LocalDate)->Unit,zone:ZoneId,diary:@Composable (DietDiaryBase,()->Unit)->Unit,revision:Int=0,settings:HomeHealthSettings?=null,meal:(String)->Unit){
    val (days, pickRange) = rememberTrendDays(day, 7, setEnd)
    var refresh by remember {mutableIntStateOf(0)}
    TrendRangePicker(day, days, Modifier.padding(horizontal = 20.dp), includeDay = true, onPick = pickRange)
    InsightRead(Triple(day,days,zone),{store.diet(day,days,zone)},revision + refresh){r->
        val wellness=r.getJSONObject("wellness")
        val curr=wellness.getJSONObject("current");val nutrients=curr.getJSONObject("nutrients")
        val weight=r.optJSONObject("weight")
        LazyColumn(verticalArrangement=Arrangement.spacedBy(9.dp),contentPadding=PaddingValues(start=20.dp, end=20.dp, bottom=18.dp)){
            item {
                ShadowCard(padding = 14.dp) {
                    val from = curr.getString("from")
                    val to = curr.getString("to")
                    Text("${shortDay(from) ?: from} 至 ${shortDay(to) ?: to}", style = MaterialTheme.typography.titleMedium)
                    LifeMetricGrid(listOf("餐食记录" to "${curr.getInt("meals")} 餐", "本人确认记全" to "${r.getInt("recorded_complete_days")} 天",
                        "热量可比" to "${r.getInt("complete_energy_days")} 天"))
                }
            }
            item { diary(DietDiaryBase.read(day,zone,r)){refresh++} }
            val mainNutrients = dietNutrients.keys.mapNotNull { key -> nutrients.optJSONObject(key)?.let { key to it } }
            val traceNutrients = r.reviewRows("micronutrients")
            if (mainNutrients.isNotEmpty()) item {
                ShadowCard(padding = 14.dp) {
                    Text("营养摄入", style = MaterialTheme.typography.titleMedium)
                    mainNutrients.forEachIndexed { index, (key, entry) -> NutrientReading(key, entry, index < mainNutrients.lastIndex) }
                }
            }
            if (traceNutrients.isNotEmpty()) item {
                ShadowCard(padding = 14.dp) {
                    Text("微量营养素", style = MaterialTheme.typography.titleMedium)
                    traceNutrients.forEachIndexed { index, entry -> NutrientReading(entry.getString("nutrient"), entry, index < traceNutrients.lastIndex) }
                }
            }
            val foodGroups = r.reviewRows("food_groups")
            if (foodGroups.isNotEmpty()) item {
                ShadowCard(padding = 14.dp) {
                    Text("食物组", style = MaterialTheme.typography.titleMedium)
                    foodGroups.forEach { group ->
                        val key = group.getString("group")
                        Text(dietGroups[key] ?: key, style = MaterialTheme.typography.titleSmall)
                        LifeMetricGrid(group.readings(Triple("days", "有记录天数", "天"), Triple("lunches", "覆盖午餐", "顿")))
                    }
                }
            }
            r.optJSONObject("next_meal")?.let{n->item{Text(n.getString("text"));n.optJSONObject("meal")?.let{x->TextButton(onClick={meal(x.getString("id"))}){Text("查看参考午餐")}}}}
            items(r.reviewRows("lunches").asReversed()) { lunch ->
                InsightFactCard("${lunch.getString("date")} 午餐", lunch.labels("staples"), lunch.readings(
                    Triple("energy_kcal", "已知能量", "kcal"), Triple("known_staple_grams", "主食份量", "g"),
                    Triple("estimated_items", "估算条目", "项"),
                )) { meal(lunch.getString("id")) }
            }
            val targets = r.reviewRows("health_targets")
            if (targets.isNotEmpty()) item {
                Text("参考目标", style = MaterialTheme.typography.titleMedium)
                LifeMetricGrid(targets.map { it.getString("name") to "${it.getString("target_value").decimalText()} ${it.getString("unit")}" })
            }
            val energy=r.getJSONObject("energy")
            energy.reviewText("reliable_kcal")?.let { value -> item {
                val status = energyStatus(energy.optString("status"))
                ShadowCard(padding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("可比较的摄入", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (status != null) HealthStatusTag(status) else DataCaption("暂无可比目标")
                    }
                    Text("${value.decimalText()} kcal", style = MaterialTheme.typography.headlineSmall,
                        color = status?.ink ?: MaterialTheme.colorScheme.onSurface)
                }
            } }
            r.optJSONObject("weight_followup")?.let{w->item{Text(w.getString("text"))}}
            if(weight!=null) {
                for((key,title) in mapOf("morning" to "同秤晨重","evening" to "同秤晚重")){
                    val period = day.minusDays(days - 1L)..day
                    val points = weight.reviewRows(key).map { LocalDate.parse(it.getString("date")) to it.getDouble("kg") }
                        .filter { it.first in period }
                    if (points.isNotEmpty()) item {
                        val latest = points.last()
                        val status = settings?.status("weight", latest.second, "kg")
                        Text("$title · kg", style = MaterialTheme.typography.titleMedium)
                        InsightChart(points, valueUnit = "kg", settings = settings, metric = "weight")
                        Text(listOfNotNull("最近 ${latest.first} · ${latest.second.toString().healthNumberText("weight", settings, "kg")} kg", status?.label).joinToString(" · "),
                            color = status?.ink ?: MaterialTheme.colorScheme.onSurface)
                    }
                }
                items(weight.reviewRows("composition")){v->
                    val metric = v.getString("metric")
                    Text("${bodyMetrics[metric] ?: metric} · ${if (v.getString("band") == "morning") "晨间" else "晚间"}",
                        style = MaterialTheme.typography.titleMedium)
                    LifeMetricGrid(listOf("previous" to "前期", "current" to "本期").map { (key, label) ->
                        val period = v.getJSONObject(key)
                        val value = period.reviewText("mean")?.let { "${it.healthNumberText(metric)} ${v.getString("unit")}" } ?: "无可比读数"
                        "$label · ${period.getInt("days")} 天" to value
                    })
                }
            }
            r.optJSONObject("background")?.let { bg -> item {
                val sleep = durationLabel(bg.reviewText("mean_sleep_minutes"))
                LifeMetricGrid(bg.readings(Triple("median_steps", "步数中位", "步"),
                    Triple("median_active_minutes", "活动时间中位", "分钟")) +
                    listOfNotNull(sleep?.let { "平均主睡眠" to it }))
            } }
            items(r.reviewRows("diary").asReversed()){d->
                val status = when (d.optString("state")) {
                    "complete" -> "已确认基本记全"
                    "partial" -> "仍有漏记"
                    "recheck" -> "餐次已变化，需重新核对"
                    "unknown", "" -> "尚未确认完整性"
                    else -> "完整性状态暂不可显示"
                }
                Text("${d.getString("date")} · $status")
            }
        }
    }
}
@Composable internal fun LabArchiveRead(store:LifeInsightStore,open:(String)->Unit,manage:()->Unit,revision:Int=0){
    var report by rememberSaveable{mutableStateOf<String?>(null)}
    androidx.activity.compose.BackHandler(report != null) { report = null }
    var offset by rememberSaveable(report){mutableIntStateOf(0)}
    TextButton(onClick=manage){Text("录入及更正体检指标")}
    if(report!=null)TextButton(onClick={report=null}){Text("返回报告列表")}
    if(offset>0)TextButton(onClick={offset=(offset-40).coerceAtLeast(0)}){Text("上一页")}
    InsightRead(report to offset,{store.labs(report,offset)},revision){raw->
        val rows=raw.reviewRows("items")
        LazyColumn(verticalArrangement=Arrangement.spacedBy(9.dp),contentPadding=PaddingValues(bottom=18.dp)){
            if(rows.isEmpty())item{ShadowEmptyState(Mark.Health, "暂无结构化检验结果。")}
            if(report==null)items(rows.groupBy{it.getString("report_id")}.toList()){(id,tests)->
                val first=tests.first()
                ReviewRow(first.getString("report_title"),"${first.getString("tested_on")} · 本页 ${tests.size} 项"){report=id}
            } else itemsIndexed(rows) { index, row ->
                LabReading(row, "${row.getString("tested_on")} · 第 ${row.getInt("page")} 页", index < rows.lastIndex) { open(row.getString("id")) }
            }
            item{Row{
                raw.reviewText("next_offset")?.let{next->TextButton(onClick={offset=next.toInt()}){Text("下一页")}}
            }}
        }
    }
}
