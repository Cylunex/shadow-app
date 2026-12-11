package com.shadow.app.life

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowTabs

import com.shadow.app.ShadowSearchBar

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import org.json.JSONObject
import java.time.LocalDate

internal val travelKindLabels=mapOf("place" to "地点","travel_map" to "主题地图","day_plan" to "日程","track" to "轨迹","diary" to "旅记",
    "checklist" to "行李清单","version" to "计划版本","run" to "在途行程","connection" to "衔接估时","visit" to "实际到访","reservation" to "预订","trip_segment" to "交通路段")
internal fun travelTitle(kind:String,row:JSONObject):String=when(kind){
    "connection"->listOfNotNull(row.travelText("from_title"),row.travelText("to_title")).joinToString(" → ").ifBlank{"衔接估时"}
    "diary"->row.getString("local_day")+" · "+row.getString("body").take(36)
    "day_plan"->row.getString("plan_date")+" · "+row.travelRows("items").size+" 站"
    "checklist"->"行李清单"
    "version"->"第 ${row.getInt("version")} 版"+row.travelText("label")?.let { " · $it" }.orEmpty()
    "run"->"在途行程 · "+(mapOf("active" to "进行中","completed" to "已完成","abandoned" to "已结束")[row.travelText("state")] ?: "")
    "trip_segment"->row.getString("origin")+" → "+row.getString("destination")
    else->row.travelText("title")?:row.travelText("name")?:row.travelText("place_name")?:travelKindLabels.getValue(kind)
}
internal fun travelFormDate(data:TravelData):String {
    val trip=data.trip ?: return LocalDate.now(data.zone).toString()
    return LocalDate.now(data.zone).toString().coerceIn(trip.getString("starts_on"),trip.getString("ends_on"))
}
internal fun travelForm(data:TravelData,edit:TravelEdit,date:String=travelFormDate(data)):JSONObject=JSONObject().put("date",date).also{ f->
    val base=when(edit){TravelEdit.Day->data.day(date);TravelEdit.Check->data.workspace.optJSONObject("checklist");else->null}
    if(base!=null)f.put("base",base.getString("id")).put("revision",base.getInt("revision"))
    if(edit==TravelEdit.Destination)f.put("revision",data.rows("destinations").find{it.getString("on_date")==date}?.travelText("revision"))
    if(edit==TravelEdit.Trip)f.put("end",date).put("zone",data.zone.id)
    if(edit==TravelEdit.Map)f.put("state","candidate")
    if(edit==TravelEdit.Segment||edit==TravelEdit.Connection)f.put("mode","walk")
}
class LifeTravelActivity:ComponentActivity(){
    companion object {
        internal fun intent(context:Context,owner:ProductSession,tripId:String?=null,kind:String?=null,id:String?=null,plannedPlace:String?=null): Intent {
            TravelTarget(tripId,kind,id)
            if(plannedPlace!=null){travelId(plannedPlace);require(tripId!=null && kind==null)}
            return Intent(context,LifeTravelActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("trip",tripId).putExtra("kind",kind).putExtra("id",id).putExtra("plannedPlace",plannedPlace)
        }
    }
    private val model by viewModels<LifeTravelModel>()
    override fun onResume(){super.onResume();model.resume()}
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { model.resume() }
            val owner=model.owner;val data=model.data;val launch=rememberLifeChildLauncher(this)
            val workspaces = rememberSaveableStateHolder()
            val back = com.shadow.app.rememberDraftBack(model.draftChanged && model.command == null && model.inlineItem == null,
                model.edit != null && model.busy) {
                when {
                    model.canDismissInline -> model.dismissInlineFailure()
                    model.edit != null && model.command == null -> model.clear()
                    else -> finish()
                }
            }
            BackHandler(onBack=back)
            val inline = model.inlineItem != null
            val overview = data?.target?.kind == null && (inline || model.edit == null && model.receipt == null && model.command == null)
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background){Column(Modifier.safeDrawingPadding().fillMaxSize().nestedScroll(scroll.nestedScrollConnection)){
                LifePageHeading(if (overview) data?.trip?.travelText("title") ?: "我的旅行" else "旅行", back, scroll = scroll) {
                    if (!inline && model.edit == null && model.receipt == null && model.command == null)
                        LifeShellNavigation(this@LifeTravelActivity)
                }
                if(owner==null || data==null){
                    if(model.busy && !inline)LinearProgressIndicator(Modifier.fillMaxWidth())
                    model.error?.let { Text(it,Modifier.padding(12.dp));TextButton(onClick=model::resume){Text("重新读取")} }
                    if(owner!=null && model.offlineAllowed){
                        for((id,title)in model.savedTrips)if(model.target.tripId==null||model.target.tripId==id)TextButton(onClick={
                            if(model.target.tripId==id)model.showOffline() else launch(intent(this@LifeTravelActivity,owner,id))
                        }){Text("离线行程单 · $title")}
                    }
                }else{
                    val open:(TravelTarget)->Unit={ t->launch(intent(this@LifeTravelActivity,owner,t.tripId,t.kind,t.id)) }
                    val fact:(String,String,String?)->Unit={ kind,id,parent->
                        if (kind == "reservation" && parent != null && !model.offline)
                            launch(LifeReservationActivity.intent(this@LifeTravelActivity, owner, parent, id))
                        else launch(LifeDayDetailActivity.intent(this@LifeTravelActivity,owner,DayRecordTarget(if(kind=="money_entry")"money" else "travel",kind,id,parent)))
                    }
                    val library:(String)->Unit={id->launch(LifeReferenceActivity.forAccount(this@LifeTravelActivity,id,owner.accountId,owner.subjectId))}
                    if(model.busy && !inline)LinearProgressIndicator(Modifier.fillMaxWidth())
                    model.error?.takeUnless { inline }?.let{Text(it,Modifier.padding(8.dp),color=MaterialTheme.colorScheme.error)}
                    val pending=model.receipt
                    when {
                        pending!=null && !inline->Column(Modifier.padding(16.dp)){
                            Text(pending.message);TextButton(onClick=if(pending.conflict||pending.canCorrect)({model.clear();model.resume()}) else model::retry){
                                Text(if(pending.conflict||pending.canCorrect)"重新读取当前版本" else if(pending.status==JournalStatus.COMMITTED)"重新回读" else "按原请求重试")
                            }
                        }
                        model.command!=null && !inline->Text("正在核对本机请求")
                        model.edit!=null && !inline->TravelFormPage(model,data,requireNotNull(model.edit))
                        else->{
                            val t=data.target
                            model.status?.let { Text(it,Modifier.padding(horizontal=16.dp)) }
                            model.result?.takeIf { it!=t }?.let { next->TextButton(onClick={open(next)}){Text("查看刚保存的记录")} }
                            if(model.offline)Text(listOfNotNull("离线行程单", com.shadow.app.localTimestampLabel(data.workspace.travelText("as_of"), data.zone)).joinToString(" · "),Modifier.padding(horizontal=16.dp))
                            if(t.kind!=null)TravelDetailPage(model,data,t.kind,data.exact(t.kind,requireNotNull(t.id)),open,fact,library,{id,day->
                                launch(LifeCaptureActivity.intent(this@LifeTravelActivity,owner,"recording",id,LocalDate.parse(day)))
                            },{ name->launch(LifeDailyEntryActivity.intent(this@LifeTravelActivity,owner,DailyEntry.Visit,t.tripId,zone=data.zone.id,visitPlaceTitle=name)) },
                                { trip,place->launch(intent(this@LifeTravelActivity,owner,trip,plannedPlace=place)) }){k,id,parent->
                                if(!model.offline)DayRecordTarget("travel",k,id,parent).cardRef()?.let{LifeRecordDiscussion(this@LifeTravelActivity,owner,it)}
                            } else workspaces.SaveableStateProvider(libraryOwnerKey(owner, "travel/${t.tripId.orEmpty()}")) {
                                TravelOverview(model, owner.subjectId, data, intent.getBooleanExtra("mapTab", false), open, fact, library,
                                    { booking -> launch(LifeReservationActivity.intent(this@LifeTravelActivity, owner, requireNotNull(t.tripId), booking)) },
                                    { day -> launch(LifeDailyEntryActivity.intent(this@LifeTravelActivity, owner, DailyEntry.Visit, t.tripId, zone = data.zone.id, date = day)) },
                                    { launch(LifeTripExportActivity.intent(this@LifeTravelActivity, owner, requireNotNull(t.tripId))) }) {
                                    if (!model.offline && t.tripId != null) DayRecordTarget("travel", "trip", t.tripId, null).cardRef()
                                        ?.let { LifeRecordDiscussion(this@LifeTravelActivity, owner, it) }
                                }
                            }
                        }
                    }
                }
            }}
        }}
    }
}
@Composable internal fun TravelButton(label:String,click:()->Unit) { TextButton(onClick=click){Text(label)} }
@Composable internal fun TravelHeading(label:String) { Text(label,style=MaterialTheme.typography.titleMedium) }
@Composable internal fun TravelTabs(choices:Map<String,String>,selected:String,select:(String)->Unit){
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)){for((key,label)in choices)ShadowFilterChip(selected==key,{select(key)},label={Text(label)})}
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun TravelOverview(model:LifeTravelModel,subject:String,data:TravelData,mapTab:Boolean,open:(TravelTarget)->Unit,
    fact:(String,String,String?)->Unit,library:(String)->Unit,book:(String?)->Unit,visit:(LocalDate?)->Unit,export:()->Unit,discussion:@Composable ()->Unit){
    val trip=data.trip;val id=data.target.tripId
    var savedTab by rememberSaveable { mutableStateOf(if(mapTab)"map" else if(trip==null)"trips" else "plan") }
    val edit= data.role(subject) in setOf("owner","editor") && !model.offline
    val caps=if(model.offline)emptySet() else data.caps
    val choices=if(trip==null)linkedMapOf("trips" to "旅程","map" to "地图","places" to "收藏") else linkedMapOf("plan" to "行程","map" to "地图",
        "bags" to "行李","diary" to "旅记","money" to "账目票据","offline" to "离线")
    val tab = savedTab.takeIf { it in choices } ?: choices.keys.first()
    var placeQuery by rememberSaveable { mutableStateOf("") };var favorites by rememberSaveable { mutableStateOf(false) }
    var dayKey by rememberSaveable(id) { mutableStateOf("") }
    var mapDay by rememberSaveable { mutableStateOf<String?>(null) }
    fun child(kind:String,row:JSONObject)=open(TravelTarget(if(kind in setOf("place","travel_map"))null else id,kind,row.getString("id")))
    fun form(kind:TravelEdit,extra:JSONObject=travelForm(data,kind))=model.start(kind,extra)
    val positions = choices.keys.associateWith { page ->
        key(page) { androidx.compose.foundation.lazy.rememberLazyListState() }
    }
    LazyColumn(state = positions.getValue(tab), contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        item{
            trip?.let {
                val dates = "${it.getString("starts_on")} 至 ${it.getString("ends_on")}"
                com.shadow.app.ShadowCard(padding = 14.dp) {
                    Text(dates, style = MaterialTheme.typography.titleMedium)
                    if (data.zone != java.time.ZoneId.systemDefault()) DataCaption(data.zone.id)
                    discussion()
                }
            }
            if (trip == null) ShadowTabs(choices, tab, { savedTab = it })
            else {
                FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    choices.forEach { (key, label) ->
                        ShadowFilterChip(tab == key, { savedTab = key }, compact = true,
                            label = { Text(label, style = MaterialTheme.typography.labelMedium) })
                    }
                }
                HorizontalDivider(Modifier.padding(top = 4.dp), thickness = .5.dp)
            }
        }
        when(tab){
            "trips"->{
                if(TravelEdit.Trip.cap in caps)item{TravelButton("创建旅程"){form(TravelEdit.Trip)}}
                val grouped = data.rows("trips").groupBy { row ->
                    val zone = row.travelText("time_zone")?.let { runCatching { java.time.ZoneId.of(it) }.getOrNull() } ?: data.zone
                    val today = LocalDate.now(zone).toString()
                    when { today < row.getString("starts_on") -> "即将出发"; today > row.getString("ends_on") -> "过往旅程"; else -> "旅途中" }
                }
                for (phase in listOf("旅途中", "即将出发", "过往旅程")) {
                    val trips = grouped[phase] ?: continue
                    item { TravelHeading("$phase · ${trips.size}") }
                    val sorted = if (phase == "过往旅程") trips.sortedByDescending { it.getString("ends_on") } else trips.sortedBy { it.getString("starts_on") }
                    items(sorted,key = { it.getString("id") }) { row ->
                        val from = LocalDate.parse(row.getString("starts_on"))
                        val to = LocalDate.parse(row.getString("ends_on"))
                        val duration = to.toEpochDay() - from.toEpochDay() + 1
                        com.shadow.app.ShadowCard(onClick = { open(TravelTarget(row.getString("id"))) },padding = 14.dp) {
                            Text(row.getString("title"), style = MaterialTheme.typography.titleLarge)
                            Text("$from 至 $to", style = MaterialTheme.typography.bodyMedium)
                            DataCaption(listOfNotNull("$duration 天", row.travelText("time_zone")).joinToString(" · "))
                        }
                    }
                }
                if(data.rows("trips").isEmpty())item{ShadowEmptyState(Mark.Travel, "暂无可见旅程。")}
                if(data.rows("trips").size==50)item{Text("当前展示最近的 50 趟旅程，较早旅程可从行程记录或已有卡片打开。")}
            }
            "places"->{
                if(TravelEdit.Place.cap in caps)item{TravelButton("收藏地点"){form(TravelEdit.Place)}}
                if(TravelEdit.Map.cap in caps)item{TravelButton("创建主题地图"){form(TravelEdit.Map)}}
                for((section,kind) in listOf("maps" to "travel_map","places" to "place")){
                    item{TravelHeading(if(kind=="place")"地点" else "主题地图")}
                    if(kind=="place")item{
                        ShadowSearchBar(placeQuery, { placeQuery = it.take(200) }, "搜索名称、地址或标签")
                        ShadowFilterChip(favorites,{favorites=!favorites},label={Text("仅喜欢的地点")})
                    }
                    val visible=data.rows(section).filter{kind!="place" || travelPlaceMatches(it,placeQuery,favorites)}
                    items(visible){r->
                        val detail = if (kind=="place") listOfNotNull(r.travelText("address"), travelPlaceTags(r).joinToString(" · ").ifBlank { null }).joinToString("\n")
                            else listOfNotNull(r.travelText("description"), r.optJSONArray("items")?.let { "${it.length()} 个地点" }).joinToString(" · ")
                        ItineraryLine(null, if(kind=="place" && r.optBoolean("favorite")) "喜欢的地点" else travelKindLabels.getValue(kind),
                            travelTitle(kind,r),detail) { child(kind,r) }
                    }
                    if(kind=="place"&&visible.isEmpty())item{ShadowEmptyState(Mark.Travel, "没有符合条件的收藏地点。")}
                }
            }
            "map"->{
                if(id!=null&&data.rows("day_plans").isNotEmpty())item{
                    val dates=data.rows("day_plans").associate{it.getString("id") to it.getString("plan_date")}
                    TravelTabs(mapOf("all" to "全部日期")+dates,mapDay?:"all"){mapDay=it.takeUnless{v->v=="all"}}
                }
                item(key = "travel-map"){ val layer=remember(data,mapDay){
                    val day=mapDay?.let{k->data.rows("day_plans").find{it.getString("id")==k}}
                    if(day==null)travelLayer(data) else travelLayer(data.copy(target=TravelTarget(id,"day_plan",day.getString("id"))))
                }
                    LifeTravelMap(layer,{pin->if(!model.offline) {
                        if(pin.kind=="visit")fact(pin.kind,pin.id,pin.parent) else open(TravelTarget(null,"place",pin.id))
                    }},if(TravelEdit.Place.cap in caps)({p->form(TravelEdit.Place,JSONObject().put("lat",p.lat).put("lon",p.lon))})else null,online=!model.offline,day=mapDay)
                }
                for((section,kind)in listOf("tracks" to "track","visits" to "visit")){
                    item{TravelHeading(travelKindLabels.getValue(kind))}
                    items(data.rows(section)){row->
                        if(model.offline)Text(travelTitle(kind,row)) else TravelButton(travelTitle(kind,row)){
                            if(kind=="visit")fact(kind,row.getString("id"),row.travelText("trip_id"))
                            else open(TravelTarget(row.getString("trip_id"),kind,row.getString("id")))
                        }
                    }
                }
            }
            "plan"->{
                val events = travelItinerary(data)
                val byDay = events.groupBy { it.day }
                val start = trip?.travelText("starts_on")?.let(LocalDate::parse)
                val end = trip?.travelText("ends_on")?.let(LocalDate::parse)
                val scheduledDays = if (start != null && end != null) (end.toEpochDay() - start.toEpochDay() + 1).toInt() else 0
                val outsideTrip = byDay.keys.filterNotNull().filter { start == null || end == null || it !in start..end }
                val chosen = dayKey.takeIf(String::isNotEmpty)?.let { runCatching { data.tripDate(it) }.getOrNull() }
                val selectedDay = dayKey.takeIf { key -> key.isNotEmpty() &&
                    (chosen != null || byDay.keys.any { (it?.toString() ?: "undated") == key }) }
                if (scheduledDays > 0 || byDay.size > 1) item("itinerary-dates") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item("all") {
                            ShadowFilterChip(selectedDay == null, { dayKey = "" }, { Text("全程") })
                        }
                        items(scheduledDays.coerceAtLeast(0), key = { index -> "trip-day-$index" }) { index ->
                            val date = requireNotNull(start).plusDays(index.toLong())
                            ShadowFilterChip(date.toString() == selectedDay, { dayKey = date.toString() }, { Text("${date.monthValue}/${date.dayOfMonth}") })
                        }
                        items(outsideTrip, key = { it.toString() }) { date ->
                            ShadowFilterChip(date.toString() == selectedDay, { dayKey = date.toString() }, { Text("${date.monthValue}/${date.dayOfMonth}") })
                        }
                        if (null in byDay) item("undated") {
                            ShadowFilterChip(selectedDay == "undated", { dayKey = "undated" }, { Text("未定日期") })
                        }
                    }
                }
                val formDay = chosen ?: travelFormDate(data)
                val editableDay = selectedDay == null || chosen != null
                val actions = if (edit) buildList {
                    if (editableDay && TravelEdit.Day.cap in caps) add(LifeShortcut(Mark.Travel, "安排停留") { form(TravelEdit.Day, travelForm(data, TravelEdit.Day, formDay)) })
                    if ("travel.add_reservation" in caps) add(LifeShortcut(Mark.Travel, "添加预订") { book(null) })
                    if ("travel.record_visit" in caps) add(LifeShortcut(Mark.Travel, "记录到访") { visit(chosen?.let(LocalDate::parse)) })
                } else emptyList()
                val extras = if (edit) buildList {
                    if (editableDay && TravelEdit.Segment.cap in caps) add(LifeShortcut(Mark.Travel, "添加交通路段") { form(TravelEdit.Segment, travelForm(data, TravelEdit.Segment, formDay)) })
                    if (editableDay && TravelEdit.Destination.cap in caps) add(LifeShortcut(Mark.Travel, "设置当日目的地") { form(TravelEdit.Destination, travelForm(data, TravelEdit.Destination, formDay)) })
                    if (TravelEdit.CorrectTrip.cap in caps && trip != null) add(LifeShortcut(Mark.Quick, "调整旅程名称或日期") {
                        form(TravelEdit.CorrectTrip, JSONObject().put("date", trip.getString("starts_on")).put("end", trip.getString("ends_on"))
                            .put("revision", trip.getInt("revision")).put("zone", trip.getString("time_zone"))
                            .put("title", trip.getString("title")).put("note", trip.travelText("note")))
                    })
                } else emptyList()
                if (actions.size == 1) item {
                    val action = actions.single()
                    Button(onClick = action.open) {
                        com.shadow.app.MarkIcon(action.mark, Modifier.size(17.dp), LocalContentColor.current)
                        Spacer(Modifier.width(6.dp))
                        Text(action.title)
                    }
                } else if (actions.isNotEmpty()) item { LifeActionPanel(actions.first(), actions.drop(1)) }
                if (extras.isNotEmpty()) item {
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { expanded = true }) { Text("更多行程操作") }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            for (action in extras) DropdownMenuItem(text = { Text(action.title) }, onClick = {
                                expanded = false
                                action.open()
                            })
                        }
                    }
                }
                for (section in listOf("connections","destinations")) data.errors[section]?.let { item { Text(it) } }
                if (events.isEmpty() || chosen != null && byDay.keys.none { it.toString() == chosen }) item {
                    ShadowEmptyState(Mark.Travel, if (chosen == null) "尚未安排行程或记录到访。" else "所选日期还没有安排行程或记录到访。")
                }
                for ((date, entries) in byDay) {
                    if (selectedDay != null && (date?.toString() ?: "undated") != selectedDay) continue
                    item { TravelHeading(date?.toString() ?: "日期未记录") }
                    items(entries) { event ->
                        val record = event.id
                        val navigate: (() -> Unit)? = if (model.offline || record == null) null else when(event.kind) {
                            "connection", "day_plan" -> ({ open(TravelTarget(id,event.kind,record)) })
                            else -> ({ fact(event.kind,record,id) })
                        }
                        ItineraryLine(event.time?.format(itineraryTime),event.category,event.title,event.detail,navigate)
                    }
                }
                if (data.rows("plan_versions").isNotEmpty() || data.rows("my_runs").isNotEmpty() ||
                    (edit && TravelEdit.Publish.cap in caps && data.rows("day_plans").isNotEmpty())) item{TravelHeading("计划版本与个人行程")}
                if(edit && TravelEdit.Publish.cap in caps && data.rows("day_plans").isNotEmpty())item{TravelButton("保存计划版本"){form(TravelEdit.Publish)}}
                for((section,kind)in listOf("plan_versions" to "version","my_runs" to "run"))items(data.rows(section)){r->TravelButton(travelTitle(kind,r)){child(kind,r)}}
            }
            "bags"->{
                val list=data.workspace.optJSONObject("checklist")
                if(edit && TravelEdit.Check.cap in caps)item{TravelButton("添加行李"){form(TravelEdit.Check)}}
                if(list!=null){
                    item { BagProgress(list.travelRows("items")) }
                    if(!model.offline)item{TravelButton("打开行李清单"){child("checklist",list)}}
                    items(list.travelRows("items"), key = { "bag-" + it.getString("id") }) { row ->
                        val id = row.getString("id")
                        val updating = model.inlineItem == id
                        TravelBagRow(row, edit && TravelEdit.Check.cap in caps && model.inlineItem == null, remove = {
                            model.startAndSubmit(TravelEdit.Check, travelForm(data, TravelEdit.Check).put("item", id).put("remove", true))
                        }, pendingState = model.inlineState.takeIf { updating }) { state ->
                            model.startAndSubmit(TravelEdit.Check, travelForm(data, TravelEdit.Check).put("item", id).put("state", state))
                        }
                        if (updating) TravelInlineStatus(model)
                    }
                }else item{ShadowEmptyState(Mark.Travel, "暂无行李清单。")}
            }
            "diary"->{
                if(TravelEdit.Diary.cap in caps)item{TravelButton("写旅记"){form(TravelEdit.Diary)}}
                data.errors["diary"]?.let{item{Text(it)}}
                items(data.rows("diary")){r->
                    ItineraryLine(r.getString("local_day"),"旅记",r.getString("body").take(120),
                        r.optJSONArray("refs")?.takeIf { it.length()>0 }?.let { "${it.length()} 份关联材料" }) { child("diary",r) }
                }
                if(data.rows("diary_next").isNotEmpty())item{TravelButton("更多旅记",model::moreDiary)}
            }
            "money"->{
                item{TravelHeading("预订关联付款")}
                items(data.rows("reservations").filter{!it.isNull("fare_entry_id")}){r->TravelButton(r.getString("title")){fact("money_entry",r.getString("fare_entry_id"),null)}}
                item{TravelHeading("旅程外币账目")}
                data.errors["foreign"]?.let{item{Text(it)}}
                items(data.rows("foreign")){r->TravelButton(listOfNotNull(r.travelText("occurred_on"),r.travelText("counterparty"),
                    lifeMoneyText(r.getString("amount"),r.getString("currency"))).joinToString(" · ")){fact("money_entry",r.getString("record_id"),null)}}
                if(data.rows("foreign").size==100)item{Text("当前显示最近 100 笔外币记录。")}
                if(!model.offline && "travel.rail_ticket" in caps && "library.records" in caps)item{TravelTicketPicker(model,book,library)}
            }
            "offline"->{
                if(!model.offline && "travel.export" in caps)item{TravelButton("导出离线行程单、日历或轨迹",export)}
                if(!model.offline && data.role(model.owner!!.subjectId)=="owner")item{
                    Text("离线行程单包含每日停留、预订时间、交通、行李和地图，可在断网时从旅行首页打开。")
                    TravelButton("保存当前离线行程单"){model.saveOffline()}
                    if(model.savedTrips.any { it.first==id })TravelButton("移除离线行程单"){model.saveOffline(true)}
                }
            }
        }
    }
}
