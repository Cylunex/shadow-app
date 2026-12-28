package com.shadow.app.life

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.CaptureAppPermissions
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private fun captureIssue(e:Exception)=e.message?.takeIf{it.any{c->c.code>127}} ?: "采集记录暂时不可用，请重新读取。"

internal class LifeCaptureModel(application:Application,private val saved:SavedStateHandle):AndroidViewModel(application){
    val app=application as ShadowApp
    private val store=AndroidLifeJournalStore(app)
    val zone:ZoneId=ZoneId.systemDefault()
    val target=saved.get<String>("kind")?.let{CapturePage(it,requireNotNull(saved.get<String>("id")))}
    val landingTab = saved.get<String>("featureTab")?.takeIf { it in captureFeatureTabs } ?: "recordings"
    var day by mutableStateOf(saved.get<String>("day")?.let(LocalDate::parse)?:LocalDate.now(zone));private set
    var owner by mutableStateOf<ProductSession?>(null);private set
    var caps by mutableStateOf(emptySet<String>());private set
    var workspace by mutableStateOf<JSONObject?>(null);private set
    var activity by mutableStateOf<JSONObject?>(null);private set
    var policy by mutableStateOf<JSONObject?>(null);private set
    var insights by mutableStateOf<JSONObject?>(null);private set
    var record by mutableStateOf<JSONObject?>(null);private set
    var issue by mutableStateOf<String?>(null);private set
    var partial by mutableStateOf<Map<String,String>>(emptyMap());private set
    var receipt by mutableStateOf<JournalSubmission?>(null);private set
    var edit by mutableStateOf(saved.get<String>("edit")?.let(CaptureEdit::valueOf));private set
    var fields by mutableStateOf(JSONObject(saved.get<String>("fields")?:"{}"));private set
    private var initialFields = saved.get<String>("initialFields")
    val draftChanged get() = edit != null && command == null && fields.toString() != initialFields
    var command by mutableStateOf(saved.get<String>("command"));private set
    var message by mutableStateOf<String?>(null);private set
    var paymentReceipt by mutableStateOf<CapturePaymentResult?>(null);private set
    var removed by mutableStateOf(false);private set
    var busy by mutableStateOf(false);private set
    private var paging:Job?=null;private var reading:Job?=null;private var watch:Job?=null;private var write:Job?=null
    private suspend fun get(account:ProductSession,path:String)=captureRead(app,account,path)
    private val query get()="date=$day&time_zone=${Uri.encode(zone.id)}"
    private suspend fun exact(account:ProductSession,t:CapturePage):JSONObject{
        if(t.kind=="activity_capture"||"life.capture_record" in caps)return t.read(get(account,t.path))
        check(saved.get<String>("day")!=null){"当前服务需要从采集当天重新打开。"}
        var before:String?=null;val seen=mutableSetOf<String>()
        do{
            val w=get(account,captureDatePath(day,zone,before))
            val key=if(t.kind=="recording")"recordings" else "orders"
            w.travelRows(key).singleOrNull{it.getString("id")==t.id}?.let{return it}
            before=if(t.kind=="recording")w.travelText("recordings_next_before_id")else null
            check(before==null||seen.add(before))
        }while(before!=null)
        error("原始采集已不存在或当前账号不可见。")
    }
    fun resume() {
        if (loadingInitial || refreshing || busy) return
        load(showProgress = true)
    }

    fun onForeground() {
        if (!refreshing && reading?.isActive != true) {
            if(edit==null && command==null && target?.kind in setOf("activity_capture","capture_order")) {
                record=null
                message=null
            }
            load(showProgress = false)
        }
    }

    private var orderReadVersion = 0L
    suspend fun refreshOrderProgress(account:ProductSession) {
        if (owner!=account || reading?.isActive==true || paging?.isActive==true || busy || edit!=null) return
        val date=day
        val version = ++orderReadVersion
        try {
            val latest=get(account,captureDatePath(date,zone))
            if (version==orderReadVersion && owner==account && date==day && !busy && reading?.isActive!=true && paging?.isActive!=true) {
                val current=workspace
                workspace=if(current==null) latest else JSONObject(current.toString())
                    .put("image_materials",latest.optJSONArray("image_materials"))
                    .put("ungrouped_payments",latest.optJSONArray("ungrouped_payments"))
                    .put("orders",latest.optJSONArray("orders"))
            }
        } catch(e:CancellationException) { throw e } catch(e:Exception) {
            if (version==orderReadVersion && owner==account && !e.isTemporaryLifeReadFailure()) {
                workspace=null
                issue=captureIssue(e)
            }
        }
    }

    fun ownerChanged() = load(showProgress = false)

    var loadingInitial by mutableStateOf(false); private set
    var refreshing by mutableStateOf(false); private set
    private fun load(showProgress: Boolean) {
        orderReadVersion++
        reading?.cancel()
        loadingInitial = if (target == null) workspace == null else record == null && !removed
        refreshing = showProgress && !loadingInitial
        val initialLoad = owner == null
        if (showProgress || initialLoad) issue = null
        reading=viewModelScope.launch{
            try{
                val account=withContext(Dispatchers.IO){store.active()}
                if (account == null || account.accountId != saved.get<String>("owner") || account.subjectId != saved.get<String>("subject") ||
                    account.generation != saved.get<Long>("generation")) {
                    paging?.cancel(); watch?.cancel(); write?.cancel(); busy = false
                    owner = null; record = null; caps = emptySet(); workspace = null; paymentReceipt = null
                    activity = null; policy = null; insights = null; partial = emptyMap(); receipt = null
                    error("生活账号已切换，请重新打开采集。")
                }
                if (write?.isActive == true || paging?.isActive == true) return@launch
                if (!initialLoad && edit != null && watch?.isActive == true) return@launch
                issue = null
                withContext(Dispatchers.IO) { app.checkLifeAccount(account) }
                owner = account
                val c=get(account,"/api/capabilities");check(c.getString("subject_id")==account.subjectId)
                caps=c.travelRows("capabilities").map{it.getString("name")}.toSet()
                if(target==null)readDaily(account)else try{record=exact(account,target)}catch(e:IllegalStateException){
                    if((command!=null && edit in setOf(CaptureEdit.DeleteRecording,CaptureEdit.DeleteActivity) || removed) && e.message=="这条生活记录已不存在。")record=null else throw e
                }
                withContext(Dispatchers.IO){app.checkLifeAccount(account)};owner=account
                if (watch?.isActive != true) observe(account)
            }catch(e:CancellationException){throw e}catch(e:Exception){
                if (!e.isTemporaryLifeReadFailure()) {
                    record=null;workspace=null;caps=emptySet();message=null
                }
                issue=captureIssue(e)
            }
            finally {
                if (isActive) {
                    loadingInitial = false
                    refreshing = false
                }
            }
        }
    }
    private suspend fun readDaily(account:ProductSession){
        check("life.capture_workspace" in caps){"当前账号无权查看采集。"}
        val latest=restorePages(account,true,get(account,captureDatePath(day,zone)))
        activity=null
        policy=null
        insights=null
        partial=emptyMap()
        workspace=latest
        when(edit){
            CaptureEdit.Policy->readSection(account,latest,"recordings")
            CaptureEdit.Goal->readSection(account,latest,"reviews")
            else->Unit
        }
    }

    // Keep the extra queries tied to a visible tab. Changing the date, owner or
    // workspace invalidates both successful reads and in-flight requests.
    suspend fun readSection(account:ProductSession, snapshot:JSONObject, section:String){
        val (name,capability,path)=when(section){
            "activities"->Triple("activities","life.activities","/api/life/activities?$query&limit=50")
            "recordings"->Triple("policy","life.capture_policy","/api/life/capture/policy")
            "reviews"->Triple("insights","life.capture_insights","/api/life/capture/insights?$query&period=day")
            else->return
        }
        if(capability !in caps || when(section) {
            "activities"->activity!=null
            "recordings"->policy!=null
            else->insights!=null
        })return
        fun current()=workspace===snapshot && account==owner && capability in caps
        try{
            val data=get(account,path)
            if(!current())return
            val loaded=if(name=="activities")restorePages(account,false,data) else data
            if(!current())return
            partial=partial-name
            when(name){
                "activities"->activity=loaded
                "policy"->policy=loaded
                "insights"->insights=loaded
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){if(current())partial=partial+(name to captureIssue(e))}
    }
    fun chooseDay(date:LocalDate) {
        if (command != null || edit != null || loadingInitial || refreshing || busy || day == date) return
        saved.remove<Int>("recordingPages")
        saved.remove<Int>("activityPages")
        day = date
        workspace = null
        activity = null
        insights = null
        partial = emptyMap()
        saved["day"] = date.toString()
        resume()
    }

    private fun depthKey(recordings: Boolean) = if (recordings) "recordingPages" else "activityPages"

    private suspend fun nextPage(account: ProductSession, recordings: Boolean, source: JSONObject): JSONObject? {
        val key = if (recordings) "recordings" else "items"
        val cursorKey = if (recordings) "recordings_next_before_id" else "next_before_id"
        val cursor = source.travelText(cursorKey) ?: return null
        val path = if (recordings) captureDatePath(day, zone, cursor)
            else "/api/life/activities?$query&limit=50&before_id=${travelId(cursor)}"
        val next = get(account, path)
        val rows = source.travelRows(key) + next.travelRows(key)
        check(rows.distinctBy { it.getString("id") }.size == rows.size && next.travelText(cursorKey) != cursor) {
            "记录分页有变化，请重新读取。"
        }
        return JSONObject(source.toString()).put(key, JSONArray(rows)).put(cursorKey, next.opt(cursorKey) ?: JSONObject.NULL)
    }

    private suspend fun restorePages(account: ProductSession, recordings: Boolean, first: JSONObject): JSONObject {
        val key = depthKey(recordings)
        val requested = saved.get<Int>(key) ?: 1
        var count = 1
        var page = first
        while (count < requested) {
            try { page = nextPage(account, recordings, page) ?: break }
            catch (e:CancellationException) { throw e }
            catch (e:Exception) { issue = captureIssue(e); break }
            count++
        }
        saved[key] = count
        return page
    }

    fun more(recordings: Boolean) {
        val account = owner ?: return
        val first = (if (recordings) workspace else activity) ?: return
        if (busy || reading?.isActive == true) return
        busy = true
        issue = null
        paging = viewModelScope.launch {
            try {
                val page = nextPage(account, recordings, first) ?: return@launch
                app.checkLifeAccount(account)
                if (recordings) workspace = page else activity = page
                val key = depthKey(recordings)
                saved[key] = (saved.get<Int>(key) ?: 1) + 1
            } catch (e:CancellationException) { throw e }
            catch (e:Exception) { issue = captureIssue(e) }
            finally { if (isActive) busy = false }
        }
    }

    private fun act(block:suspend()->Unit){
        if(busy)return;busy=true;issue=null
        write=viewModelScope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){issue=captureIssue(e)}finally{busy=false}}
    }
    fun begin(next:CaptureEdit,initial:JSONObject){
        if(busy||command!=null||next.cap !in caps || next==CaptureEdit.Classify && "life.projects" !in caps)return
        initialFields=initial.toString();saved["initialFields"]=initialFields
        edit=next;saved["edit"]=next.name;set(initial);issue=null;message=null
    }
    fun set(f:JSONObject){if(command!=null)return;fields=f;saved["fields"]=f.toString()}
    fun reset(){
        if(busy)return
        edit=null;command=null;receipt=null;issue=null;watch?.cancel();fields=JSONObject()
        initialFields=null
        for(key in listOf("edit","command","fields","initialFields"))saved.remove<String>(key)
    }
    fun save(){
        val account=owner?:return;val action=edit?:return
        if(busy||command!=null)return
        val draft = fields
        act {
            check(action.cap in caps && (action != CaptureEdit.Classify || "life.projects" in caps)) { "采集授权已变化。" }
            val ruleAcceptsRevision = action != CaptureEdit.Rule ||
                captureRuleAcceptsRevision(get(account, "/api/capabilities/${action.cap}"))
            val payload = captureBody(action, if (action == CaptureEdit.Policy) policy else record, draft, day, zone, ruleAcceptsRevision)
            val id = journalCommandId(UUID.randomUUID().toString())
            command = id
            saved["command"] = id
            try {
                if (action == CaptureEdit.Rule) withContext(Dispatchers.IO) {
                    val pkg = payload.input.getString("app_package")
                    if (!draft.optBoolean("local")) captureSetLocalAuto(app, account, payload.input, false)
                    CaptureAppPermissions.save(app, account, pkg, draft.optBoolean("shake") && CaptureAppPermissions.shake(app, account, pkg),
                        draft.optBoolean("screen") && CaptureAppPermissions.screen(app, account, pkg))
                }
                store.enqueue(account, id, payload)
            } finally {
                observe(account)
            }
        }
    }
    private fun observe(account:ProductSession){
        val id=command?:return
        watch?.cancel();watch=viewModelScope.launch{
            store.submission(account,id).catch{issue="无法读取本机同步状态。"}.collect{row->
                if(owner!=account||command!=id)return@collect
                receipt=row
                if(row==null){command=null;saved.remove<String>("command")}
                if(row?.status==JournalStatus.COMMITTED)try{verify(account,id)}catch(e:CancellationException){throw e}catch(e:Exception){issue=captureIssue(e)}
            }
        }
    }
    fun retry(){val a=owner?:return;val id=command?:return;act{if(receipt?.status==JournalStatus.COMMITTED)verify(a,id)else store.retry(a,id)}}
    private suspend fun verify(a:ProductSession,id:String){
        val action=requireNotNull(edit)
        val ack=withContext(Dispatchers.IO){app.checkLifeAccount(a);val db=requireNotNull(app.database.commands().command(id))
            check(db.subjectId==a.subjectId&&db.accountId==a.accountId&&db.state=="committed");JSONObject(app.queue.receiptBody(db))}
        check(ack.getString("protocol")=="shadow.execution-result"&&ack.getString("command_id")==id&&ack.getString("status")=="committed"&&ack.getString("capability")==action.cap)
        val actual=ack.getJSONObject("actual_values")
        var paymentMessage:String?=null
        var verifiedPayment:CapturePaymentResult?=null
        val refs=ack.travelRows("resources")
        if(target!=null){
            if (action != CaptureEdit.Archive) check(refs.any{it.getString("id")==target.id})
            if(action in setOf(CaptureEdit.DeleteRecording,CaptureEdit.DeleteActivity)){
                val failure=try{exact(a,target);null}catch(e:IllegalStateException){e}
                check(failure?.message=="这条生活记录已不存在。"){"删除已收讫，等待重新核对来源。"}
                removed=true;record=null
            }else{
            val r=exact(a,target)
            when(action){
                CaptureEdit.Transcript->{check(actual.getString("segment_id")==target.id&&r.getInt("revision")>fields.getInt("revision"))
                    if(r.getInt("revision")==fields.getInt("revision")+1) check(r.travelRows("spans")[fields.getInt("index")].getString("text")==fields.getString("text").trim())}
                CaptureEdit.Archive -> {
                    val libraryId = actual.getString("library_item_id")
                    check(r.getString("library_item_id") == libraryId &&
                        refs.any { it.getString("type") == "library_item" && it.getString("id") == libraryId }) {
                        "资料已收录，等待重新核对采集来源。"
                    }
                }
                CaptureEdit.Expense->{
                    val current=r.currentPayment()
                    paymentMessage=if(current!=null){
                        check(current.captureId==target.id && current.sourceId==r.getString("source_id"))
                        verifiedPayment=actual.paymentReceipt(current.captureId,current.sourceId)
                        null
                    }else if(!r.isNull("consumption_record_id"))"已关联原账" else "已保存材料，当前服务未确认入账。请打开完整详情重新采集。"
                }
                CaptureEdit.Visibility->check(r.getBoolean("assistant_excluded")==fields.getBoolean("excluded") && r.getInt("revision")>fields.getInt("revision"))
                CaptureEdit.Protect->check(r.getBoolean("protected")==actual.getBoolean("protected"))
                CaptureEdit.Retry->check(actual.getString("segment_id")==target.id)
                CaptureEdit.Classify->check(r.getInt("classification_revision")>fields.getInt("revision"))
                else->error("返回错误的采集对象。")
            }
            record=r
            }
        }else{
            readDaily(a)
            when(action){
                CaptureEdit.Manual->{
                    val source=refs.single{it.getString("type")=="activity_capture"}.getString("id")
                    val r=exact(a,CapturePage("activity_capture",source))
                    check(r.getString("source_id")==fields.getString("source_id") && r.getString("device_id")==fields.getString("device_id"))
                }
                CaptureEdit.Goal->{
                    val goal=actual.getString("goal_id");check(refs.any{it.getString("id")==goal})
                    val r=requireNotNull(insights).travelRows("goals").singleOrNull{it.getString("id")==goal}
                    if(fields.getBoolean("active"))check(r!=null&&r.getString("title")==fields.getString("title").trim()&&
                        r.getInt("target_minutes")==fields.getString("minutes").toInt()) else check(r==null)
                }
                CaptureEdit.Policy->{
                    val current=requireNotNull(policy);val revision=actual.getInt("revision")
                    check(current.getInt("revision")>=revision && revision==fields.getInt("revision")+1)
                    if(current.getInt("revision")==revision){
                        val expected=captureBody(action,JSONObject().put("revision",fields.getInt("revision")),fields,day,zone).input
                        val persisted=current.getJSONObject("policy")
                        for(k in persisted.keys())check(expected.get(k)==persisted.get(k)){"处理策略未能核对。"}
                    }
                }
                CaptureEdit.Cleanup->check(actual.getInt("cleaned")>=0 && actual.getInt("removed_audio_blobs")>=0)
                CaptureEdit.Rule->{
                    val rule=requireNotNull(workspace).travelRows("rules").single{it.getString("app_package")==fields.getString("app_package").trim()}
                    check(refs.any{it.getString("id")==rule.getString("id")&&it.getInt("revision")==rule.getInt("revision")} &&
                        rule.getString("source_account")==fields.getString("source_account").trim() && rule.getString("platform")==fields.getString("platform") &&
                        rule.getBoolean("enabled")==fields.getBoolean("enabled") && rule.getBoolean("auto_accounting")==fields.getBoolean("auto_accounting"))
                    withContext(Dispatchers.IO){
                        captureSetLocalAuto(app,a,rule,fields.optBoolean("local"))
                        CaptureAppPermissions.save(app,a,rule.getString("app_package"),fields.optBoolean("shake"),fields.optBoolean("screen"))
                    }
                }
                CaptureEdit.Review->check(requireNotNull(workspace).travelRows("reviews").any{it.getString("id")==actual.getString("review_id")})
                else->error("返回错误的采集对象。")
            }
        }
        if(owner!=a||command!=id)return
        paymentReceipt=verifiedPayment
        command=null;edit=null;receipt=null;fields=JSONObject();issue=null
        message=when{
            removed -> "已删除并核对来源"
            action==CaptureEdit.Cleanup -> "已清理 ${actual.getInt("cleaned")} 项，移除 ${actual.getInt("removed_audio_blobs")} 份原音"
            action==CaptureEdit.Expense -> paymentMessage
            else -> "已保存并回读"
        }
        for(key in listOf("command","edit","fields"))saved.remove<String>(key)
    }
}
