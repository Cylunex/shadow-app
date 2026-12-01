package com.shadow.app.life

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.life.ProductSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal data class CaptureSearch(val from:LocalDate,val until:LocalDate,val zone:ZoneId,val query:String,val kind:String="",val behavior:String="",
    val domain:String="",val pkg:String="",val project:String=""){
    fun path(before:String?=null):String{
        require(until>from&&until<=from.plusDays(366)){"请选择 1 至 366 天的搜索范围。"}
        require(query.length<=200 && pkg.length<=300)
        val uri=Uri.Builder().path("/api/life/capture/search").appendQueryParameter("from_on",from.toString())
            .appendQueryParameter("to_on_exclusive",until.toString()).appendQueryParameter("time_zone",zone.id).appendQueryParameter("q",query).appendQueryParameter("limit","50")
        for((k,v)in mapOf("kind" to kind,"behavior" to behavior,"life_domain" to domain,"app_package" to pkg,"project_id" to project))
            if(v.isNotBlank())uri.appendQueryParameter(k,if(k=="project_id")travelId(v)else v)
        before?.let{uri.appendQueryParameter("before_id",travelId(it))};return uri.toString()
    }
}
@Composable internal fun CaptureProjectPicker(model:LifeCaptureModel,owner:ProductSession,id:String,select:(String)->Unit){
    if("life.projects" !in model.caps)return
    var expanded by rememberSaveable{mutableStateOf(false)}
    var data by remember(owner){mutableStateOf(emptyMap<String,String>())}
    var issue by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(owner,expanded){if(expanded)try{
        data=captureRead(model.app,owner,"/api/life/projects?limit=50").travelRows("items").associate{it.getString("id") to it.getString("title")}
    }catch(e:CancellationException){throw e}catch(_:Exception){issue="项目暂时不可读取。"}}
    TravelButton("项目 · "+if(id.isBlank())"未关联" else data[id]?:"已关联"){expanded=!expanded}
    if(expanded){issue?.let{Text(it)}
        TravelButton("清除项目筛选或关联"){select("");expanded=false}
        for((key,title)in data)TravelButton(title){select(key);expanded=false}
    }
}
@Composable internal fun CaptureSearchPanel(model:LifeCaptureModel,owner:ProductSession,open:(String,String)->Unit){
    val day=model.day
    var from by rememberSaveable(day){mutableStateOf(day.toString())};var to by rememberSaveable(day){mutableStateOf(day.toString())}
    var query by rememberSaveable{mutableStateOf("")};var pkg by rememberSaveable{mutableStateOf("")}
    var kind by rememberSaveable{mutableStateOf("")};var behavior by rememberSaveable{mutableStateOf("")}
    var domain by rememberSaveable{mutableStateOf("")};var project by rememberSaveable{mutableStateOf("")}
    var filters by rememberSaveable{mutableStateOf(false)}
    var rows by remember(owner,day){mutableStateOf(emptyList<JSONObject>())};var cursor by remember(owner,day){mutableStateOf<String?>(null)}
    var last by remember(owner,day){mutableStateOf<CaptureSearch?>(null)}
    var pending by remember{mutableStateOf(false)};var issue by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    fun run(more:Boolean){
        if(pending)return
        pending=true;issue=null
        scope.launch{try{
            val f=if(more)requireNotNull(last) else CaptureSearch(LocalDate.parse(from),LocalDate.parse(to).plusDays(1),model.zone,query.trim(),kind,behavior,domain,pkg.trim(),project)
            val next=captureRead(model.app,owner,f.path(if(more)cursor else null));check(next.getString("coverage")=="captured_intervals_only")
            val result=(if(more)rows else emptyList())+next.travelRows("items")
            check(result.distinctBy{travelId(it.getString("id"))}.size==result.size)
            val nextCursor=next.travelText("next_before_id");check(!more||nextCursor==null||nextCursor!=cursor)
            rows=result;cursor=nextCursor;last=f
        }catch(e:CancellationException){throw e}catch(_:Exception){issue="未能完成搜索，请核对日期与授权后重试。"}
        finally{pending=false}}
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(query,{query=it.take(200)},Modifier.fillMaxWidth(),label={Text("原文或标题")})
        TravelButton(if(filters)"收起条件" else "日期与筛选条件"){filters=!filters}
        if(filters){
            OutlinedTextField(from,{from=it},label={Text("开始日期")});OutlinedTextField(to,{to=it},label={Text("结束日期（含当天）")})
            TravelTabs(mapOf("" to "所有类型")+activityKinds,kind){kind=it}
            TravelTabs(mapOf("" to "所有行为")+behaviors,behavior){behavior=it};TravelTabs(mapOf("" to "所有领域")+domains,domain){domain=it}
            OutlinedTextField(pkg,{pkg=it},label={Text("应用包名")});CaptureProjectPicker(model,owner,project){project=it}
        }
        Button(onClick={run(false)},enabled=!pending){Text("搜索采集来源")}
        if(pending)LinearProgressIndicator(Modifier.fillMaxWidth());issue?.let{Text(it)}
        if(last!=null && rows.isEmpty())Text("这个范围内没有匹配的来源。")
        for(r in rows)TravelButton(r.getString("title")+" · "+captureClock(model,r.getString("started_at"))){open("activity_capture",r.getString("id"))}
        if(cursor!=null)TravelButton("更多搜索结果"){run(true)}
    }
}
internal fun goalFields(r:JSONObject?)=if(r==null)JSONObject().put("title","").put("minutes","60").put("period","day").put("direction","at_least").put("active",true)
    else JSONObject(r.toString()).put("minutes",r.getInt("target_minutes").toString()).put("active",true)
@Composable internal fun CaptureAnalysis(model:LifeCaptureModel,owner:ProductSession){
    var period by rememberSaveable{mutableStateOf("day")}
    var shown by remember(owner,model.day,period){mutableStateOf<JSONObject?>(null)};var issue by remember(owner,model.day,period){mutableStateOf<String?>(null)}
    LaunchedEffect(owner,model.day,model.insights,period){
        try{
            val result=if(period=="day")requireNotNull(model.insights)else captureRead(model.app,owner,"/api/life/capture/insights?date=${model.day}&time_zone=${Uri.encode(model.zone.id)}&period=$period")
            check(result.getString("time_zone")==model.zone.id && model.day.toString()>=result.getString("from_on") && model.day.toString()<result.getString("to_on_exclusive"))
            shown=result
        }catch(e:CancellationException){throw e}catch(_:Exception){issue="这段时间的分析暂不可用。"}
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        TravelTabs(mapOf("day" to "日","week" to "周","month" to "月"),period){period=it}
        issue?.let{Text(it)}
        shown?.let{i->
            Text("${i.getString("from_on")} 至 ${LocalDate.parse(i.getString("to_on_exclusive")).minusDays(1)}，已采集 ${i.getInt("source_count")} 项")
            Text("去除重叠后共 ${i.getLong("observed_seconds")/60} 分钟，应用使用 ${i.getLong("app_usage_seconds")/60} 分钟")
            for(r in i.travelRows("groups"))Text(listOfNotNull(behaviors[r.getString("behavior")],domains[r.getString("life_domain")],"${r.getLong("seconds")/60} 分钟").joinToString(" · "))
            for(r in i.travelRows("apps"))Text(r.getString("title")+" · ${r.getLong("seconds")/60} 分钟")
            for(r in i.travelRows("projects"))Text(r.getString("title")+" · 投入 ${r.getLong("seconds")/60} 分钟")
            for(r in i.travelRows("daily_facts"))Text(r.getString("label")+" · "+r.getString("value")+" "+r.getString("unit"))
            TravelHeading("时间目标")
            if(CaptureEdit.Goal.cap in model.caps)TravelButton("创建时间目标"){model.begin(CaptureEdit.Goal,goalFields(null))}
            for(r in i.travelRows("goals")){
                Text(r.getString("title")+" · ${r.getInt("observed_seconds")/60} / ${r.getInt("target_minutes")} 分钟")
                if(CaptureEdit.Goal.cap in model.caps)TravelButton("调整目标"){model.begin(CaptureEdit.Goal,goalFields(r))}
            }
        }
    }
}
