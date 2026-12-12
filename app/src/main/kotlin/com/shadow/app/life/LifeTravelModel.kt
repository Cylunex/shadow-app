package com.shadow.app.life

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

internal class LifeTravelModel(application: Application,private val saved: SavedStateHandle): AndroidViewModel(application) {
    private val app = application as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    private val files = TravelOffline(app)
    val target = TravelTarget(saved["trip"],saved["kind"],saved["id"])
    var data by mutableStateOf<TravelData?>(null); private set
    var owner by mutableStateOf<ProductSession?>(null); private set
    var edit by mutableStateOf(saved.get<String>("form")?.let(TravelEdit::valueOf)); private set
    var form by mutableStateOf(JSONObject(saved.get<String>("fields") ?: "{}")); private set
    var busy by mutableStateOf(false);private set
    var receipt by mutableStateOf<JournalSubmission?>(null); private set
    var status by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var offline by mutableStateOf(false); private set
    var savedTrips by mutableStateOf(emptyList<Pair<String,String>>());private set
    var offlineAllowed by mutableStateOf(false);private set
    var result by mutableStateOf<TravelTarget?>(null);private set
    var command by mutableStateOf(saved.get<String>("command"));private set
    var ticket by mutableStateOf<JSONObject?>(null);private set
    var library by mutableStateOf<CollectionPage?>(null);private set
    val draftChanged get() = edit != null && form.toString() != saved.get<String>("initialTravelForm")

    val inlineItem: String? get() = when (edit) {
        TravelEdit.Check -> form.travelText("item")?.takeIf { form.has("state") || form.optBoolean("remove") }
        TravelEdit.Day -> form.travelText("move") ?: form.travelText("removeStop")
        TravelEdit.Outcome -> form.travelText("stop")
        else -> null
    }
    val inlineState: String? get() = form.travelText("state").takeIf {
        (command != null || busy) && receipt?.status !== JournalStatus.FAILED
    }

    val canDismissInline get() = inlineItem != null && !busy &&
        (receipt?.status == JournalStatus.FAILED || command == null && error != null)

    fun dismissInlineFailure() {
        if (!canDismissInline) return
        clear()
        resume()
    }

    private var loading: Job?=null
    private var watching:Job?=null
    private var secondary:Job?=null
    private suspend fun fetch(account:ProductSession,path:String)=travelFetch(app,account,path)
    private suspend fun load(account:ProductSession,target:TravelTarget)=travelLoad(target,account.subjectId){ fetch(account,it) }

    fun resume() {
        loading?.cancel()
        val initialLoad = data == null
        if (initialLoad) busy = true
        if (edit == null) error = null
        loading=viewModelScope.launch {
            try {
                val session=withContext(Dispatchers.IO){ store.active() }
                if (session == null || session.accountId != saved.get<String>("owner") || session.subjectId != saved.get<String>("subject") ||
                    session.generation != saved.get<Long>("generation")) {
                    watching?.cancel(); secondary?.cancel()
                    owner = null; data = null; receipt = null; ticket = null; library = null; savedTrips = emptyList()
                    error("生活账号已切换，请重新打开旅行。")
                }
                owner=session
                if (!initialLoad && (busy || edit != null)) {
                    if (command != null && watching?.isActive != true && !busy) watch(session)
                    return@launch
                }
                try {
                    val latest = load(session, target)
                    if (edit == null || initialLoad) { data = latest; offline = false; offlineAllowed = false }
                }
                catch(cancel:CancellationException){throw cancel}
                catch(failure:Exception){
                    val message=travelError(failure)
                    offlineAllowed=message.contains("读取中断") || message.contains("暂时无法连接")
                    if (!offlineAllowed) data = null
                    if(!offlineAllowed && target.tripId!=null && (message.contains("无权")||message.contains("已不存在")))
                        withContext(Dispatchers.IO){ files.remove(session,target.tripId) }
                    throw failure
                } finally {
                    savedTrips=withContext(Dispatchers.IO){ files.list(session) }
                }
                val place=saved.get<String>("plannedPlace")
                if(place!=null && saved.get<Boolean>("usedPlace")!=true && edit==null && command==null){
                    val current=requireNotNull(data)
                    check(target.kind==null && target.tripId!=null && TravelEdit.Day.cap in current.caps && current.role(session.subjectId) in setOf("owner","editor"))
                    val selected=load(session,TravelTarget(null,"place",travelId(place))).exact("place",place)
                    val initial=travelForm(current,TravelEdit.Day).put("place",place).put("title",selected.getString("name"))
                    saved["usedPlace"]=true;edit=TravelEdit.Day;saved["form"]=TravelEdit.Day.name;set(initial)
                    saved["initialTravelForm"] = initial.toString()
                }
                watch(session)
            } catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){error=travelError(e)}
            finally{if (initialLoad) busy=false}
        }
    }
    fun showOffline() {
        val session=owner ?: return
        if(!offlineAllowed||busy||target.tripId==null)return
        launch { data=withContext(Dispatchers.IO){ files.open(session,target) };offline=true;error=null }
    }
    fun saveOffline(remove:Boolean=false) {
        val session=owner ?: return
        val current=data ?: return
        launch {
            withContext(Dispatchers.IO){ if(remove)files.remove(session,requireNotNull(target.tripId)) else files.save(session,current) }
            savedTrips=withContext(Dispatchers.IO){ files.list(session) }
            status=if(remove)"已移除离线行程单" else "已保存这趟旅程的离线行程单"
        }
    }
    private fun launch(block:suspend ()->Unit) {
        if(busy)return
        busy=true;error=null
        secondary=viewModelScope.launch {
            try{block()}catch(cancel:CancellationException){throw cancel}catch(e:Exception){error=travelError(e)}finally{busy=false}
        }
    }
    fun moreDiary() {
        val account=owner ?: return;val current=data ?: return
        val next=current.rows("diary_next").firstOrNull()?.getInt("offset") ?: return
        launch {
            val page=fetch(account,"/api/travel/diary?trip_id=${target.tripId}&limit=50&offset=$next")
            val rows=page.travelRows("items");val old=current.rows("diary")
            check(rows.size<=50 && (old+rows).distinctBy { it.getString("id") }.size==old.size+rows.size){"旅记已变化，请刷新。"}
            val after=page.travelText("next_offset")?.toInt()
            check(after==null || (rows.isNotEmpty() && after==next+rows.size))
            data=current.copy(extras=current.extras+mapOf("diary" to old+rows,"diary_next" to after?.let { listOf(JSONObject().put("offset",it)) }.orEmpty()))
        }
    }
    suspend fun diaryMaterials(day:String,cursor:String?=null):TravelDiaryMaterials{
        val active=requireNotNull(owner);val current=requireNotNull(data)
        check(!offline && "life.capture_workspace" in current.caps && edit==TravelEdit.Diary)
        val date=java.time.LocalDate.parse(current.tripDate(day))
        val result=travelDiaryMaterials(captureRead(app,active,captureDatePath(date,current.zone,cursor)),date,current.zone)
        check(active==owner && command==null && edit==TravelEdit.Diary && form.travelText("date")==day){"旅记日期或账号已变化。"}
        return result
    }
    fun reuseBags(source: String) {
        val session = owner ?: return
        val current = data ?: return
        if (offline || edit != TravelEdit.Check || command != null || form.has("item") ||
            TravelEdit.Check.cap !in current.caps || current.role(session.subjectId) !in setOf("owner", "editor")) return
        launch {
            val titles = reusableBagTitles(current, source) { fetch(session, it) }
            if (data !== current || edit != TravelEdit.Check || owner != session || command != null) return@launch
            val draft = listOfNotNull(form.travelText("title")?.trimEnd(), titles.joinToString("\n")).joinToString("\n")
            check(draft.length <= 60_000) { "请先精简草稿再复用其他清单。" }
            field("title", draft)
        }
    }
    fun searchTickets(query:String,cursor:String?=null) {
        val account=owner ?: return
        val old=if(cursor!=null)library?.rows.orEmpty() else emptyList()
        launch {
            val section=LifeCollection.Library
            val page=section.page(fetch(account,section.path(query,cursor)),query)
            library=page.copy(rows=(old+page.rows).distinctBy { it.id });ticket=null
        }
    }
    fun inspectTicket(id:String) {
        val session=owner ?: return; val current=data ?: return
        launch {
            val json=fetch(session,"/api/travel/rail-ticket?trip_id=${target.tripId}&library_item_id=${travelId(id)}")
            check(json.getString("library_item_id")==id && json.getInt("library_revision")>0)
            check(json.travelRows("matched").all { match->current.rows("reservations").any { it.getString("id")==match.getString("id") } })
            ticket=json
        }
    }
    fun start(next:TravelEdit,initial:JSONObject=JSONObject()) {
        if (busy || offline || edit != null || command != null || next.cap !in data?.caps.orEmpty()) return
        edit=next;saved["form"]=next.name;set(initial);error=null;status=null;result=null
        saved["initialTravelForm"] = initial.toString()
    }
    fun startAndSubmit(next: TravelEdit, initial: JSONObject) {
        if (edit != null) return
        start(next, initial)
        if (edit == next) submit()
    }

    fun set(value:JSONObject) { if(command!=null)return;form=value;saved["fields"]=value.toString() }
    fun field(key:String,value:String)=set(JSONObject(form.toString()).put(key,value))
    fun clear(){
        if(busy)return
        watching?.cancel();command=null;receipt=null;edit=null;form=JSONObject();saved.remove<String>("fields");saved.remove<String>("form")
        saved.remove<String>("command");error=null
    }
    fun submit(){
        val current=data ?: return; val session=owner ?: return;val next=edit ?: return
        if(busy || offline || command!=null)return
        val payload=try{travelBuild(current,next,form,session.subjectId)}catch(e:Exception){error=travelError(e);return}
        val id=journalCommandId(UUID.randomUUID().toString())
        command=id;saved["command"]=id
        launch {
            try{
                if(next==TravelEdit.Ticket){
                    val previous=form.getJSONObject("ticket")
                    val fresh=fetch(session,"/api/travel/rail-ticket?trip_id=${target.tripId}&library_item_id=${travelId(previous.getString("library_item_id"))}")
                    check(fresh.travelRows("matched").isEmpty() && listOf("library_item_id","library_revision","quote","starts_at","origin","destination","service_number","confirmation_code")
                        .all { fresh.opt(it)==previous.opt(it) }) { "铁路确认材料或关联预订发生变化，请重新核对。" }
                }
                store.enqueue(session,id,payload)
            }finally{watch(session)}
        }
    }
    fun retry(){
        val session=owner ?: return;val id=command ?: return
        launch { if(receipt?.status==JournalStatus.COMMITTED) verify(session,id) else store.retry(session,id) }
    }
    private fun watch(session:ProductSession){
        val id=command ?: return
        watching?.cancel()
        watching=viewModelScope.launch{
            store.submission(session,id).catch { error="无法读取本次同步状态。" }.collect { row->
                if(owner!=session||id!=command)return@collect
                receipt=row
                if(row==null){command=null;saved.remove<String>("command")}
                if(row?.status==JournalStatus.COMMITTED)try{verify(session,id)}catch(cancel:CancellationException){throw cancel}catch(e:Exception){error=travelError(e)}
            }
        }
    }
    private suspend fun verify(session:ProductSession,id:String){
        val next=requireNotNull(edit)
        val ack=withContext(Dispatchers.IO){
            app.checkLifeAccount(session)
            val db=requireNotNull(app.database.commands().command(id));check(db.accountId==session.accountId&&db.subjectId==session.subjectId&&db.state=="committed")
            JSONObject(app.queue.receiptBody(db))
        }
        check(ack.getString("command_id")==id && ack.getString("status")=="committed" && ack.getString("capability")==next.cap && ack.getString("protocol")=="shadow.execution-result")
        val actual=ack.getJSONObject("actual_values");val identity=travelId(actual.getString(next.key))
        val ref=ack.travelRows("resources").single { it.getString("type")==next.resource }
        check(ref.getInt("revision")>0 && (next==TravelEdit.Outcome || ref.getString("id")==identity))
        val child=when(next){
            TravelEdit.Ticket->TravelTarget(target.tripId,"reservation",identity)
            TravelEdit.Trip,TravelEdit.CorrectTrip->TravelTarget(identity)
            TravelEdit.Place->TravelTarget(null,"place",identity)
            TravelEdit.Map->TravelTarget(null,"travel_map",identity)
            TravelEdit.Day->TravelTarget(target.tripId,"day_plan",identity)
            TravelEdit.Check->TravelTarget(target.tripId,"checklist",identity)
            TravelEdit.Segment->TravelTarget(target.tripId,"trip_segment",identity)
            TravelEdit.Diary->TravelTarget(target.tripId,"diary",identity)
            TravelEdit.Publish->TravelTarget(target.tripId,"version",identity)
            TravelEdit.Run->TravelTarget(target.tripId,"run",identity)
            TravelEdit.Connection->TravelTarget(target.tripId,"connection",identity)
            TravelEdit.Outcome->TravelTarget(target.tripId,"run",form.getString("run"))
            TravelEdit.Destination->TravelTarget(target.tripId)
        }
        if(actual.has("trip_id"))check(actual.getString("trip_id")==child.tripId)
        if(next in setOf(TravelEdit.Day,TravelEdit.Check,TravelEdit.Map,TravelEdit.Place) && form.travelText("base")!=null)check(identity==form.getString("base"))
        val updated=load(session,child)
        child.kind?.let { kind->val row=updated.exact(kind,requireNotNull(child.id))
            if(next!=TravelEdit.Outcome && row.has("revision"))check(row.getInt("revision")>=ref.getInt("revision"))
            if(next==TravelEdit.Outcome) check(row.travelRows("outcomes").any { it.getString("stop_id")==identity && it.getString("state")==form.getString("state") })
        }
        if(next==TravelEdit.CorrectTrip)check(identity==target.tripId && requireNotNull(updated.trip).getInt("revision")>=ref.getInt("revision"))
        if(next==TravelEdit.Destination)check(updated.rows("destinations").any { it.getString("on_date")==form.getString("date")&&it.travelText("place_id")==form.getString("place") })
        val latest = if (target == child) updated else load(session, target)
        if (owner != session || command != id) return
        data = latest
        command=null;saved.remove<String>("command");saved.remove<String>("form");saved.remove<String>("fields")
        edit=null;receipt=null;result=child;status="已保存并回读";error=null
    }
}
