package com.shadow.app.life

import com.shadow.app.localTimestampLabel

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowDateField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.shadow.app.ShadowTimeField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate

@Composable internal fun TravelBagRow(row:JSONObject,editable:Boolean,remove:()->Unit,
    pendingState: String? = null, choose:(String)->Unit){
    val states=mapOf("needed" to "待准备","packed" to "已备好","skipped" to "跳过")
    var confirm by rememberSaveable(row.getString("id")){mutableStateOf(false)}
    Column { Text(row.getString("title"));row.travelText("note")?.let{Text(it)}
        if(editable)TravelTabs(states,row.getString("state")){if(it!=row.getString("state"))choose(it)}
        else Text(states[pendingState ?: row.getString("state")].orEmpty())
        if(editable)Row{TravelButton(if(confirm)"确认移除此项" else "移除此项"){if(confirm){confirm=false;remove()}else confirm=true}
            if(confirm)TravelButton("取消"){confirm=false}}
    }
}
@Composable internal fun TravelInlineStatus(model: LifeTravelModel) {
    val receipt = model.receipt
    val error = model.error
    if (model.command != null || error != null) {
        Text(error ?: receipt?.message ?: "正在保存更改…", style = MaterialTheme.typography.bodySmall)
        if (model.canDismissInline) TextButton(onClick = model::dismissInlineFailure) { Text("取消这次更改") }
        when {
            receipt?.conflict == true || receipt?.canCorrect == true ->
                TextButton(onClick = { model.clear(); model.resume() }, enabled = !model.busy) { Text("读取当前版本") }
            error != null || receipt?.status == JournalStatus.FAILED ->
                TextButton(onClick = if (model.command == null) model::submit else model::retry, enabled = !model.busy) { Text("重试") }
        }
    }
}

@Composable internal fun TravelTicketPicker(model:LifeTravelModel,book:(String?)->Unit,library:(String)->Unit){
    var q by rememberSaveable { mutableStateOf("") };var activeQuery by rememberSaveable{mutableStateOf("")}
    Column{TravelHeading("从资料库核对铁路确认单")
        ShadowTextField(q,{q=it.take(200)},Modifier.fillMaxWidth(),label={Text("资料标题或内容")},singleLine=true)
        TravelButton("查找资料"){activeQuery=q;model.searchTickets(q)}
        model.library?.let{page->for(row in page.rows.filter{it.library})TravelButton(row.title){model.inspectTicket(row.id)}
            page.next?.let{TravelButton("更多资料"){model.searchTickets(activeQuery,it)}}}
        model.ticket?.let{r->
            Text(r.getString("quote"));Text(listOfNotNull(r.travelText("date"),r.travelText("service_number"),r.travelText("origin"),r.travelText("destination"),
                railTicketFareText(r)?.let{"票面 $it"}).joinToString(" · "))
            TravelButton("查看原件资料"){library(r.getString("library_item_id"))}
            val matches=r.travelRows("matched")
            for(b in matches)TravelButton("查看已关联预订 · "+b.getString("title")){book(b.getString("id"))}
            if(matches.isEmpty() && r.travelText("service_number")!=null && model.data?.role(model.owner!!.subjectId) in setOf("owner","editor")
                && "travel.add_reservation" in model.data!!.caps)
                TravelButton("登记为私人铁路预订"){model.start(TravelEdit.Ticket,JSONObject().put("ticket",r))}
        }
    }
}
private val travelState=mapOf("candidate" to "候选","anchor" to "锚点","planned" to "已安排","visited" to "已到访")
@Composable internal fun TravelDetailPage(model:LifeTravelModel,data:TravelData,kind:String,row:JSONObject,open:(TravelTarget)->Unit,
    fact:(String,String,String?)->Unit,library:(String)->Unit,recording:(String,String)->Unit,visit:(String)->Unit,planPlace:(String,String)->Unit,discussion:@Composable (String,String,String?)->Unit){
    val id=row.getString("id");val trip=data.target.tripId
    val caps = data.caps
    val writable = model.edit == null && !model.busy && !model.offline && data.role(model.owner!!.subjectId) in setOf("owner", "editor")
    fun link(k:String,r:String)=open(TravelTarget(if(k in setOf("place","travel_map"))null else trip,k,r))
    fun openPlace(p:String)=open(TravelTarget(null,"place",p))
    fun start(edit:TravelEdit,f:JSONObject){model.start(edit,f)}
    val context=androidx.compose.ui.platform.LocalContext.current
    val list=rememberLazyListState();val scope=rememberCoroutineScope()
    var focused by rememberSaveable(id){mutableStateOf<String?>(null)}
    var focusSequence by rememberSaveable(id) { mutableIntStateOf(0) }
    var removing by rememberSaveable(id){mutableStateOf<String?>(null)}
    var missingMap by remember(id){mutableStateOf(false)}
    LazyColumn(state=list,contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        item{Text(travelTitle(kind,row),style=MaterialTheme.typography.headlineMedium);discussion(kind,id,trip?.takeUnless{kind in setOf("place","travel_map")})}
        if(kind in setOf("track","place","travel_map","day_plan"))item(key = "travel-map"){
            val layer=remember(data){travelLayer(data)}
            val selected = focused?.let { place -> layer.pins.find { it.kind == "place" && it.id == place } }
            LifeTravelMap(layer, { p -> if (p.kind == "place") openPlace(p.id) else fact("visit", p.id, p.parent) },
                null, online = !model.offline, focus = selected, focusSequence = focusSequence)
            if (selected != null) TravelButton("查看全部停留") { focused = null; focusSequence++ }
            if(kind=="day_plan" && !model.offline){
                val legs=layer.plans.flatMap{it.zipWithNext()}
                for((i,leg) in legs.withIndex())TravelButton("在 Google 地图导航第 ${i+1} 段"){
                    try{context.startActivity(travelDirections(leg.first,leg.second));missingMap=false}
                    catch(_:android.content.ActivityNotFoundException){missingMap=true}
                }
                if(missingMap)Text("设备无法打开 Google 地图，可继续查看本页地图。")
            }
        }
        when(kind){
            "place"->{
                item{
                    row.travelText("address")?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                    LifeMetricGrid(row.readings(Triple("latitude","纬度","°"),Triple("longitude","经度","°")))
                }
                item{Text(if(row.getBoolean("favorite"))"已标记喜欢" else "已收藏地点")}
                item{val tags=travelPlaceTags(row);if(tags.isNotEmpty())Text(tags.joinToString(" · "))
                    if(TravelEdit.Place.cap in caps)TravelButton("编辑地点"){start(TravelEdit.Place,JSONObject().put("base",id).put("revision",row.getInt("revision"))
                        .put("title",row.getString("name")).put("address",row.travelText("address")).put("lat",row.travelText("latitude")).put("lon",row.travelText("longitude"))
                        .put("tags",tags.joinToString("\n")).put("favorite",row.getBoolean("favorite")))}
                    if("travel.record_visit" in caps)TravelButton("记录此地到访"){visit(row.getString("name"))}
                }
                val actual=data.rows("visits").filter{r->r.getString("place_name")==row.getString("name") &&
                    (row.isNull("latitude") || travelPoint(r.travelText("latitude"),r.travelText("longitude"))==travelPoint(row.travelText("latitude"),row.travelText("longitude")))}
                if(actual.isNotEmpty())item{TravelHeading("同名同地点的到访")}
                items(actual.sortedByDescending{it.travelText("occurred_at")?:it.getString("occurred_on")}){r->TravelButton(r.getString("occurred_on")){fact("visit",r.getString("id"),r.travelText("trip_id"))}}
                if(TravelEdit.Map.cap in caps) {
                    item{TravelHeading("加入主题地图")}
                    items(data.rows("maps").filter{it.getString("state")=="active"}){m->TravelButton(m.getString("title")){
                        start(TravelEdit.Map,travelForm(data,TravelEdit.Map).put("base",m.getString("id")).put("revision",m.getInt("revision")).put("place",id))
                    }}
                    item{TravelButton("用此地点新建地图"){start(TravelEdit.Map,travelForm(data,TravelEdit.Map).put("place",id))}}
                }
                if(TravelEdit.Day.cap in caps)item{TravelHeading("安排到旅程")}
                if(TravelEdit.Day.cap in caps)items(data.rows("trips").filter{it.optBoolean("is_owner")||it.travelText("role")=="editor"}){r->TravelButton(r.getString("title")){planPlace(r.getString("id"),id)}}
            }
            "travel_map"->{
                row.travelText("description")?.let{item{Text(it)}}
                items(row.travelRows("items").sortedBy{it.getInt("position")}){r->
                    val name=data.rows("places").find{it.getString("id")==r.getString("place_id")}?.getString("name") ?: "打开地点"
                    TravelButton(name+" · "+travelState[r.getString("status")].orEmpty()){openPlace(r.getString("place_id"))}
                    r.travelText("note")?.let{Text(it)}
                }
                if(TravelEdit.Map.cap in caps && row.getString("state")=="active")item{TravelButton("选择或调整地点"){
                    start(TravelEdit.Map,travelForm(data,TravelEdit.Map).put("base",id).put("revision",row.getInt("revision")))
                }}
            }
            "track"->item{
                val readings = remember(row,data.zone) {
                    val points=row.travelRows("points")
                    val heights=points.mapNotNull{it.travelText("elevation_m")?.toDoubleOrNull()?.takeIf(Double::isFinite)}
                    val times=points.mapNotNull{p->p.travelText("recorded_at")?.let{runCatching{java.time.Instant.parse(it)}.getOrNull()}}
                    val formatter=java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(data.zone)
                    buildList {
                        add("采样点" to "${points.size} 个")
                        if(heights.isNotEmpty()) add("采样海拔范围" to "${insightNumber(heights.min())} 至 ${insightNumber(heights.max())} m")
                        if(times.isNotEmpty()) {
                            add("最早采样" to formatter.format(times.min()))
                            add("最晚采样" to formatter.format(times.max()))
                        }
                    }
                }
                LifeMetricGrid(readings)
                localTimestampLabel(row.travelText("created_at"), data.zone)?.let {
                    Text("轨迹创建于 $it", style = MaterialTheme.typography.bodySmall)
                }
            }
            "day_plan"->{
                val date=row.getString("plan_date");val stops=row.travelRows("items")
                if(writable&&TravelEdit.Day.cap in caps)item{TravelButton("添加停留"){start(TravelEdit.Day,travelForm(data,TravelEdit.Day,date))}}
                items(stops.size, key = { stops[it].getString("stop_id") }) { index ->
                    val stop = stops[index]
                    val stopId = stop.getString("stop_id")
                    val place = stop.travelText("place_id")
                    val mapped = place != null && data.rows("places").any {
                        it.getString("id") == place && travelPoint(it.travelText("latitude"), it.travelText("longitude")) != null
                    }
                    val editable = writable && TravelEdit.Day.cap in caps
                    val canVisit = writable && "travel.record_visit" in caps
                    val next = stops.getOrNull(index + 1)
                    val bookings = data.rows("reservations").filter { it.getString("state") == "confirmed" }
                    val canConnect = (next != null || bookings.isNotEmpty()) && writable && TravelEdit.Connection.cap in caps
                    var menu by remember { mutableStateOf(false) }
                    ShadowCard(padding = 12.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                ItineraryLineContent(stop.travelText("starts_at")?.let { java.time.Instant.parse(it).atZone(data.zone).format(itineraryTime) },
                                    "停留 ${index + 1}", stop.getString("title"), stop.travelText("note"))
                            }
                            if (place != null || canVisit || editable || canConnect) Box {
                                IconButton(onClick = { menu = true }) {
                                    Icon(Icons.Outlined.MoreVert, "${stop.getString("title")}的操作")
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    @Composable fun Action(label: String, destructive: Boolean = false, run: () -> Unit) {
                                        DropdownMenuItem(text = {
                                            Text(label, color = if (destructive) MaterialTheme.colorScheme.error else LocalContentColor.current)
                                        }, onClick = { menu = false; run() })
                                    }
                                    if (place != null) {
                                        Action("打开收藏地点") { openPlace(place) }
                                        if (mapped) Action("在地图定位") { focused = place; focusSequence++; scope.launch { list.animateScrollToItem(1) } }
                                    }
                                    if (canVisit) Action("记录在此实际到访") { visit(stop.getString("title")) }
                                    if (editable) {
                                        Action("编辑停留") {
                                            start(TravelEdit.Day, travelForm(data, TravelEdit.Day, date).put("editStop", stopId)
                                                .put("title", stop.getString("title")).put("note", stop.travelText("note"))
                                                .put("place", place).put("time", stop.travelText("starts_at")?.let {
                                                    java.time.Instant.parse(it).atZone(data.zone).toLocalTime().toString()
                                                }))
                                        }
                                        for (step in listOf(-1, 1)) if (index + step in stops.indices) Action(if (step < 0) "上移" else "下移") {
                                            model.startAndSubmit(TravelEdit.Day, travelForm(data, TravelEdit.Day, date).put("move", stopId).put("step", step))
                                        }
                                        Action("移除停留", destructive = true) { removing = stopId }
                                    }
                                    if (canConnect) Action("估算下一站或预订衔接") {
                                        start(TravelEdit.Connection, travelConnectionForm(data, row, stop, next?.getString("stop_id"),
                                            if (next == null) bookings.first().getString("id") else null))
                                    }
                                }
                            }
                        }
                        if (model.inlineItem == stopId) TravelInlineStatus(model)
                        if (removing == stopId && editable) Row {
                            TextButton(onClick = {
                                removing = null
                                model.startAndSubmit(TravelEdit.Day, travelForm(data, TravelEdit.Day, date).put("removeStop", stopId))
                            }) { Text("确认移除停留", color = MaterialTheme.colorScheme.error) }
                            TextButton(onClick = { removing = null }) { Text("取消") }
                        }
                    }
                }
            }
            "checklist"->{
                item { BagProgress(row.travelRows("items")) }
                if(writable&&TravelEdit.Check.cap in caps)item{TravelButton("添加行李"){start(TravelEdit.Check,travelForm(data,TravelEdit.Check))}}
                items(row.travelRows("items"), key = { it.getString("id") }) { r ->
                    val id = r.getString("id")
                    val updating = model.inlineItem == id
                    Column {
                        TravelBagRow(r, writable && TravelEdit.Check.cap in caps && model.inlineItem == null, remove = {
                            model.startAndSubmit(TravelEdit.Check, travelForm(data, TravelEdit.Check).put("item", id).put("remove", true))
                        }, pendingState = model.inlineState.takeIf { updating }) { state ->
                            model.startAndSubmit(TravelEdit.Check, travelForm(data, TravelEdit.Check).put("item", id).put("state", state))
                        }
                        if (updating) TravelInlineStatus(model)
                    }
                }
            }
            "connection"->item{
                Text(listOfNotNull(row.travelText("plan_date"),tripModes[row.getString("mode")],row.travelText("travel_minutes")?.let{"行程 $it 分钟"},
                    "预留 ${row.getInt("buffer_minutes")} 分钟",row.travelText("margin_minutes")?.let{"余量 $it 分钟"}).joinToString(" · "))
                Text(mapOf("ready" to "估时已核对","check_stops" to "停留顺序已变化","check_booking" to "预订已变化","missing_time" to "缺少目标时刻或路程时长")[row.getString("status")].orEmpty())
                TravelButton("来源日程"){link("day_plan",row.getString("day_plan_id"))}
                row.travelText("reservation_id")?.let{TravelButton("来源预订"){fact("reservation",it,trip)}}
            }
            "diary"->{
                item{Text(row.getString("body"))}
                items(row.travelRows("refs")){r->
                    when(r.getString("kind")){
                        "visit"->TravelButton("实际到访 · "+r.getString("title")){fact("visit",r.getString("id"),trip)}
                        "photo"->TravelButton("照片 · "+r.getString("title")){library(r.getString("id"))}
                        "audio"->TravelButton("录音 · "+r.getString("title")){recording(r.getString("id"),row.getString("local_day"))}
                    }
                }
            }
            "version"->{
                row.travelText("note")?.let{item{Text(it)}}
                val snapshot=row.getJSONObject("snapshot")
                items(snapshot.travelRows("days")){day->Column{TravelHeading(day.getString("plan_date"));day.travelRows("items").forEachIndexed { index,s ->
                    ItineraryLine(s.travelText("starts_at")?.let { java.time.Instant.parse(it).atZone(data.zone).format(itineraryTime) },"停留 ${index+1}",s.getString("title"),s.travelText("note"))
                }}}
                if(TravelEdit.Run.cap in caps)item{TravelButton("按此版本开始行程"){model.startAndSubmit(TravelEdit.Run,JSONObject().put("version",id))}}
            }
            "run"->{
                item{TravelButton("查看执行的计划版本"){link("version",row.getString("plan_version_id"))}}
                val active=data.workspace.optJSONObject("active_run")?.takeIf{it.getString("id")==id}
                if(active!=null){
                    val outcomes=active.travelRows("outcomes").associateBy{it.getString("stop_id")}
                    items(active.getJSONObject("plan_snapshot").travelRows("days")){d->Column{TravelHeading(d.getString("plan_date"))
                        for(s in d.travelRows("items")){Text(s.getString("title"));val key=s.getString("stop_id");val state=outcomes[key]?.getString("state")
                            if (model.inlineItem == key) {
                                model.inlineState?.let { Text(if (it == "arrived") "已到达" else "已跳过") }
                                TravelInlineStatus(model)
                            } else if(state==null&&TravelEdit.Outcome.cap in caps && model.inlineItem == null)Row{for((wire,label)in mapOf("arrived" to "已到达","skipped" to "跳过"))TravelButton(label){
                                model.startAndSubmit(TravelEdit.Outcome,JSONObject().put("run",id).put("stop",key).put("state",wire))
                            }}else if(state!=null)Text(if(state=="arrived")"已到达" else "已跳过")
                        }
                    }}
                }else items(row.travelRows("outcomes")){outcome->
                    val version=data.rows("plan_versions").find{it.getString("id")==row.getString("plan_version_id")}
                    val stop=version?.getJSONObject("snapshot")?.travelRows("days")?.flatMap{it.travelRows("items")}?.find{it.getString("stop_id")==outcome.getString("stop_id")}
                    Text((stop?.getString("title")?:"停留")+" · "+if(outcome.getString("state")=="arrived")"已到达" else "已跳过")
                }
            }
            else->item{TravelButton("查看原记录"){fact(kind,id,trip)}}
        }
    }
}

@Composable internal fun TravelFormPage(model:LifeTravelModel,data:TravelData,edit:TravelEdit){
    val form=model.form
    var dateWarning by remember(edit, form.optString("date")) { mutableStateOf<String?>(null) }
    fun set(k:String,v:String)=model.field(k,v)
    val longitudeFocus = remember { FocusRequester() }
    @Composable fun input(key: String, label: String, limit: Int, next: Boolean = false) {
        val value = form.travelText(key).orEmpty()
        val change: (String) -> Unit = { set(key, it.take(limit)) }
        when (key) {
            "end" -> ShadowDateField(value, label, clearable = false, change = change)
            "time" -> ShadowTimeField(value, label, change = change)
            else -> {
                val keyboard = when (key) {
                    "lat", "lon" -> KeyboardType.Decimal
                    "minutes", "buffer" -> KeyboardType.Number
                    else -> KeyboardType.Text
                }
                val coordinate = key == "lat" || key == "lon"
                val modifier = Modifier.fillMaxWidth().then(if (key == "lon") Modifier.focusRequester(longitudeFocus) else Modifier)
                ShadowTextField(value, change, modifier, label = { Text(label) },
                    singleLine = key !in setOf("body", "note", "tags"), keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                    imeAction = if (next) ImeAction.Next else ImeAction.Unspecified,
                    keyboardActions = if (key == "lat") KeyboardActions(onNext = { longitudeFocus.requestFocus() }) else KeyboardActions.Default,
                    trailingIcon = if (coordinate) {
                        {
                            IconButton(onClick = { change(if (value.startsWith('-')) value.drop(1) else "-$value") },
                                modifier = Modifier.semantics { contentDescription = if (key == "lat") "切换纬度正负" else "切换经度正负" }) {
                                Text("±", style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    } else null)
            }
        }
    }
    var choosePlace by rememberSaveable(edit){mutableStateOf(false)}
    val placeField:@Composable ()->Unit={
        val selected=form.travelText("place");val title=data.rows("places").singleOrNull{it.getString("id")==selected}?.getString("name")
        TravelButton(title?.let{"地点 · $it"}?:"选择收藏地点"){choosePlace=!choosePlace}
        if(choosePlace)Column{
            if(edit==TravelEdit.Day&&selected!=null)TravelButton("清除关联地点"){set("place","");choosePlace=false}
            for(p in data.rows("places"))TravelButton(p.getString("name")){
                val f=JSONObject(form.toString()).put("place",p.getString("id"))
                if(edit==TravelEdit.Day && f.travelText("title")==null)f.put("title",p.getString("name"))
                if(edit==TravelEdit.Map && f.travelText("base")!=null)data.exact("travel_map",f.getString("base")).travelRows("items")
                    .firstOrNull{it.getString("place_id")==p.getString("id")}?.let{f.put("state",it.getString("status"))}
                model.set(f);choosePlace=false
            }
        }
    }
    LazyColumn(Modifier.imePadding(), contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
        item{Text(edit.title,style=MaterialTheme.typography.headlineSmall)}
        if(!form.has("editStop") && edit in setOf(TravelEdit.Trip,TravelEdit.CorrectTrip,TravelEdit.Day,TravelEdit.Diary,TravelEdit.Segment,TravelEdit.Destination))item{
            val label = if (edit in setOf(TravelEdit.Trip, TravelEdit.CorrectTrip)) "开始日期" else "日期"
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              ShadowDateField(form.getString("date"), label, clearable = false) { d ->
                val trip = data.trip
                if (edit == TravelEdit.CorrectTrip || trip == null || d >= trip.getString("starts_on") && d <= trip.getString("ends_on")) {
                    dateWarning = null
                    val f=JSONObject(form.toString()).put("date",d)
                    if(edit==TravelEdit.Day){val base=data.day(d);f.put("base",base?.getString("id")).put("revision",base?.getInt("revision"))}
                    if(edit==TravelEdit.Diary){f.remove("visit");f.remove("materials")}
                    if(edit==TravelEdit.Destination)f.put("revision",data.rows("destinations").find{it.getString("on_date")==d}?.travelText("revision"))
                    model.set(f)
                } else dateWarning = "请选择旅程日期范围内的一天。"
              }
              dateWarning?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
        when(edit){
            TravelEdit.Ticket->item{val t=form.getJSONObject("ticket");Text(t.getString("quote"));Text("将登记为私人预订。票面金额仅作为凭证内容。")}
            TravelEdit.Trip,TravelEdit.CorrectTrip->{item{input("title","旅程名称",200)};item{input("end","结束日期",10)};item{input("zone","旅程时区",80,next=true)}
                item{input("note","旅程备注（选填）",2000)};if(edit==TravelEdit.CorrectTrip)item{input("reason","调整原因",500)}}
            TravelEdit.Place->{item { input("title","地点名称",200,next=true) }
                item { input("address","地址（选填）",500,next=true) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        input("lat","纬度（选填）",25,next=true)
                        input("lon","经度（选填）",25)
                    }
                }
                item{input("tags","标签（每行一个）",1950)};item{ShadowFilterChip(form.optBoolean("favorite"),{model.set(JSONObject(form.toString()).put("favorite",!form.optBoolean("favorite")))},label={Text("喜欢这个地点")})}}
            TravelEdit.Map->{if(form.travelText("base")==null)item{input("title","地图名称",200)};item{placeField()};item{TravelTabs(travelState,form.optString("state","candidate")){set("state",it)}}}
            TravelEdit.Day->{item{placeField()};item{input("title","停留名称",200)};item{input("time","当地时刻（可选）",12)};item{input("note","备注（选填）",1000)}}
            TravelEdit.Check->if(!form.has("item"))item{input("title","行李名称",200)}
            TravelEdit.Segment->{item{input("origin","出发地",200,next=true)};item{input("destination","到达地",200)};item{TravelTabs(tripModes,form.getString("mode")){set("mode",it)}}
                item{input("time","出发时刻（可选）",12)};item{input("note","备注（选填）",2000)}}
            TravelEdit.Diary->{item{input("body","旅记正文",8000)}
                val visits=data.rows("visits").filter{travelDayOf(it,data.zone)==form.getString("date")}
                if(visits.isNotEmpty())item{TravelHeading("关联当天实际到访（选填）")}
                if("life.capture_workspace" in data.caps)item{TravelDiaryMaterialPicker(model,form)}
                items(visits){v->ShadowFilterChip(form.travelText("visit")==v.getString("id"),{set("visit",if(form.travelText("visit")==v.getString("id"))"" else v.getString("id"))},label={Text(v.getString("place_name"))})}
            }
            TravelEdit.Publish->item{input("title","版本名称（选填）",200)}
            TravelEdit.Connection->{
                val plan=data.exact("day_plan",form.getString("base"));val stops=plan.travelRows("items")
                val origin=stops.single{it.getString("stop_id")==form.getString("from")};val next=stops.getOrNull(stops.indexOf(origin)+1)
                item{TravelHeading("衔接目的地")}
                next?.let{item{ShadowFilterChip(form.travelText("reservation")==null,{model.set(travelConnectionForm(data,plan,origin,it.getString("stop_id"),null))},label={Text("下一站 · "+it.getString("title"))})}}
                items(data.rows("reservations").filter{it.getString("state")=="confirmed"}){r->ShadowFilterChip(form.travelText("reservation")==r.getString("id"),
                    {model.set(travelConnectionForm(data,plan,origin,null,r.getString("id")))},label={Text("预订 · "+r.getString("title"))})}
                item{input("time","出发时刻",12)};item{TravelTabs(tripModes.filterKeys{it in setOf("walk","metro","bus","rail","taxi","car","other")},form.getString("mode")){set("mode",it)}}
                item{input("minutes","预计路程分钟（未知可留空）",5,next=true)};item{input("buffer","预留分钟",5)}}
            TravelEdit.Destination->{item{placeField()};item{input("address","手动补充地址（选填）",600)}}
            TravelEdit.Outcome,TravelEdit.Run->Unit
        }
        item{Button(onClick=model::submit,enabled=!model.busy){Text("保存")}}
    }
}
