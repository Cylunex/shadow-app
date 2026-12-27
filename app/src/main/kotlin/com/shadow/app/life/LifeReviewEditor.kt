package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowCheckRow
import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowLocalDateTimeField
import com.shadow.app.ShadowTimeField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlin.math.roundToInt

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ReviewEditor(model:LifeReviewModel,store:LifeReviewStore) {
    val mode=requireNotNull(model.edit); val d=requireNotNull(model.draft)
    val editable=!model.frozen && !model.busy
    @Composable fun field(key:String,label:String,max:Int=200,single:Boolean=true,next:Boolean=false) {
        val value = if (d.isNull(key)) "" else d.optString(key)
        val change: (String) -> Unit = { model.change { form -> form.put(key, it.take(max)) } }
        when (key) {
            "occurred_on", "tested_on", "started_on", "ended_on" ->
                ShadowDateField(value, label, editable, change = change)
            else -> ShadowTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) },
                singleLine = single, enabled = editable, imeAction = if (next) ImeAction.Next else ImeAction.Unspecified,
                keyboardOptions = KeyboardOptions(keyboardType = if (key == "page" || key == "remind_after_days") KeyboardType.Number else KeyboardType.Text))
        }
    }
    @Composable fun datedTime(dayKey: String, timeKey: String, dayLabel: String, timeLabel: String) {
        val zone = ZoneId.of(d.getString("time_zone"))
        val value = d.reviewText(timeKey).orEmpty()
        val date = d.reviewText(dayKey).orEmpty()
        val currentTime = runCatching { Instant.parse(value).atZone(zone).toLocalTime() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(value).toLocalTime() }.getOrNull()
        ShadowDateField(date, dayLabel, editable) { picked ->
            model.change { form ->
                form.put(dayKey, picked)
                if (picked.isBlank()) form.remove(timeKey)
                else if (picked != date && currentTime != null) form.put(timeKey, LocalDate.parse(picked).atTime(currentTime).toString())
            }
        }
        val chosenDay = runCatching { LocalDate.parse(date) }.getOrNull()
        if (chosenDay != null) ShadowTimeField(currentTime?.toString().orEmpty(), timeLabel, editable) { picked ->
            model.change { form ->
                if (picked.isBlank()) form.remove(timeKey)
                else form.put(timeKey, chosenDay.atTime(LocalTime.parse(picked)).toString())
            }
        }
    }
    when(mode) {
        ReviewEdit.Review -> {
            if (d.has("id")) Text("${d.getString("from_on")} 至 ${d.getString("to_on")} · ${domainLabels(d)}")
            else {
                val presets = reviewPresets(LocalDate.now(model.zone))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((label, period) in presets) ShadowFilterChip(
                        d.reviewText("from_on") == period.start.toString() && d.reviewText("to_on") == period.end.toString(),
                        { model.change { period.fill(it) } }, { Text(label) }, enabled = editable)
                }
                ShadowDateField(d.getString("from_on"), "开始日期", editable, clearable = false) { date ->
                    model.change { it.put("from_on",date) }
                }
                ShadowDateField(d.getString("to_on"), "结束日期", editable, clearable = false) { date ->
                    model.change { it.put("to_on",date) }
                }
                val checked=d.getJSONArray("domains").let{a->List(a.length(),a::getString)}
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    for ((k,v) in reviewDomains) ShadowFilterChip(selected=k in checked,onClick={model.change {
                        it.put("domains",JSONArray(if(k in checked) checked-k else checked+k))
                    }},label={Text(v)},enabled=editable)
                }
            }
            Text("按记录当地日期汇总 · ${d.getString("time_zone")}")
        }
        ReviewEdit.Week -> {
            Text("${d.getString("valid_from")} 起的一周")
            field("statement","本周想做的一件事",2000,false)
            Text("执行结果")
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for (key in listOf(null,"completed","not_done")) ShadowFilterChip(selected=d.reviewText("goal_outcome")==key,
                    onClick={model.change{if(key==null) it.remove("goal_outcome") else it.put("goal_outcome",key)}},label={ Text(outcome(key)) },enabled=editable)
            }
        }
        ReviewEdit.Event -> {
            field("name","事项名称",160)
            field("remind_after_days","上次完成后隔几天提醒",4)
            d.reviewText("typical_days")?.let { days ->
                TextButton(enabled = editable, onClick = { model.change { it.put("remind_after_days",days) } }) {
                    Text("填入典型间隔 $days 天")
                }
            }
            DataCaption("首次记录后开始计算，间隔 1 至 3650 天。留空关闭应用内提醒。")
            if (d.has("id")) ShadowCheckRow("归档事项", d.optBoolean("archived"),
                { value -> model.change { it.put("archived", value) } }, enabled = editable)
        }
        ReviewEdit.Occurrence -> {
            if(d.has("source_id")) Text("日期随来源记录更新") else {
                datedTime("occurred_on", "occurred_at", "发生日期", "发生时刻（可选）")
            }
            Text("时区 ${d.getString("time_zone")}");field("note","备注",1000,false)
        }
        ReviewEdit.Lab -> {
            var picking by rememberSaveable { mutableStateOf(false) }
            ReviewRow(d.reviewText("report_title") ?: "选择报告原件",d.reviewText("report_revision")?.let{"第 $it 版"}.orEmpty()) { if(editable) picking=!picking }
            if(picking) ReportPicker(store) { r -> model.change { it.put("report_id",r.getString("id")).put("report_revision",r.getInt("revision")).put("report_title",r.getString("title")) };picking=false }
            field("page","报告页码",8);field("tested_on","检验日期",10)
            field("raw_name","指标原名",next=true);field("value","报告原文结果",next=true);field("unit","原单位（可选）",next=true);field("reference","参考范围（可选）")
        }
        ReviewEdit.Episode -> {
            field("title","不适名称")
            datedTime("started_on", "started_at", "开始日期", "开始时刻（可选）")
            datedTime("ended_on", "ended_at", "结束日期（持续中留空）", "结束时刻（可选）")
            Text("记录时区 ${d.getString("time_zone")}")
            field("note","备注",4000,false)
            Text("经过",style=MaterialTheme.typography.titleMedium)
            val points=d.reviewRows("points")
            var editPoint by rememberSaveable { mutableStateOf<Int?>(null) }
            val zone=ZoneId.of(d.getString("time_zone"))
            for ((index,p) in points.withIndex().sortedBy { Instant.parse(it.value.getString("at")) }) {
                ReviewRow(pointTime(p,zone.id),pointSummary(p))
                if (editPoint == null) Row {
                    TextButton(enabled=editable,onClick={editPoint=index}) { Text("编辑进展") }
                    TextButton(enabled=editable,onClick={model.change { it.put("points",JSONArray(points.filterIndexed { i,_->i!=index })) }}){ Text("移除这个进展") }
                }
            }
            val index = editPoint
            if(index == null) OutlinedButton(enabled=editable && points.size<100,onClick={editPoint=points.size}) {Text("补一条进展")} else {
                val old = points.getOrNull(index)
                var time by rememberSaveable(index) { mutableStateOf(old?.let { pointTime(it,zone.id).replace(' ','T') }
                    ?: LocalDateTime.now(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))) }
                var score by rememberSaveable(index) { mutableStateOf(old?.reviewText("severity").orEmpty()) }
                var note by rememberSaveable(index) { mutableStateOf(old?.reviewText("note").orEmpty()) }
                var err by remember {mutableStateOf<String?>(null)}
                ShadowLocalDateTimeField(time, "进展", enabled = editable, zone = zone) { time = it }
                ReviewScore("程度", score, editable) { score = it }
                ShadowTextField(note,{note=it.take(200)},Modifier.fillMaxWidth(),enabled = editable,label={Text("进展说明（可选）")})
                err?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick={editPoint=null}, enabled = editable) {Text("取消")}
                    OutlinedButton(enabled = editable, onClick={
                        try {
                            val point=episodePoint(time,zone,score,note,old?.reviewText("at"))
                            model.change { it.getJSONArray("points").put(index,point) }
                            editPoint=null
                        }
                        catch(e:Exception){err=e.message}
                    }){Text(if(old==null) "加入进展" else "更新进展")}
                }
            }
            if(index!=null) return
        }
        ReviewEdit.Rest -> {
            Text(d.getString("occurred_on")+" · "+d.getString("time_zone"))
            ShadowCheckRow("本人标记为休息日", d.getBoolean("is_rest"),
                { value -> model.change { it.put("is_rest", value) } }, enabled = editable)
        }
        ReviewEdit.Morning -> {
            Text("${d.getString("wake_date")} · ${d.getString("time_zone")}")
            for ((key, label) in listOf("energy_level" to "精力", "sleep_quality" to "睡眠质量")) {
                ReviewScore(label, d.reviewText(key).orEmpty(), editable) { value -> model.change { it.put(key, value) } }
            }
            field("notes","醒来时的感受",2000,false)
        }
    }
    Button(onClick=model::save,enabled=!model.busy) {Text(if(model.frozen)"继续提交" else if(mode==ReviewEdit.Review) (if (d.has("id")) "按最新记录重算" else "生成或打开复盘") else "保存")}
}

@Composable private fun ReviewScore(label: String, value: String, enabled: Boolean, change: (String) -> Unit) {
    val score = value.toIntOrNull()?.coerceIn(0, 10)
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(if (score == null) "$label · 未评分" else "$label · $score / 10",
            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (score != null) TextButton(onClick = { change("") }, enabled = enabled) { Text("清除") }
        else TextButton(onClick = { change("5") }, enabled = enabled) { Text("评分") }
    }
    if (score != null) Slider(state = rememberLifeSlider(score.toFloat(), 0f..10f, steps = 9),
        onValueChange = { change(it.roundToInt().toString()) }, enabled = enabled)
}

@Composable internal fun ReportPicker(store:LifeReviewStore,pick:(org.json.JSONObject)->Unit) {
    var text by rememberSaveable {mutableStateOf("")};var query by rememberSaveable {mutableStateOf("")}
    var cursor by rememberSaveable {mutableStateOf<String?>(null)};var tries by remember {mutableIntStateOf(0)}
    var page by remember(store,query,cursor) {mutableStateOf<ReviewPage?>(null)}
    var error by remember(store,query,cursor){mutableStateOf<String?>(null)}
    LaunchedEffect(store,query,cursor,tries){error=null;try{page=store.reports(query,cursor)}catch(cancel:CancellationException){throw cancel}catch(e:Exception){error=e.message ?: "资料读取失败。"}}
    fun search(value: String) { query = value.trim(); cursor = null; tries++ }
    ShadowSearchBar(text, { text = it.take(200) }, "搜索自己的资料", onSubmit = { search(text) }, onClear = { text = ""; search("") })
    error?.let{JournalError(it){tries++}}
    page?.let{
        if(it.rows.isEmpty())Text("没有匹配的报告。")
        for(row in it.rows) TextButton(onClick={pick(row)}){ Text(row.getString("title")+" · 第 "+row.getInt("revision")+" 版") }
        it.next?.let{next->TextButton(onClick={cursor=next}){Text("更多资料")}}
    }
}
