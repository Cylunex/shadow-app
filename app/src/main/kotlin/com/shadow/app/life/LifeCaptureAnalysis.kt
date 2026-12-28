package com.shadow.app.life

import com.shadow.app.ShadowDateField

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark
import com.shadow.app.ShadowTone

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowSearchBar

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.ui.platform.LocalFocusManager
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
@Composable internal fun CaptureSearchPanel(model:LifeCaptureModel, owner:ProductSession, open:(String,String)->Unit) {
    val day = model.day
    var from by rememberSaveable { mutableStateOf(day.toString()) }
    var to by rememberSaveable { mutableStateOf(day.toString()) }
    var query by rememberSaveable { mutableStateOf("") }
    var pkg by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var behavior by rememberSaveable { mutableStateOf("") }
    var domain by rememberSaveable { mutableStateOf("") }
    var project by rememberSaveable { mutableStateOf("") }
    var filters by rememberSaveable { mutableStateOf(false) }
    var submitted by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var depth by rememberSaveable { mutableIntStateOf(1) }
    var refresh by remember { mutableIntStateOf(0) }
    var inputError by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    var anchor by rememberSaveable { mutableIntStateOf(-1) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val focus = LocalFocusManager.current

    fun submit() {
        val start = runCatching { LocalDate.parse(from) }.getOrNull()
        val end = runCatching { LocalDate.parse(to) }.getOrNull()
        if (start == null || end == null || end < start || end >= start.plusDays(366)) {
            filters = true
            inputError = "请填写有效的开始和结束日期，范围为 1 至 366 天。"
            return
        }
        focus.clearFocus()
        inputError = null
        filters = false
        depth = 1
        anchor = -1
        offset = 0
        submitted = listOf(from, to, query.trim(), kind, behavior, domain, pkg.trim(), project)
        refresh++
    }

    var rows by remember(submitted, refresh) { mutableStateOf(emptyList<JSONObject>()) }
    var loadedDepth by remember(submitted, refresh) { mutableIntStateOf(0) }
    var next by remember(submitted, refresh) { mutableStateOf<String?>(null) }
    var request by remember(submitted, refresh) { mutableIntStateOf(0) }
    var error by remember(submitted, refresh) { mutableStateOf<String?>(null) }
    var busy by remember(submitted, refresh) { mutableStateOf(submitted.isNotEmpty()) }
    val seen = remember(submitted, refresh) { mutableSetOf<String>() }
    LaunchedEffect(owner, submitted, refresh, request) {
        if (submitted.isEmpty()) return@LaunchedEffect
        busy = true
        error = null
        try {
            val f = CaptureSearch(LocalDate.parse(submitted[0]), LocalDate.parse(submitted[1]).plusDays(1), model.zone,
                submitted[2], submitted[3], submitted[4], submitted[5], submitted[6], submitted[7])
            val ids = rows.mapTo(mutableSetOf()) { it.getString("id") }
            while (loadedDepth < depth && (loadedDepth == 0 || next != null)) {
                val cursor = next
                val reply = captureRead(model.app, owner, f.path(cursor))
                check(reply.getString("coverage") == "captured_intervals_only")
                val page = reply.travelRows("items")
                for (row in page) check(ids.add(travelId(row.getString("id")))) { "搜索结果已变化，请重新搜索。" }
                val continuation = reply.travelText("next_before_id")
                check(continuation == null || continuation != cursor && continuation !in seen) { "分页位置已变化，请重新搜索。" }
                cursor?.let(seen::add)
                rows = rows + page
                next = continuation
                loadedDepth++
            }
            depth = loadedDepth
            if (anchor >= 0) {
                list.requestScrollToItem(anchor, offset)
                anchor = -1
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val temporary = e is LifeConnectionUnavailable || e is LifeHttpFailure &&
                (e.status in 500..599 || e.status == 408 || e.status == 429)
            if (!temporary) {
                rows = emptyList()
                next = null
                seen.clear()
                loadedDepth = 0
                depth = 1
                anchor = -1
                offset = 0
            }
            error = e.message?.takeIf { text -> text.any { it.code > 127 } } ?: "暂时无法读取采集来源。"
        } finally { busy = false }
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "searchBox") {
            ShadowSearchBar(query, { query = it.take(200) }, "原文或标题", onSubmit = ::submit)
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TravelButton(if (filters) "收起条件" else "日期与筛选条件") { filters = !filters }
                if (filters) {
                    ShadowDateField(from, "开始日期", clearable = false) { from = it }
                    ShadowDateField(to, "结束日期（含当天）", clearable = false) { to = it }
                    TravelTabs(mapOf("" to "所有类型") + activityKinds, kind) { kind = it }
                    TravelTabs(mapOf("" to "所有行为") + behaviors, behavior) { behavior = it }
                    TravelTabs(mapOf("" to "所有领域") + domains, domain) { domain = it }
                    ShadowTextField(pkg, { pkg = it.take(300) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("应用包名") })
                    CaptureProjectPicker(model, owner, project) { project = it }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                inputError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = ::submit) { Text("搜索采集来源") }
                if (submitted.isEmpty()) Text("搜索范围 · $from 至 $to", style = MaterialTheme.typography.bodySmall)
                else Text(listOf("搜索结果", submitted[0] + " 至 " + submitted[1], submitted[2], activityKinds[submitted[3]],
                    behaviors[submitted[4]], domains[submitted[5]]).filterNotNull().filter(String::isNotBlank).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        items(rows, key = { it.getString("id") }) { row ->
            CaptureSourceRow(row.getString("title"), captureClock(model, row.getString("started_at")), Icons.AutoMirrored.Outlined.List) {
                anchor = list.firstVisibleItemIndex
                offset = list.firstVisibleItemScrollOffset
                open("activity_capture", row.getString("id"))
            }
        }
        item {
            when {
                busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> JournalError(error.orEmpty()) { request++ }
                next != null -> TravelButton("更多搜索结果") { depth = loadedDepth + 1; request++ }
                submitted.isNotEmpty() && rows.isEmpty() -> ShadowEmptyState(Mark.Library, "这个范围内没有匹配的来源。")
            }
        }
    }
}
internal fun goalFields(r:JSONObject?)=if(r==null)JSONObject().put("title","").put("minutes","60").put("period","day").put("direction","at_least").put("active",true)
    else JSONObject(r.toString()).put("minutes",r.getInt("target_minutes").toString()).put("active",true)
@Composable internal fun CaptureAnalysis(model:LifeCaptureModel,owner:ProductSession){
    var period by rememberSaveable{mutableStateOf("day")}
    var shown by remember(owner,model.day,model.insights,period){mutableStateOf<JSONObject?>(null)};var issue by remember(owner,model.day,period){mutableStateOf<String?>(null)}
    LaunchedEffect(owner,model.day,model.insights,period){
        issue=null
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
            LifeMetricGrid(listOf("采集覆盖 · 去除重叠" to captureDuration(i.getLong("observed_seconds")),
                "应用使用" to usageDuration(i.getLong("app_usage_seconds"))),
                itemColors = listOf(ShadowTone.Blue.ink, ShadowTone.Purple.ink))
            CaptureDurations("行为分布", ShadowTone.Blue, i.travelRows("groups").map { group ->
                listOfNotNull(behaviors[group.getString("behavior")], domains[group.getString("life_domain")]).joinToString(" · ") to group.getLong("seconds")
            })
            CaptureDurations("应用时长", ShadowTone.Purple, i.travelRows("apps").map { it.getString("title") to it.getLong("seconds") })
            CaptureDurations("项目投入", ShadowTone.Cyan, i.travelRows("projects").map { it.getString("title") to it.getLong("seconds") })
            LifeMetricGrid(i.travelRows("daily_facts").map { it.getString("label") to "${it.getString("value")} ${it.getString("unit")}" })
            TravelHeading("时间目标")
            if(CaptureEdit.Goal.cap in model.caps)TravelButton("创建时间目标"){model.begin(CaptureEdit.Goal,goalFields(null))}
            for(r in i.travelRows("goals")){
                val seconds = r.getLong("observed_seconds")
                val minutes = r.getInt("target_minutes")
                Text(r.getString("title"), style = MaterialTheme.typography.titleMedium)
                DataCaption("${if (r.optString("direction") == "at_most") "不超过" else "至少"} $minutes 分钟 · 已采集 ${captureDuration(seconds)}")
                if (minutes > 0) {
                    val target = minutes * 60L
                    val tone = when (r.optString("direction")) {
                        "at_most" -> if (seconds > target) ShadowTone.Orange else ShadowTone.Green
                        "at_least" -> if (seconds >= target) ShadowTone.Green else ShadowTone.Blue
                        else -> ShadowTone.Neutral
                    }
                    ValueBar((seconds.toFloat() / target).coerceIn(0f, 1f), color = tone.accent)
                }
                if(CaptureEdit.Goal.cap in model.caps)TravelButton("调整目标"){model.begin(CaptureEdit.Goal,goalFields(r))}
            }
        }
    }
}


internal fun usageDuration(seconds:Long)=if(seconds>0)captureDuration(seconds) else "未收到完整时段"

internal fun captureDuration(seconds: Long): String = when {
    seconds < 60 -> "$seconds 秒"
    seconds % 60 == 0L -> "${seconds / 60} 分钟"
    else -> "${seconds / 60} 分 ${seconds % 60} 秒"
}

@Composable private fun CaptureDurations(title: String, tone: ShadowTone, spans: List<Pair<String,Long>>) {
    if (spans.isEmpty()) return
    val ranked = remember(spans) { spans.sortedByDescending { it.second } }
    val maximum = ranked.first().second
    TravelHeading(title)
    ranked.forEach { (label, seconds) ->
        LabelValue(label, captureDuration(seconds))
        if (maximum > 0) ComparisonBar(seconds.toFloat() / maximum, tone.accent)
    }
}
