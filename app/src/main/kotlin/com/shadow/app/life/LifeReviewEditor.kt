package com.shadow.app.life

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
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ReviewEditor(model:LifeReviewModel,store:LifeReviewStore) {
    val mode=requireNotNull(model.edit); val d=requireNotNull(model.draft)
    val editable=!model.frozen && !model.busy
    @Composable fun field(key:String,label:String,max:Int=200,single:Boolean=true) {
        ShadowTextField(if (d.isNull(key)) "" else d.optString(key),{s-> model.change{it.put(key,s.take(max))} },Modifier.fillMaxWidth(),label={Text(label)},
            singleLine=single,enabled=editable)
    }
    when(mode) {
        ReviewEdit.Review -> {
            if (d.has("id")) Text("${d.getString("from_on")} 至 ${d.getString("to_on")} · ${domainLabels(d)}")
            else {
                field("from_on","开始日期（年-月-日）",10); field("to_on","结束日期（年-月-日）",10)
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
            if (d.has("id")) Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Checkbox(checked=d.optBoolean("archived"),onCheckedChange={value->model.change{it.put("archived",value)}},enabled=editable); Text("归档事项")
            }
        }
        ReviewEdit.Occurrence -> {
            if(d.has("source_id")) Text("日期随来源记录更新") else {
                field("occurred_on","发生日期（年-月-日）",10)
                field("occurred_at","发生时刻（可选，例如 2026-11-30T08:30）",42)
            }
            Text("时区 ${d.getString("time_zone")}");field("note","备注",1000,false)
        }
        ReviewEdit.Lab -> {
            var picking by rememberSaveable { mutableStateOf(false) }
            ReviewRow(d.reviewText("report_title") ?: "选择报告原件",d.reviewText("report_revision")?.let{"第 $it 版"}.orEmpty()) { if(editable) picking=!picking }
            if(picking) ReportPicker(store) { r -> model.change { it.put("report_id",r.getString("id")).put("report_revision",r.getInt("revision")).put("report_title",r.getString("title")) };picking=false }
            field("page","报告页码",8);field("tested_on","检验日期（年-月-日）",10)
            field("raw_name","指标原名");field("value","报告原文结果");field("unit","原单位（可选）");field("reference","参考范围（可选）")
        }
        ReviewEdit.Episode -> {
            field("title","不适名称");field("started_on","开始日期（年-月-日）",10)
            field("started_at","开始时刻（可选，例如 2026-11-30T08:30）",42)
            field("ended_on","结束日期（持续中留空）",10); field("ended_at","结束时刻（可选）",42)
            Text("记录时区 ${d.getString("time_zone")}")
            field("note","备注",4000,false)
            Text("经过",style=MaterialTheme.typography.titleMedium)
            val points=d.reviewRows("points")
            for ((index,p) in points.withIndex()) {
                ReviewRow(pointTime(p,d.getString("time_zone")),pointSummary(p))
                TextButton(enabled=editable,onClick={model.change { it.put("points",JSONArray(points.filterIndexed { i,_->i!=index })) }}){ Text("移除这个进展") }
            }
            var adding by rememberSaveable { mutableStateOf(false) }
            if(!adding) OutlinedButton(enabled=editable,onClick={adding=true}) {Text("补一条进展")} else {
                val zone=ZoneId.of(d.getString("time_zone"))
                var time by rememberSaveable {mutableStateOf(LocalDateTime.now(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")))}
                var score by rememberSaveable {mutableStateOf("")};var note by rememberSaveable {mutableStateOf("")};var err by remember {mutableStateOf<String?>(null)}
                ShadowTextField(time,{time=it.take(32)},Modifier.fillMaxWidth(),label={Text("进展当地时间")},singleLine=true)
                ShadowTextField(score,{score=it.take(2)},Modifier.fillMaxWidth(),label={Text("程度 0–10（可选）")},singleLine=true)
                ShadowTextField(note,{note=it.take(200)},Modifier.fillMaxWidth(),label={Text("进展说明（可选）")})
                err?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                Row {
                    TextButton(onClick={adding=false}) {Text("取消")}
                    OutlinedButton(onClick={
                        try {val added=episodePoint(time,zone,score,note);model.change{it.getJSONArray("points").put(added)}; adding=false}
                        catch(e:Exception){err=e.message}
                    }){Text("加入进展")}
                }
            }
            if(adding) return
        }
        ReviewEdit.Rest -> {
            Text(d.getString("occurred_on")+" · "+d.getString("time_zone"))
            Row { Checkbox(d.getBoolean("is_rest"),onCheckedChange={v->model.change{it.put("is_rest",v)}},enabled=editable);Text("本人标记为休息日") }
        }
        ReviewEdit.Morning -> {
            Text("${d.getString("wake_date")} · ${d.getString("time_zone")}")
            field("energy_level","精力 0–10（可选）",2);field("sleep_quality","睡眠质量 0–10（可选）",2);field("notes","醒来时的感受",2000,false)
        }
    }
    Button(onClick=model::save,enabled=!model.busy) {Text(if(model.frozen)"继续提交" else if(mode==ReviewEdit.Review)"生成复盘" else "保存")}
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
