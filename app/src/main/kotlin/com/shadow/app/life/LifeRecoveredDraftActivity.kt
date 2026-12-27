package com.shadow.app.life

import com.shadow.app.commitChanges
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.lazy.itemsIndexed
import com.shadow.app.ShadowTextField

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.QueueCrypto
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

internal data class RestoredEdits(val version:Int,val command:String,val fields:Map<String,String>,val frozen:String?)
internal class RecoveredEdits(private val app:ShadowApp,private val owner:ProductSession,private val group:HandoffGroup){
    private val key=group.command(owner)
    private val prefs=app.getSharedPreferences("life_recovered_edits",0)
    private val crypto=QueueCrypto()
    fun read():RestoredEdits=synchronized(lock){
        app.checkLifeAccount(owner)
        val stored=prefs.getString(key,null) ?:return@synchronized RestoredEdits(0,key,emptyMap(),null)
        val entry=JSONObject(crypto.decryptLocal(owner.accountId,owner.subjectId,key,stored))
        val f=entry.getJSONObject("fields")
        RestoredEdits(entry.getInt("version"),entry.getString("command"),f.keys().asSequence().associateWith(f::getString),entry.mealText("frozen"))
    }
    fun save(before:RestoredEdits,next:RestoredEdits):RestoredEdits=synchronized(lock){
        val prior=read();check(prior.version==before.version){"另一页面已修改这份草稿，请重新读取。"}
        val updated=next.copy(version=prior.version+1)
        val raw=JSONObject().put("version",updated.version).put("command",updated.command).put("fields",JSONObject(updated.fields)).put("frozen",updated.frozen)
        app.checkLifeAccount(owner)
        val encrypted = crypto.encryptLocal(owner.accountId, owner.subjectId, key, raw.toString())
        check(prefs.commitChanges { putString(key, encrypted) }) { "草稿未能保存到本机。" }
        updated
    }
    private companion object{val lock=Any()}
}

class LifeRecoveredDraftActivity:ComponentActivity(){
    companion object{internal fun intent(c:Context,o:ProductSession,key:String)=Intent(c,LifeRecoveredDraftActivity::class.java)
        .putExtra("owner",o.accountId).putExtra("subject",o.subjectId).putExtra("generation",o.generation).putExtra("group",key)}
    private var epoch by mutableIntStateOf(0)
    private var flushOnPause: (() -> Unit)? = null
    override fun onResume(){super.onResume();epoch++}
    override fun onPause(){flushOnPause?.invoke();super.onPause()}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as ShadowApp;val journal=AndroidLifeJournalStore(app)
        setContent{BotTheme{
            val launchChild=rememberLifeChildLauncher(this)
            val scope=rememberCoroutineScope()
            var group by remember{mutableStateOf<HandoffGroup?>(null)}
            var owner by remember{mutableStateOf<ProductSession?>(null)}
            var editor by remember{mutableStateOf<RecoveredEdits?>(null)}
            var edits by remember{mutableStateOf<RestoredEdits?>(null)}
            var form by remember{mutableStateOf<RecoveredForm?>(null)}
            var msg by remember{mutableStateOf<String?>(null)}
            var busy by remember{mutableStateOf(false)}
            var receipt by remember{mutableStateOf<JournalSubmission?>(null)}
            var verified by remember{mutableStateOf(false)}
            var target by remember{mutableStateOf<DayRecordTarget?>(null)}
            var persisted by remember { mutableStateOf<RestoredEdits?>(null) }
            val writes = remember { Mutex() }
            var reload by remember { mutableIntStateOf(0) }
            LaunchedEffect(epoch, reload) {
                if (epoch == 0) return@LaunchedEffect
                try{
                    val o=withContext(Dispatchers.IO){app.sessions.active()}
                    if (o == null || o.accountId != intent.getStringExtra("owner") || o.subjectId != intent.getStringExtra("subject") ||
                        o.generation != intent.getLongExtra("generation", -1)) {
                        owner = null; group = null; editor = null; edits = null; persisted = null
                        form = null; target = null; receipt = null; verified = false
                        error("生活账号已切换，请重新打开。")
                    }
                    if (editor != null) return@LaunchedEffect
                    val g = withContext(Dispatchers.IO) { resumedHandoff(app, o, requireNotNull(intent.getStringExtra("group"))) }
                    val store = RecoveredEdits(app, o, g)
                    val d = withContext(Dispatchers.IO) { store.read() }
                    owner = o; group = g; editor = store; edits = d; persisted = d; target = recoveredTarget(g.scope)
                }catch(c:CancellationException){throw c}catch(e:Exception){msg=e.localizedMessage ?: "无法读取本机草稿。"}
            }
            suspend fun persist(change: (RestoredEdits) -> RestoredEdits = { it }): Boolean = writes.withLock {
                val store = editor ?: return@withLock false
                val before = persisted ?: return@withLock false
                val current = edits ?: return@withLock false
                val next = change(current)
                if (next == before) return@withLock true
                withContext(NonCancellable) {
                    try {
                        val saved = withContext(Dispatchers.IO) { store.save(before, next) }
                        if (editor !== store) return@withContext false
                        persisted = saved
                        edits = if (edits == current) saved else edits?.copy(version = saved.version)
                        msg = null
                        true
                    } catch (e: Exception) {
                        msg = e.localizedMessage ?: "草稿未能保存到本机。"
                        false
                    }
                }
            }
            LaunchedEffect(edits?.fields, editor) {
                if (edits != persisted) {
                    delay(300)
                    persist()
                }
            }
            val flush = {
                if (edits != persisted) scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    withContext(NonCancellable) { persist() }
                }
                Unit
            }
            val latestFlush by rememberUpdatedState(flush)
            DisposableEffect(Unit) {
                flushOnPause = { latestFlush() }
                onDispose { flushOnPause = null }
            }
            fun leave() {
                if (busy) return
                if (edits == persisted) finish()
                else scope.launch {
                    busy = true
                    try { if (persist()) finish() } finally { busy = false }
                }
            }
            BackHandler { leave() }
            val id=edits?.command
            LaunchedEffect(owner,id,reload){val o=owner ?:return@LaunchedEffect;val cmd=id ?:return@LaunchedEffect
                verified=false;receipt=null
                try{journal.submission(o,cmd).collect{receipt=it;verified=true}}
                catch(c:CancellationException){throw c}catch(e:Exception){msg="无法核对原提交状态。"}
            }
            LaunchedEffect(group,verified,receipt?.status==JournalStatus.COMMITTED,reload){
                val o=owner ?:return@LaunchedEffect;val g=group ?:return@LaunchedEffect
                if(!verified || receipt?.status==JournalStatus.COMMITTED)return@LaunchedEffect
                try{
                    val f=recoverForm(g){path->readLifeApi(app,o,path){it.readLifeJson()}}
                    app.checkLifeAccount(o);form=f;target=f.source ?: target
                }catch(c:CancellationException){throw c}catch(e:Exception){msg=e.localizedMessage ?: "无法核对原草稿的来源。"}
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp)){
                TextButton(onClick={ leave() }, enabled = !busy){Text("返回")};Text(form?.title ?: group?.title ?: "交接草稿",style=MaterialTheme.typography.headlineSmall)
                val o=owner;val g=group;val f=form;val d=edits;val store=editor
                val original=target
                if(o!=null && original!=null)TextButton(onClick={
                    scope.launch {
                        if (edits == persisted || persist()) {
                            launchChild(LifeDayDetailActivity.intent(this@LifeRecoveredDraftActivity, o, original))
                        }
                    }
                }, enabled = !busy){Text("查看关联原记录")}
                msg?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = {
                        if (edits != persisted) scope.launch { persist() }
                        else if (editor == null) reload++
                        else { verified = false; reload++ }
                    }, enabled = !busy) { Text(if (edits != persisted) "重试保存草稿" else "重新读取") }
                }
                val state=receipt
                if(o!=null && g!=null && d!=null && store!=null && verified){
                    if(state!=null){Text(state.message)
                        if(state.status==JournalStatus.COMMITTED)TextButton(onClick={scope.launch{try{
                            val resolved=journal.committedTarget(o,d.command) ?: target
                            checkNotNull(resolved){"回执未包含可打开的记录。"};launchChild(LifeDayDetailActivity.intent(this@LifeRecoveredDraftActivity,o,resolved))
                        }catch(c:CancellationException){throw c}catch(e:Exception){msg=e.localizedMessage}}}){Text("查看已保存记录")}
                        else if(state.canCorrect)TextButton(onClick={
                            busy = true
                            scope.launch {
                                try { persist { it.copy(command = journalCommandId(UUID.randomUUID().toString()), frozen = null) } }
                                finally { busy = false }
                            }
                        }, enabled = !busy){Text("调整后重填")}
                        else TextButton(onClick={scope.launch{try{journal.retry(o,d.command)}catch(c:CancellationException){throw c}catch(e:Exception){msg=e.localizedMessage}}}){Text("按原编号重试")}
                    }else if(f!=null || d.frozen!=null){
                        val fields=f?.defaults.orEmpty()+g.values+d.fields
                        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
                            if (f != null) itemsIndexed(f.labels.keys.toList(), key = { _, key -> key }) { index, key ->
                                val multiline = key in setOf("note", "reason", "evidence_note") ||
                                    key == "secondary" && f.labels[key] in setOf("正文或链接", "目标")
                                ShadowTextField(fields[key].orEmpty(),
                                    { value -> edits = edits?.let { it.copy(fields = it.fields + (key to value)) } },
                                    Modifier.fillMaxWidth(), label = { Text(f.labels.getValue(key)) },
                                    enabled = !busy && d.frozen == null, singleLine = !multiline,
                                    imeAction = if (!multiline && index < f.labels.size - 1) ImeAction.Next else ImeAction.Unspecified)
                            }
                            item{Button(onClick={
                                try{
                                    val current = requireNotNull(edits)
                                    val values = f?.defaults.orEmpty() + g.values + current.fields
                                    val body = current.frozen ?: requireNotNull(f).command(values).envelope(current.command).toString()
                                    busy=true
                                    scope.launch{try{
                                        if (!persist { it.copy(frozen = body) }) return@launch
                                        val j=JSONObject(body);journal.enqueue(o,d.command,JournalCommand(j.getString("capability"),j.getJSONObject("input")))
                                    }catch(c:CancellationException){throw c}catch(e:Exception){msg=e.localizedMessage}finally{busy=false}}
                                }catch(e:Exception){msg=e.localizedMessage ?: "请检查日期和字段。"}
                            },enabled=!busy){Text(if(d.frozen==null)"保存记录" else "继续本次提交")}}
                        }
                    }else if(msg==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                }else if(msg==null)LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }}
    }
}
