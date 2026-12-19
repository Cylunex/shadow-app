package com.shadow.app.life

import com.shadow.app.shortDay
import com.shadow.app.localTimestampLabel

import com.shadow.app.ShadowCard
import com.shadow.app.Mark
import com.shadow.app.ShadowTone

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal data class HomeLine(
    val text: String, val target: DayRecordTarget? = null, val preview: CollectionRow? = null,
    val readings: List<Pair<String, String>> = emptyList(), val caption: String? = null,
    val healthStatus: HealthStatus? = null,
)
internal data class HomePoint(val date:LocalDate,val value:Double?,val failed:Boolean=false,val healthStatus:HealthStatus?=null)
internal data class HomeCard(val summary:String,val lines:List<HomeLine> = emptyList(),val error:Boolean=false,
    val history:List<HomePoint> = emptyList(),val unit:String="",val authorized:Boolean=true, val cachedAt: Long? = null, val metrics: List<Pair<String,String>> = emptyList(), val stepGoal: Double? = null,
    val healthStatuses:List<HealthStatus?> = emptyList(), val dueCount:Int=0, val loadDue:(suspend (Int)->List<HomeLine>)?=null, val attention:List<HomeLine> = emptyList())
private val denied=HomeCard("当前账号未获此分类的读取权限。",authorized=false)
private fun record(text: String, domain: String, kind: String, id: String,
    readings: List<Pair<String, String>> = emptyList(), caption: String? = null, status: HealthStatus? = null): HomeLine {
    val target = DayRecordTarget(domain, kind, id, null)
    return HomeLine(text, target.takeIf { it.path != null }, readings = readings, caption = caption, healthStatus = status)
}

internal fun mergeDueLines(loaded:List<HomeLine>,more:List<HomeLine>,total:Int):List<HomeLine>{
    val merged=loaded+more
    check(more.isNotEmpty() && merged.size<=total && merged.mapNotNull{it.target?.id}.distinct().size==merged.size)
    return merged
}

internal fun homeTodayCards(data:JSONObject,day:LocalDate):Map<HomeSection,HomeCard>{
    check(data.getString("date")==day.toString()){"服务返回的生活日期已变化。"}
    val domains=data.getJSONObject("domains")
    val meals=domains.optJSONObject("meals")
    val money=domains.optJSONObject("money")
    val travel=domains.optJSONObject("travel")
    val library=domains.optJSONObject("library")
    val health=domains.optJSONObject("health")
    val trips = travel?.getJSONArray("current_trips")?.mealRows().orEmpty().map { trip ->
        record(trip.getString("title"), "travel", "trip", trip.getString("id"),
            trip.readings(Triple("starts_on", "出发日期", ""), Triple("ends_on", "结束日期", "")))
    }
    val due = money?.getJSONArray("due_items")?.mealRows().orEmpty().map { bill ->
        val amount = bill.mealText("amount")?.let { value -> bill.mealText("currency")?.let { lifeMoneyText(value, it) } }
        record(bill.getString("title"), "finance", "recurring_occurrence", bill.getString("id"),
            listOfNotNull("到期日" to (bill.mealText("effective_due_on") ?: bill.getString("due_on")), amount?.let { "应付金额" to it }))
    }
    val totals=money?.getJSONArray("totals")?.mealRows().orEmpty().map{r->
        val currency=r.getString("currency")
        HomeLine("净支出 "+r.getString("net_spending").decimalText()+" "+currency+" · 收入 "+r.getString("income").decimalText()+" "+currency)
    }
    val nutrition=meals?.optJSONObject("nutrition")
    val lines=listOfNotNull(meals?.let{"饮食 "+it.getInt("count")+" 餐"},money?.let{"账本 "+it.getInt("entries")+" 笔"},health?.let{"健康 "+it.getInt("facts")+" 条"},travel?.let{"到访 "+it.getInt("visits")+" 次"},library?.let{"资料 "+it.getInt("captured")+" 项"})
    val counts = listOfNotNull(meals?.let { "餐食" to "${it.getInt("count")} 餐" },
        money?.let { "账本" to "${it.getInt("entries")} 笔" }, health?.let { "健康" to "${it.getInt("facts")} 条" },
        travel?.let { "到访" to "${it.getInt("visits")} 次" }, library?.let { "新增资料" to "${it.getInt("captured")} 项" })
    val balances = money?.getJSONArray("totals")?.mealRows().orEmpty().flatMap { row ->
        val currency = row.getString("currency")
        listOfNotNull("净支出" to "${row.getString("net_spending").decimalText()} $currency",
            "收入" to "${row.getString("income").decimalText()} $currency",
            row.mealText("gross_expense")?.let{"支出原额" to "${it.decimalText()} $currency"},
            row.mealText("refund")?.let{"退款" to "${it.decimalText()} $currency"})
    }
    return mapOf(
        HomeSection.Summary to HomeCard(lines.joinToString(" · ").ifBlank{"没有已授权的概览分类。"},trips,metrics=counts),
        HomeSection.Money to (money?.let{HomeCard(if(totals.isEmpty())"当天没有收支记录。" else totals.joinToString("；"){it.text},metrics=balances)} ?: denied),
        HomeSection.Agenda to (money?.let{
            val total=it.optInt("due_count",due.size)
            HomeCard(if(total==0)"截至这天没有到期待办。" else "截至这天到期 $total 项",due,dueCount=total)
        } ?: denied),
        HomeSection.Travel to (travel?.let{HomeCard("当天到访 "+it.getInt("visits")+" 次 · 在途旅程 "+trips.size+" 个",trips,
            metrics = listOf("实际到访" to "${it.getInt("visits")} 次", "在途旅程" to "${trips.size} 个"))} ?: denied),
        HomeSection.TravelMap to (travel?.let{HomeCard("所选日有 "+it.getInt("visits")+" 次实际到访。",trips)} ?: denied),
        HomeSection.Library to (library?.let{HomeCard("当天新增 "+it.getInt("captured")+" 项资料。", metrics = listOf("当天新增" to "${it.getInt("captured")} 项"))} ?: denied),
        HomeSection.Meals to (meals?.let{
            val known=nutrition?.let{n->listOfNotNull(n.mealText("energy_kcal")?.let{v->"有依据的能量 "+v.decimalText()+" kcal"},
                if(n.optInt("known_energy_items")<n.optInt("total_items"))"部分菜品缺少热量" else null).joinToString(" · ")}
            val energy = nutrition?.mealText("energy_kcal")?.decimalText()
            val complete = nutrition?.let { n -> n.optInt("known_energy_items") == n.optInt("total_items") } == true
            HomeCard(listOfNotNull("当天 "+it.getInt("count")+" 餐",known?.takeIf(String::isNotBlank)).joinToString(" · "),
                metrics = listOfNotNull("当天餐食" to "${it.getInt("count")} 餐",
                    energy?.let { value -> (if (complete) "有依据的能量" else "已知能量 · 部分缺失") to "$value kcal" }))
        } ?: denied),
        HomeSection.Devices to (health?.let{h->
            val issues = h.getJSONArray("sync_issues").mealRows().map { row ->
                HomeLine(syncLabel(row.getString("source_type")) + " · " + syncLabel(row.getString("permission_state")))
            }
            HomeCard(if(issues.isEmpty())"服务端没有报告设备同步问题。" else "有 "+issues.size+" 个数据源需要检查。",issues)
        } ?: denied))
}

internal data class ActivityReading(val label: String, val value: String, val annotation: String?, val status: HealthStatus?) {
    val metric get() = listOfNotNull(label, annotation).joinToString(" · ") to value
}

internal fun activityReadings(activity: JSONObject?, settings: HomeHealthSettings?) = listOf(
    Triple("steps", "步数", "步"), Triple("active_minutes", "活跃", "分钟"), Triple("calories_kcal", "活动消耗", "kcal"),
).mapNotNull { (field, label, unit) ->
    val metric = if (field == "calories_kcal") "active_calories" else field
    val value = activity?.mealText(field) ?: return@mapNotNull null
    if (settings != null && (metric in settings.hidden || field in settings.hidden)) return@mapNotNull null
    val number = value.toDoubleOrNull()
    ActivityReading(label, "${value.healthNumberText(metric, settings, unit)} $unit", settings?.annotation(metric, number, unit), settings?.status(metric, number, unit))
}

internal fun homeHealthCards(data:JSONObject,day:LocalDate,settings:HomeHealthSettings=HomeHealthSettings(emptySet(),emptyMap())):Map<HomeSection,HomeCard>{
    check(data.getString("occurred_on")==day.toString()){"服务返回的健康日期已变化。"}
    val r=data.getJSONObject("result")
    val facts=r.getJSONArray("facts").mealRows().filter{it.getString("key") !in settings.hidden}
    val multipleWeights = facts.count { it.getString("key") == "weight" } > 1
    val lines = facts.map { fact ->
        val key = fact.getString("key")
        val referenceKey = providerMetricKey(key, fact.mealText("original_field"))
        val value = fact.getString("value")
        val unit = fact.getString("unit")
        val label = bodyMetrics[key] ?: lifeRecordLabel(key).orEmpty()
        val measuredAt = if (key == "weight" && multipleWeights) {
            localTimestampLabel(fact.mealText("occurred_at"), recordZone(fact.mealText("time_zone")))
                ?.let { if (it.startsWith("$day ")) it.substringAfter(' ') else it }
        } else null
        record(label, "health", fact.getString("kind"), fact.getString("id"),
            listOf("实测读数" to "${value.healthNumberText(referenceKey, settings, unit)} $unit"), listOfNotNull(settings.annotation(referenceKey, value.toDoubleOrNull(), unit),
                measuredAt).joinToString(" · ").ifBlank { null }, status = settings.status(referenceKey, value.toDoubleOrNull(), unit))
    }
    val body = facts.zip(lines).filter { (fact, _) -> fact.getString("key") in bodyMetrics || fact.getString("key") == "body_fat_pct" }.map { it.second }
    val movement = activityReadings(r.optJSONObject("activity"), settings)
    val workouts = r.getJSONArray("workouts").mealRows().map { workout ->
        record(trainingType(workout.getString("session_type")), "health", "workout_session", workout.getString("id"),
            workout.readings(Triple("duration_minutes", "用时", "分钟"), Triple("distance_km", "距离", "km"), Triple("calories_kcal", "消耗", "kcal")))
    }
    val sleep=r.optJSONObject("sleep")?.takeUnless{"sleep_minutes" in settings.hidden}
    fun sleepRow(label: String, row: JSONObject) = record(
        listOfNotNull(label, durationLabel(row.mealText("total_minutes"))).joinToString(" "),
        "health", "sleep_session", row.getString("id"),
    )
    val sleepRows = sleep?.let { listOf(sleepRow("主睡眠", it)) + it.getJSONArray("naps").mealRows().map { nap -> sleepRow("小睡", nap) } }.orEmpty()
    val totalSleep = sleep?.mealText("total_day_minutes")
    val sleepAnnotation = totalSleep?.let { settings.annotation("sleep_minutes", it.toDoubleOrNull(), "分钟") }
    val sleepDuration = durationLabel(totalSleep)
    return mapOf(HomeSection.Body to HomeCard(body.firstOrNull()?.let { reading ->
            listOfNotNull(reading.text, reading.readings.firstOrNull()?.second, reading.caption).joinToString(" · ")
        } ?: "当天没有身体测量。",body),
        HomeSection.Health to HomeCard(if(lines.isEmpty())"当天没有测量指标。" else "当天 "+lines.size+" 项指标",lines),
        HomeSection.Activity to HomeCard(movement.joinToString(" · ") { (label, value, annotation) ->
            listOfNotNull(if (label == "活跃") "$label $value" else value, annotation).joinToString(" · ")
        }.ifBlank {
            if (workouts.isEmpty()) "当天没有运动汇总。" else "当天 ${workouts.size} 次训练"
        }, workouts, stepGoal = settings.reference("steps")?.takeIf { it.unit == "步" && it.high == null }?.low?.takeIf { it > 0 },
            metrics = movement.map(ActivityReading::metric), healthStatuses = movement.map(ActivityReading::status)),
        HomeSection.Sleep to HomeCard(
            when {
                "sleep_minutes" in settings.hidden -> "已在健康设置中隐藏睡眠时长。"
                sleepDuration != null -> listOfNotNull("当天总睡眠 $sleepDuration", sleepAnnotation).joinToString(" · ")
                else -> "当天没有睡眠记录。"
            }, sleepRows,
            metrics = sleepDuration?.let {
                listOf(listOfNotNull("总睡眠（含小睡）", sleepAnnotation).joinToString(" · ") to it)
            }.orEmpty(), healthStatuses = sleepDuration?.let {
                listOf(settings.status("sleep_minutes", totalSleep?.toDoubleOrNull(), "分钟"))
            }.orEmpty()))
}

private class HomeCardReader(val app: ShadowApp, val owner: ProductSession, val render: (Map<HomeSection,HomeCard>) -> Unit) {
    private var oldest: Long? = null

    suspend fun read(path: String): JSONObject {
        val snapshot = readLifeBrowseJson(app, owner, path)
        snapshot.cachedAt?.let { oldest = minOf(oldest ?: it, it) }
        return snapshot.value
    }

    suspend fun publish(cards: Map<HomeSection, HomeCard>) {
        val ownerMatches = withContext(Dispatchers.IO) { runCatching { app.checkLifeAccount(owner) }.isSuccess }
        if (ownerMatches) {
            render(cards.mapValues { (_, card) -> card.copy(cachedAt = oldest) })
        }
    }
}

internal suspend fun loadHomeCards(app:ShadowApp,owner:ProductSession,day:LocalDate,shown:Set<HomeSection>,expanded:Set<HomeSection>,publish:(Map<HomeSection,HomeCard>)->Unit)=coroutineScope {
    val zone=ZoneId.systemDefault()
    fun request(sections:Set<HomeSection>,work:suspend HomeCardReader.()->Map<HomeSection,HomeCard>){
        if(shown.none(sections::contains))return
        launch{
            val reader = HomeCardReader(app,owner,publish)
            val values=try{reader.work()}catch(c:CancellationException){throw c}catch(e:Exception){
                val missing=e is LifeHttpFailure && e.status==404 && sections.contains(HomeSection.Sleep)
                sections.associateWith{if(missing)HomeCard("当天尚无健康汇总。") else HomeCard(e.message?.takeIf{m->m.any{it.code>127}} ?: "读取失败，可重新加载。",error=true)}
            }
            reader.publish(values)
        }
    }
    val today=setOf(HomeSection.Summary,HomeSection.Money,HomeSection.Agenda,HomeSection.Travel,HomeSection.TravelMap,HomeSection.Library,HomeSection.Devices,HomeSection.Meals)
    request(today){
        val todayPath="/api/today?date="+day+"&time_zone="+Uri.encode(zone.id)
        val cards=homeTodayCards(read(todayPath),day).toMutableMap()
        if (HomeSection.Agenda in shown && day == LocalDate.now(zone)) {
            val attention = try {
                val value = read("/api/life/daily-attention?section=household&time_zone="+Uri.encode(zone.id))
                if(value.reviewText("on")==day.toString()) householdLines(value) else emptyList()
            } catch(c:CancellationException){ throw c }
            catch(e:LifeHttpFailure){ if(e.status==403 || e.status==404) emptyList() else listOf(HomeLine("补货与到期暂时无法读取")) }
            catch(_:Exception){ listOf(HomeLine("补货与到期暂时无法读取")) }
            cards[HomeSection.Agenda]=cards.getValue(HomeSection.Agenda).copy(attention=attention)
        }
        val agenda=cards.getValue(HomeSection.Agenda)
        if(agenda.dueCount>agenda.lines.size){
            cards[HomeSection.Agenda]=agenda.copy(loadDue={offset->
                val raw=readLifeApi(app,owner,"$todayPath&domains=money&due_offset=$offset"){it.readLifeJson()}
                val page=homeTodayCards(raw,day).getValue(HomeSection.Agenda)
                check(page.dueCount==agenda.dueCount && page.lines.isNotEmpty())
                page.lines
            })
        }
        val details = listOf(HomeSection.Money to "money", HomeSection.Library to "library")
            .filter { (section, _) -> section in shown && section in expanded && cards.getValue(section).authorized }
        if (details.isNotEmpty()) {
            this.publish(cards.toMap())
            try {
                val days=readDaySlice(read(dayPath(day,zone,null).replace("view=events","view=facts")),day,zone)
                for ((section, domain) in details) {
                    if (domain !in days.domains) continue
                    val card=cards.getValue(section)
                    val entries=days.items.mapNotNull{row->
                        val target=row.detail ?: row.libraryId?.let{DayRecordTarget("library","library_item",it,null)}
                        target?.takeIf{it.domain==domain}?.let{HomeLine(listOfNotNull(row.title,row.amount).joinToString(" · "),it)}
                    }
                    cards[section]=card.copy(lines=card.lines+entries)
                }
            }catch(c:CancellationException){throw c}catch(e:Exception){
                for ((section, _) in details) {
                    val card = cards.getValue(section)
                    cards[section] = card.copy(lines = card.lines + HomeLine("原记录暂未能读取。"))
                }
            }
        }
        cards
    }
    val health=setOf(HomeSection.Body,HomeSection.Health,HomeSection.Sleep,HomeSection.Activity)
    request(health){
        suspend fun daily(date:LocalDate):JSONObject?=try{read("/api/health/daily/"+date).also{check(it.getString("occurred_on")==date.toString())}}
            catch(e:LifeHttpFailure){if(e.status==404)null else throw e}
        val current=daily(day)
        val settings=withContext(Dispatchers.IO){HomeHealthPreferences(app,owner).read()}
        val base=current?.let{homeHealthCards(it,day,settings)} ?: health.associateWith{HomeCard("当天尚无健康汇总。")}
        val historySections = setOf(HomeSection.Health, HomeSection.Sleep, HomeSection.Activity).filter { section ->
            val metric = if (section == HomeSection.Sleep) "sleep_minutes" else "steps"
            section in shown && section in expanded && metric !in settings.hidden
        }
        if(historySections.isEmpty())base else {
            this.publish(base)
            val known=InsightDay(day,current?.getJSONObject("result"))
            val days=try{readInsightWeek(day,::read,known)}
            catch(c:CancellationException){throw c}
            catch(_:Exception){(6L downTo 0L).map{if(it==0L)known else InsightDay(day.minusDays(it),null,"读取失败")}}
            base.mapValues{(section,card)->
                if(section !in historySections)card else {
                    val sleep=section==HomeSection.Sleep
                    val points=days.map{(date,result,failure)->
                        val v=if(sleep)result?.optJSONObject("sleep")?.mealText("total_day_minutes") else result?.optJSONObject("activity")?.mealText("steps")
                        val value = v?.toDoubleOrNull()?.takeIf(Double::isFinite)
                        val status = if (sleep) settings.status("sleep_minutes", value, "分钟") else settings.status("steps", value, "步")
                        HomePoint(date,value,failure!=null,status)
                    }
                    card.copy(history=points,unit=if(sleep)"分钟" else "步")
                }
            }
        }
    }
    for((section,collection) in listOf(HomeSection.Items to LifeCollection.Items,HomeSection.Plans to LifeCollection.Plans)){
        request(setOf(section)){
            val path=if(collection==LifeCollection.Items)"/api/life/owned-items?limit=3" else "/api/life/projects?limit=3"
            val rows=collection.page(read(path),"").rows.map { HomeLine(it.title, it.target, it) }
            mapOf(section to HomeCard(if(rows.isEmpty())"还没有"+section.title+"记录。" else "最近的"+section.title,rows))
        }
    }
    request(setOf(HomeSection.Training)){
        val summary=read("/api/life/daily-attention?section=training&time_zone="+Uri.encode(zone.id))
        mapOf(HomeSection.Training to trainingCard(summary))
    }
    request(setOf(HomeSection.Capture)){
        val data=read(captureDatePath(day,zone))
        val clips=data.getJSONArray("recordings").mealRows().map{record(it.getString("title"),"captures","recording",it.getString("id"))}
        val orders=data.getJSONArray("orders").mealRows().map{record((capturePlatforms[it.getString("platform")]?:it.getString("platform"))+" · "+it.getString("external_id"),"captures","capture_order",it.getString("id"))}
        val suffix=if(data.optBoolean("truncated") || !data.isNull("recordings_next_before_id"))"（当前页）" else ""
        mapOf(HomeSection.Capture to HomeCard("录音 "+clips.size+" 段 · 订单 "+orders.size+" 笔"+suffix,clips+orders))
    }

}

internal fun homeScaleCard(devices: com.shadow.life.DeviceSyncStatus, subject: String, settings: HomeHealthSettings? = null): HomeCard {
    if (settings == null) return HomeCard("体重显示设置暂未就绪。")
    if ("weight" in settings.hidden) return HomeCard("已在健康设置中隐藏体重。")
    val raw = devices.scaleLastWeight?.takeIf { devices.scaleMeasurementSubject == subject }
    val weight = raw?.healthNumberText("weight", settings, "kg")
    val status = settings.status("weight", raw?.toDoubleOrNull(), "kg")
    return if (weight == null) HomeCard("还没有此账号在本机接收的读数。")
    else HomeCard(listOfNotNull("本机最近一次读数 $weight kg", status?.label).joinToString(" · "),
        metrics = listOf(listOfNotNull("本机最近体重",status?.label).joinToString(" · ") to "$weight kg"), healthStatuses = listOf(status))
}

internal fun journalMealsHomeCard(state: LifeJournalState): HomeCard? {
    state.mealError?.let { return HomeCard(it, error = true) }
    if (state.loading && state.meals.isEmpty()) return null
    if (state.meals.isEmpty()) return HomeCard("当天还没有餐食记录。", cachedAt = state.mealsCachedAt)
    val count = "${state.meals.size} 餐"
    val energy = mealEnergy(state.meals.flatMap(JournalMeal::foods))
    return HomeCard(
        summary = listOfNotNull(count, energy?.let { "已知 " + it.first }).joinToString(" · "),
        lines = listOfNotNull(energy?.let { HomeLine(it.second) }),
        metrics = listOfNotNull("已记餐次" to count, energy?.let { "已知摄入能量" to it.first }),
        cachedAt = state.mealsCachedAt,
    )
}

@Composable internal fun HomeDomainCard(tile: HomeTile, data: HomeCard?, open: (DayRecordTarget?) -> Unit, retry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ShadowCard(onClick = { open(null) }, padding = 0.dp) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                com.shadow.app.MarkTile(when (tile.section) {
                    HomeSection.Meals -> Mark.Meal
                    HomeSection.Money, HomeSection.Agenda -> Mark.Money
                    HomeSection.Sleep -> Mark.Sleep
                    HomeSection.Training -> Mark.Workout
                    HomeSection.Body, HomeSection.Health, HomeSection.Activity -> Mark.Health
                    HomeSection.Scale, HomeSection.Devices -> Mark.Scale
                    HomeSection.Travel, HomeSection.TravelMap -> Mark.Travel
                    HomeSection.Library, HomeSection.Capture -> Mark.Library
                    HomeSection.Items, HomeSection.Plans -> Mark.More
                    else -> Mark.Life
                }, 32.dp)
                Text(tile.section.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (tile.section == HomeSection.Sleep && data != null && data.history.isEmpty()) {
                    data.healthStatuses.singleOrNull()?.let { HealthStatusTag(it) }
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = colors.outline)
            }
            when {
                data == null -> DataCaption("正在读取…")
                data.error -> JournalError(data.summary, retry)
                else -> {
                    LifeOfflineLabel(data.cachedAt)
                    if (!tile.compact && data.metrics.isNotEmpty()) LifeMetricGrid(data.metrics,
                        itemColors = data.metrics.mapIndexed { index, metric ->
                            data.healthStatuses.getOrNull(index)?.ink ?: if (tile.section == HomeSection.Meals && metric.second.endsWith(" kcal")) Mark.Meal.ink else null
                        })
                    else Text(data.summary, style = MaterialTheme.typography.bodyMedium,
                        color = data.healthStatuses.singleOrNull()?.ink ?: colors.onSurfaceVariant)
                    if (!tile.compact && data.history.isNotEmpty()) HomeWeek(data.history, data.unit)
                    if (!tile.compact) {
                        var loaded by remember(data){mutableStateOf(data.lines)}
                        var limit by remember(data){mutableIntStateOf(6)}
                        var loading by remember(data){mutableStateOf(false)}
                        var failed by remember(data){mutableStateOf(false)}
                        val scope=rememberCoroutineScope()
                        val lines=loaded.take(limit)
                        if (lines.isNotEmpty()) HorizontalDivider(color = colors.outlineVariant)
                        (data.attention+lines).forEach { row ->
                            val target = row.target
                            if (row.preview != null) CollectionRecord(row.preview, null, target?.let { { open(it) } })
                            else if (row.readings.isNotEmpty()) {
                                val readings: @Composable () -> Unit = {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Text(row.text, style = MaterialTheme.typography.titleSmall)
                                        row.caption?.let { DataCaption(it) }
                                        com.shadow.app.MetricGrid(row.readings, MaterialTheme.typography.titleMedium,
                                            itemColors = listOf(row.healthStatus?.ink))
                                    }
                                }
                                if (target == null) readings() else Surface(onClick = { open(target) },
                                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                                    color = colors.surfaceContainerLow, content = readings)
                            } else if (target == null) Text(row.text, style = MaterialTheme.typography.bodySmall)
                            else TextButton(onClick = { open(target) }) { Text(row.text) }
                        }
                        if(tile.section==HomeSection.Agenda && lines.size<data.dueCount){
                            when {
                                failed->JournalError("列表读取失败或到期事项有变化，请重新读取。",retry)
                                lines.size<loaded.size->TextButton(onClick={limit=loaded.size}){Text("显示已加载的 ${loaded.size} 项")}
                                data.cachedAt!=null->DataCaption("缓存中仅有 ${lines.size} 项，联网刷新后可继续。")
                                data.loadDue!=null->TextButton(enabled=!loading,onClick={
                                    loading=true
                                    scope.launch {
                                        try {
                                            val more=data.loadDue.invoke(loaded.size)
                                            loaded=mergeDueLines(loaded,more,data.dueCount)
                                            limit=loaded.size
                                        }catch(c:CancellationException){throw c}
                                        catch(_:Exception){failed=true}
                                        finally{loading=false}
                                    }
                                }){Text(if(loading)"正在读取…" else "继续查看到期账单（${lines.size}/${data.dueCount}）")}
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun HomeWeek(days: List<HomePoint>, unit: String) {
    if (days.isEmpty()) return
    val max=days.mapNotNull(HomePoint::value).maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
    Text("近七天 · "+unit,style=MaterialTheme.typography.labelMedium)
    val fallback = if (unit == "分钟") ShadowTone.Purple.ink else ShadowTone.Cyan.ink
    val style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val labels = days.map { point ->
        val n = point.value
        if (n == null) "" else if (n >= 10_000) String.format(java.util.Locale.CHINA, "%.1f万", n / 10_000) else n.toLong().toString()
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = (maxWidth + 3.dp) / days.size - 3.dp
        val density = LocalDensity.current
        val fits = density.fontScale <= 1.25f && (labels + "28日").all {
            measurer.measure(it, style, softWrap = false).size.width <= with(density) { cell.roundToPx() }
        }
        if (!fits) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val numbers = days.map { point ->
                point.value?.let { "${it.toLong()} $unit" } ?: if (point.failed) "读取失败" else "未记录"
            }
            val dateWidth = with(density) { measurer.measure("28日", style).size.width.toDp() }
            val labelWidth = with(density) { numbers.maxOf { measurer.measure(it, style).size.width }.toDp() }
            for ((index, point) in days.withIndex()) {
                val n = point.value
                val ink = point.healthStatus?.ink ?: fallback
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                    point.healthStatus?.let { stateDescription = it.label }
                }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${point.date.dayOfMonth}日", Modifier.width(dateWidth),
                        style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box(Modifier.weight(1f).height(7.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.small)) {
                        if (n != null && n > 0) Spacer(Modifier.fillMaxWidth((n / max).toFloat()).fillMaxHeight()
                            .background(point.healthStatus?.accent ?: fallback, MaterialTheme.shapes.small))
                    }
                    Text(numbers[index], Modifier.width(labelWidth), textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        style = style, color = if (n == null) MaterialTheme.colorScheme.onSurfaceVariant else ink)
                }
            }
        } else Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                days.forEachIndexed { index, point ->
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
                        point.healthStatus?.let { stateDescription = it.label }
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        val n = point.value
                        Box(Modifier.height(76.dp).padding(bottom = 4.dp), contentAlignment = Alignment.BottomCenter) {
                            if (n != null) {
                                if (n > 0) Spacer(Modifier.fillMaxWidth(.5f).height((2 + 70 * n / max).toFloat().dp)
                                    .background(point.healthStatus?.accent ?: fallback, MaterialTheme.shapes.small))
                            } else Text(if (point.failed) "?" else "—", style = style)
                        }
                        Text("${point.date.dayOfMonth}日", style = style)
                        if (n != null) Text(labels[index], style = style, color = point.healthStatus?.ink ?: fallback)
                    }
                }
            }
            if (days.any { it.failed }) DataCaption("问号表示该日读取失败。")
        }
    }
    HealthStatusLegend(days.map { it.healthStatus })
}

internal fun householdLines(data:JSONObject):List<HomeLine> {
    val rows = data.reviewRows("urgent")
    if(rows.isEmpty()) return emptyList()
    val counts=listOfNotNull(data.reviewText("supplies")?.let{"待补货 $it 批"},
        data.reviewText("cards")?.let{"临期次卡 $it 张"}, data.reviewText("owned")?.let{"退货或保修 $it 件"})
    return listOf(HomeLine(counts.joinToString(" · "))) + rows.take(2).map { row ->
        val (kind,label) = when(row.getString("kind")){
            "return" -> "owned_item" to "退货截止"
            "warranty" -> "owned_item" to "保修到期"
            "card" -> "service_card" to "次卡到期"
            "depleted" -> "use_cycle" to "已耗尽"
            else -> "use_cycle" to "建议补货"
        }
        val date=row.reviewText("due_on")?.takeUnless{row.getString("kind")=="depleted"}
        HomeLine(listOfNotNull(row.getString("name"),label,date?.let{if(kind=="use_cycle")"预计耗尽 $it" else it}).joinToString(" · "),
            dayRecordForCard(kind,row.getString("id"),null))
    }
}

internal fun trainingCard(data:JSONObject):HomeCard {
    val training=data.getJSONObject("training")
    val days=training.reviewText("days_ahead")?.toInt()
    val rows=training.reviewRows("plans")
    val scheduled=when(days){
        null -> if(training.optInt("active")==0)"还没有训练计划" else "未设每周训练日"
        0 -> "今天安排 ${rows.size} 份计划"
        1 -> "下次计划 · 明天"
        else -> "下次计划 · $days 天后"
    }
    val summary=listOfNotNull(data.reviewText("on"),scheduled,
        training.optInt("sessions").takeIf{it>0}?.let{"当天已记录 $it 次训练"}).joinToString(" · ")
    return HomeCard(summary,rows.map{ row ->
        val status=if(days!=0)null else if(row.optBoolean("recorded")) "已记录" else "待开始"
        record(listOfNotNull(row.getString("title"),row.reviewText("theme"),status).joinToString(" · "),
            "health","workout_plan",row.getString("id"))
    })
}
