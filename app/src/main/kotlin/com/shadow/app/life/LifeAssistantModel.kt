package com.shadow.app.life

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.takeWhile
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

private fun Throwable?.isRetryableAssistantRead() = this is LifeConnectionUnavailable ||
    this is LifeHttpFailure && (status == 408 || status == 429 || status in 500..599)

internal class LifeAssistantModel(application: Application,private val saved: SavedStateHandle): AndroidViewModel(application) {
    private val app=application as ShadowApp
    private val store=AndroidLifeJournalStore(app)
    private val initialSection=saved.get<String>("page") ?: "threads"
    var section by mutableStateOf(saved.get<String>("section") ?: initialSection);private set
    val thread: String?=saved["thread"]
    var owner by mutableStateOf<ProductSession?>(null);private set
    var focusedMessage by mutableStateOf<JSONObject?>(null)
        private set
    var focusedEntry by mutableStateOf<JSONObject?>(null)
        private set
    var threads by mutableStateOf(emptyList<JSONObject>());private set
    var messages by mutableStateOf(emptyList<JSONObject>());private set
    var earlier by mutableStateOf<String?>(null);private set
    var runs by mutableStateOf(emptyList<JSONObject>());private set
    var run by mutableStateOf<AssistantRun?>(null);private set
    private var pendingAnswerRunId by mutableStateOf<String?>(null)
    private var persistedAnswerRunId: String? = null
    val pendingAnswer get() = run?.takeIf { it.id == pendingAnswerRunId }?.answer.orEmpty()
    var uncertain by mutableStateOf(saved.get<Boolean>("attempt")==true);private set
    var items by mutableStateOf(emptyList<JSONObject>());private set
    var next by mutableStateOf<Int?>(null);private set
    var all by mutableStateOf(saved.get<Boolean>("all")==true);private set
    var on by mutableStateOf(saved.get<String>("day") ?: LocalDate.now().toString());private set
    var form by mutableStateOf(saved.get<String>("editor")?.let(::JSONObject));private set
    var evidence by mutableStateOf(emptyList<JSONObject>());private set
    var submission by mutableStateOf<JournalSubmission?>(null);private set
    var known by mutableStateOf(false);private set
    var verified by mutableStateOf(false);private set
    var busy by mutableStateOf(false);private set
    private var readError by mutableStateOf<String?>(null)
    private var actionError by mutableStateOf<String?>(null)
    val error get() = readError ?: actionError
    var selectedReceipt by mutableStateOf<AssistantOperation?>(null);private set
    private var work: Job?=null
    private var observer: Job?=null
    private var queue: Job?=null
    private suspend fun get(o: ProductSession,path: String)=readLifeApi(app,o,path) { it.readLifeJson(12*1024*1024) }
    private suspend fun post(o: ProductSession,name: String,body: JSONObject)=assistantPost(app,o,"/api/agent/foundation/$name",body)
    private fun issue(e: Exception)=if(e is IllegalStateException || e is IllegalArgumentException) e.localizedMessage ?: "助手记录暂不可用。" else "连接中断，请重新读取会话或资料。"
    private fun clearErrors() { readError = null; actionError = null }
    private fun action(work: suspend (ProductSession)->Unit) {
        val o=owner ?: return
        if(busy) return
        busy=true;clearErrors()
        this.work=viewModelScope.launch {
            try { withContext(Dispatchers.IO){app.checkLifeAccount(o)};work(o) }
            catch(c: CancellationException){throw c}
            catch(e: Exception){if(still(o)) actionError=issue(e) else owner=null}
            finally { busy=false }
        }
    }
    private suspend fun still(o: ProductSession)=withContext(Dispatchers.IO){runCatching { app.checkLifeAccount(o) }.isSuccess}
    private var visible = false
    fun pause() {
        visible = false
        ownerCheck?.cancel()
        observer?.cancel()
    }
    private var ownerCheck: Job? = null

    fun selectSection(nextSection: String): Boolean {
        if (owner == null || busy || form != null || thread != null || saved.get<String>("entryId") != null ||
            selectedReceipt != null || nextSection !in assistantSections || nextSection == section) return false
        section = nextSection
        saved["section"] = nextSection
        items = emptyList()
        next = null
        clearErrors()
        all = false
        saved["all"] = false
        resume()
        return true
    }

    fun returnToInitialSection() = selectSection(initialSection)

    fun retryRead() {
        clearErrors()
        resume()
    }

    fun resume() {
        visible = true
        ownerCheck?.cancel()
        ownerCheck = viewModelScope.launch {
            try {
                val o=withContext(Dispatchers.IO){store.active()}
                if (o == null || o.accountId != saved.get<String>("owner") || o.subjectId != saved.get<String>("subject") ||
                    o.generation != saved.get<Long>("generation")) {
                    observer?.cancel(); queue?.cancel(); work?.cancel()
                    owner = null; focusedEntry = null; focusedMessage = null; run = null; pendingAnswerRunId = null; persistedAnswerRunId = null
                    items = emptyList(); threads = emptyList(); messages = emptyList(); runs = emptyList()
                    selectedReceipt = null; evidence = emptyList(); submission = null; known = false; verified = false
                    clearErrors()
                    error("生活账号已切换，请从当前账号重新打开。")
                }
                // An in-flight send or stop may change which run needs observing.
                work?.join()
                withContext(Dispatchers.IO) { app.checkLifeAccount(o) }
                busy = true; readError = null
                require(section in assistantSections && (thread==null || section=="threads"));owner=o
                when {
                    section!="threads" && saved.get<String>("entryId")!=null -> {
                        val id=assistantId(requireNotNull(saved.get<String>("entryId")))
                        val args=JSONObject().put("id",id).put("limit",1)
                        if(section=="tasks") args.put("include_terminal",true)
                        else args.put("include_inactive",true).put("on",LocalDate.now().toString())
                        focusedEntry=post(o,section,args).children("items").singleOrNull()?.takeIf{it.getString("id")==id}
                            ?: error("这条助手记录已不可用。")
                        if (form != null && queue?.isActive != true) watchQueue(o)
                    }
                    section!="threads" -> {
                        if (section==initialSection && section=="learning" && form==null && saved.get<Boolean>("usedEvidence")!=true) saved.get<String>("evidence")?.let { id ->
                            val op=AssistantOperation.read(get(o,"/api/operations/"+assistantId(id)));require(op.id==id)
                            storeForm(assistantForm(section,null,UUID.randomUUID().toString()).put("operation_ids",JSONArray().put(op.id)))
                            saved["cmd"]=journalCommandId(UUID.randomUUID().toString());saved["usedEvidence"]=true
                        }
                        if (form != null && queue?.isActive != true) watchQueue(o)
                        loadItems(o,0)
                    }
                    thread==null -> threads=get(o,"/api/threads").children("items")
                    else -> {
                        val index = runCatching { readRuns(o) }
                        val id = index.getOrElse { failure ->
                            when {
                                failure.isRetryableAssistantRead() -> saved.get<String>("run")
                                failure is LifeHttpFailure && failure.status in setOf(403, 404) -> null
                                else -> throw failure
                            }
                        }
                        val finished = id?.takeIf { index.isSuccess && runStatus(it)?.let { status -> status != "running" } == true }
                        val refreshed = runCatching { history(o, null, finished) }
                        if (isActive) {
                            if (id != null && (refreshed.isSuccess || refreshed.exceptionOrNull().isRetryableAssistantRead())) observeRun(o, id)
                            else observer?.cancel()
                        }
                        refreshed.getOrThrow()
                        saved.get<String>("focusMessage")?.let { focusedMessage = readFocusedMessage(o, thread, assistantId(it)) }
                        index.exceptionOrNull()?.let { throw it }
                    }
                }
            } catch(c:CancellationException){throw c}
            catch(e:Exception){ readError=issue(e) }
            finally { if (work?.isActive != true) busy = false }
        }
    }
    private suspend fun readFocusedMessage(o: ProductSession, threadId: String, messageId: String): JSONObject {
        try {
            return get(o, "/api/life/assistant-records/assistant_message/$messageId?thread_id=$threadId").also {
                check(it.getString("id") == messageId && it.getString("kind") == "assistant_message" && it.getString("thread_id") == threadId)
            }
        } catch (failure: LifeHttpFailure) {
            if (failure.status != 404) throw failure
            val seen = mutableSetOf<String>()
            while (true) {
                messages.firstOrNull { it.getString("id") == messageId }?.let {
                    return JSONObject().put("id", messageId).put("text", it.getString("content"))
                }
                val cursor = earlier ?: throw failure
                check(seen.add(cursor)) { "会话分页已变化，请重新打开。" }
                history(o, cursor)
            }
        }
    }
    private suspend fun history(o:ProductSession,cursor:String?, finishedRunId: String? = null) {
        val page=get(o,"/api/threads/${assistantId(requireNotNull(thread))}/messages?limit=30"+(cursor?.let{"&cursor=${Uri.encode(it)}"} ?: ""))
        val rows=page.children("items"); rows.forEach{ assistantId(it.getString("id"));require(it.getString("role") in listOf("user","assistant")) }
        val incoming = rows.mapTo(mutableSetOf()) { it.getString("id") }
        val overlaps = cursor == null && messages.any { it.getString("id") in incoming }
        if (overlaps) {
            messages = (messages.filterNot { it.getString("id") in incoming } + rows).distinctBy { it.getString("id") }
        } else {
            messages = (rows + if (cursor == null) emptyList() else messages).distinctBy { it.getString("id") }
            earlier = page.importText("next_cursor").also { require(it == null || it != cursor) }
        }
        if (finishedRunId != null) {
            persistedAnswerRunId = finishedRunId
            if (pendingAnswerRunId == finishedRunId) pendingAnswerRunId = null
        } else if (cursor == null) {
            val pending = run?.takeIf { it.id == pendingAnswerRunId && it.answer.isNotBlank() }
            val started = pending?.let { active -> runs.firstOrNull { it.optString("id") == active.id }?.importText("started_at") }
                ?.let(::assistantInstant)
            if (pending != null && started != null && rows.lastOrNull()?.let {
                    it.optString("role") == "assistant" && it.optString("content") == pending.answer &&
                        it.importText("created_at")?.let(::assistantInstant)?.let { at -> at >= started } == true
                } == true) {
                persistedAnswerRunId = pending.id
                pendingAnswerRunId = null
            }
        }
    }
    fun moreMessages()=action{ o->earlier?.let{history(o,it)} }
    private fun runStatus(id: String) = runs.firstOrNull { it.optString("id") == id }?.getString("status")
    private suspend fun readRuns(o:ProductSession): String? {
        val t=assistantId(requireNotNull(thread))
        runs=get(o,"/api/threads/$t/runs").children("items").onEach{require(it.getString("thread_id")==t);assistantId(it.getString("id"))}
        return saved.get<String>("run") ?: runs.firstOrNull()?.getString("id")
    }
    private fun observeRun(o:ProductSession,id:String) {
        val t=assistantId(requireNotNull(thread));assistantId(id)
        observer?.cancel();saved["run"]=id
        if (!visible) return
        observer=viewModelScope.launch {
            var current = run?.takeIf { it.id == id && it.thread == t } ?: AssistantRun(id, t, "running")
            val knownStatus = runStatus(id)
            val followAnswer = knownStatus == null || knownStatus == "running" || pendingAnswerRunId == id
            var supportsStream = followAnswer && current.status == "running"
            var streamFailures = 0
            var streamRetryAt = 0L
            var failures = 0
            fun publish(page: JSONObject) {
                if (owner != o || saved.get<String>("run") != id) throw CancellationException("Run observation changed")
                current = current.page(page, o.subjectId)
                if (persistedAnswerRunId != id && (followAnswer || current.status == "running")) pendingAnswerRunId = id
                run = current
                failures = 0
            }
            try {
                do {
                    if (supportsStream && SystemClock.elapsedRealtime() >= streamRetryAt) {
                        try {
                            assistantRunPages(app, o, id, current.sequence).takeWhile {
                                publish(it)
                                streamFailures = 0
                                streamRetryAt = 0
                                current.more || current.status == "running"
                            }.collect {}
                        } catch (failure: LifeHttpFailure) {
                            if (failure.status != 404 && !failure.isRetryableAssistantRead()) throw failure
                            if (failure.status == 404) supportsStream = false
                            streamRetryAt = SystemClock.elapsedRealtime() + assistantStreamRetryDelay(++streamFailures)
                            continue
                        } catch (_: LifeConnectionUnavailable) {
                            streamRetryAt = SystemClock.elapsedRealtime() + assistantStreamRetryDelay(++streamFailures)
                            continue
                        }
                    } else {
                        try {
                            publish(get(o,"/api/runs/$id?after=${current.sequence}&limit=100"))
                        } catch (_: LifeConnectionUnavailable) {
                            failures++
                            delay((1_250L * failures).coerceAtMost(8_000L))
                            continue
                        } catch (failure: LifeHttpFailure) {
                            if (!failure.isRetryableAssistantRead()) throw failure
                            delay((1_250L * ++failures).coerceAtMost(8_000L))
                            continue
                        }
                    }
                    if (!current.more && current.status != "running") break
                    if (!current.more) delay(if (supportsStream && streamRetryAt == 0L) 250 else 1250)
                } while(isActive)
                if (pendingAnswerRunId == id && current.status != "running") {
                    // The terminal run and its conversation message are committed together.
                    history(o, null, id)
                }
                if (followAnswer && current.status != "running" && current.operations.isNotEmpty()) {
                    // Recheck earlier operation events with the current session after a long-lived stream.
                    var replay = AssistantRun(id, t, "running")
                    do { replay = replay.page(get(o,"/api/runs/$id?after=${replay.sequence}&limit=100"), o.subjectId) } while (replay.more)
                    if (owner == o && saved.get<String>("run") == id) run = replay
                }
            } catch(c:CancellationException){throw c}
            catch(e:Exception){ if(still(o))readError=issue(e) else { owner=null; actionError=null; pendingAnswerRunId=null; run=null } }
        }
    }
    fun selectRun(id:String) { val o=owner ?:return; if(runs.any{it.getString("id")==id})observeRun(o,id) }
    fun create(title:String,open:(String)->Unit)=action{o->
        val body=JSONObject();if(title.isNotBlank())body.put("title",title.trim().take(500))
        check(!uncertain){"请先核对会话列表。"}
        uncertain=true;saved["attempt"]=true
        try {
            val id=assistantId(assistantPost(app,o,"/api/threads",body).getString("id"))
            uncertain=false;saved["attempt"]=false;open(id)
        } catch(e:AssistantHttpError) {
            if(e.status in listOf(401,403,404,409,422,503)){uncertain=false;saved["attempt"]=false}
            throw e
        }
    }
    fun send(text:String,done:()->Unit)=action{o->
        require(text.isNotBlank() && text.length<=100_000){"请填写 1 至 10 万字的消息。"}
        check(!uncertain){"请先核对刚才的发送。"}
        val t=assistantId(requireNotNull(thread))
        val current=get(o,"/api/threads/$t/runs").children("items")
        check(current.all{it.getString("thread_id")==t && it.getString("status")!="running"}){"此会话仍有运行，请等它结束或先中断。"}
        uncertain=true;saved["attempt"]=true
        try {
            val id=assistantPost(app,o,"/api/threads/$t/runs",JSONObject().put("text",text.trim()),runHeader=true).getString("id")
            uncertain=false;saved["attempt"]=false;done();observeRun(o,id);history(o,null)
            runs=get(o,"/api/threads/$t/runs").children("items").onEach { require(it.getString("thread_id")==t) }
        } catch(e:AssistantHttpError) {
            if(e.status in listOf(401,403,404,409,422,503)){uncertain=false;saved["attempt"]=false}
            throw e
        }
    }
    fun checkAttempt(){retryRead()}
    fun newAttempt(){uncertain=false;saved["attempt"]=false}
    fun stop()=action{o->
        val active=requireNotNull(run);require(active.status=="running")
        val ref=get(o,"/api/runs/${active.id}?limit=1").getJSONObject("run")
        check(ref.getString("id")==active.id && ref.getString("thread_id")==thread)
        val result=assistantPost(app,o,"/api/runs/${active.id}/stop",JSONObject())
        require(result.getString("run_id")==active.id); observeRun(o,active.id)
    }
    fun receipt(op:AssistantOperation)=action{o->
        val fresh=AssistantOperation.read(get(o,"/api/operations/${assistantId(op.id)}"))
        check(op.matches(fresh)){"回执与当前运行不一致。"};selectedReceipt=fresh
    }
    fun closeReceipt(){selectedReceipt=null}
    private suspend fun loadItems(o:ProductSession,offset:Int) {
        val body=JSONObject().put("limit",25).put("offset",offset)
        val query=when {
            section=="learning" && all -> {body.put("section","learning").put("on",on);"export"}
            section=="tasks" -> {body.put("include_terminal",all);section}
            else -> {body.put("on",on);if(section=="intentions")body.put("include_inactive",all);section}
        }
        val data=post(o,query,body)
        val rows=data.children("items");rows.forEach{assistantId(it.getString("id"));require(it.getInt("revision")>=1)}
        items=((if(offset==0)emptyList()else items)+rows).distinctBy{it.getString("id")}
        next=if(data.isNull("next_offset"))null else data.getInt("next_offset").also{check(it>offset)}
    }
    fun filter(day:String,include:Boolean)=action{o->
        require(runCatching{LocalDate.parse(day)}.isSuccess){"请输入有效日期。"};on=day;all=include;saved["day"]=day;saved["all"]=include;loadItems(o,0)
    }
    fun moreItems()=action{o->next?.let{loadItems(o,it)}}
    private fun storeForm(f:JSONObject?) {form=f;saved["editor"]=f?.toString()}
    fun edit(row:JSONObject?) {
        val o=owner?:return
        val value=assistantForm(section,row,UUID.randomUUID().toString())
        storeForm(value);saved["cmd"]=journalCommandId(UUID.randomUUID().toString());clearErrors();watchQueue(o)
    }
    fun field(k:String,v:Any?) {
        val f=form?:return;if(!known || submission!=null || busy)return
        val next=JSONObject(f.toString());if(v==null)next.remove(k)else next.put(k,v)
        storeForm(next);clearErrors()
    }
    fun cancelForm(){
        if(busy || !known || submission?.let{!verified && !it.canCorrect && !it.conflict}==true)return
        queue?.cancel();storeForm(null);saved.remove<String>("cmd");retryRead()
    }
    fun search(q:String)=action{o->
        require(q.isNotBlank() && q.trim().length<=200){"请填写来源关键词。"}
        val result=post(o,"objects",JSONObject().put("query",q.trim()).put("limit",20).put("depth",0))
        evidence=result.children("nodes").filterNot{it.getJSONObject("ref").getString("kind").startsWith("agent_")}
    }
    fun addOperation(id:String)=action{o->
        val f=requireNotNull(form)
        val op=AssistantOperation.read(get(o,"/api/operations/${assistantId(id.trim())}"));check(op.id==id.trim())
        val copy=JSONObject(f.toString());val ids=copy.getJSONArray("operation_ids")
        if((0 until ids.length()).none{ids.getString(it)==op.id}){require(ids.length()<30);ids.put(op.id)}
        storeForm(copy)
    }
    fun save()=action{o->
        check(known && submission==null)
        val f=requireNotNull(form);val id=saved.get<String>("cmd") ?: error("请重新打开表单。")
        var lease:JSONObject?=null
        if(section=="tasks" && f.has("id")) {
            val data=post(o,"tasks",JSONObject().put("id",f.getString("id")).put("include_terminal",true))
            val row=data.children("items").singleOrNull{it.getString("id")==f.getString("id") && it.getInt("revision")==f.getInt("expected_revision")}
            require(row!=null){"任务已变化，请从最新版本重新编辑。"};lease=row.optJSONObject("lease")
        }
        store.enqueue(o,id,assistantCommand(section,f,lease));watchQueue(o)
    }
    fun retrySave()=action{o->
        val id=requireNotNull(saved.get<String>("cmd"));if(submission?.status!=JournalStatus.COMMITTED)store.retry(o,id);watchQueue(o)
    }
    private fun watchQueue(o:ProductSession) {
        queue?.cancel();known=false;submission=null;verified=false
        val id=requireNotNull(saved.get<String>("cmd"));val f=requireNotNull(form)
        queue=viewModelScope.launch {
            try {store.submission(o,id).collect { row->
                if(owner!=o || saved.get<String>("cmd")!=id)return@collect
                known=true;submission=row
                if(row?.status==JournalStatus.COMMITTED){
                    val op=withContext(Dispatchers.IO){
                        app.checkLifeAccount(o)
                        val stored=requireNotNull(app.database.commands().command(id));require(stored.accountId==o.accountId && stored.subjectId==o.subjectId)
                        AssistantOperation.read(JSONObject(app.queue.receiptBody(stored)))
                    }
                    val required=assistantKind(section)
                    require(op.command==id && op.capability==assistantCapability(section))
                    val ref=op.resources.single{it.first==required};require(ref.second==op.actual.getString("id") && ref.third==op.actual.getInt("revision") && ref.third==f.optInt("expected_revision",0)+1 &&
                        (!f.has("id") || f.getString("id")==ref.second))
                    val data=post(o,"objects",JSONObject().put("object_refs",JSONArray().put(JSONObject().put("kind",required).put("id",ref.second).put("revision",ref.third))).put("depth",0))
                    val target=data.children("nodes").singleOrNull{it.getJSONObject("ref").let{r->r.getString("kind")==required && r.getString("id")==ref.second && r.getInt("revision")>=ref.third}}
                    check(target!=null){"服务端已保存，当前资料版本暂时无法读取。"}; verified=true
                }
            }}catch(c:CancellationException){throw c}
            catch(e:Exception){if(still(o))readError=issue(e) else owner=null}
        }
    }
}
