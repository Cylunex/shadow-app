package com.shadow.app.life

import com.shadow.app.ShadowTopAppBar

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.app.BotTheme
import com.shadow.life.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private const val authority = "com.shadow.life.handoff"

internal fun verifiedHandoffUri(result: Intent): Uri {
    val uri = requireNotNull(result.data)
    require(uri.scheme == "content" && uri.authority == authority && uri.query == null && uri.fragment == null)
    val token = requireNotNull(uri.lastPathSegment)
    require(UUID.fromString(token).toString() == token && uri.encodedPath == "/"+token)
    val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    require(result.flags and grantFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val clip = requireNotNull(result.clipData)
    require(clip.itemCount == 1 && clip.getItemAt(0).uri == uri && clip.getItemAt(0).intent == null)
    return uri
}

internal class HandoffModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ShadowApp
    private val store = LocalHandoff(app, app.database, app.queue, app.sessions::active)
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    var fields by mutableStateOf<Map<String,String>>(emptyMap())
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var available by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    private var epoch = 0

    fun ownerChanged() {
        owner = null
        fields = emptyMap()
        available = false
        message = null
        refresh()
    }

    fun refresh() {
        val check = ++epoch
        viewModelScope.launch {
            try {
                val current = withContext(Dispatchers.IO) { app.sessions.active() }
                if (check != epoch) return@launch
                val previous = owner
                if (current == null || previous != null && !previous.matchesInboxOwner(current)) {
                    owner = null
                    fields = emptyMap()
                    available = false
                    message = null
                }
                checkNotNull(current) { "请先在 Shadow 登录要接收数据的 Life 账号。" }
                val (snapshot, trusted) = withContext(Dispatchers.IO) {
                    val imported = store.importedFields(current)
                    app.checkLifeAccount(current)
                    val export = runCatching {
                        app.packageManager.getActivityInfo(requireNotNull(exportIntent(current).component), 0)
                    }.getOrNull()
                    imported to (handoffTrusted(app, LIFE_SOURCE_PACKAGE) &&
                        export?.let { it.enabled && it.exported && it.packageName == LIFE_SOURCE_PACKAGE } == true)
                }
                if (check != epoch) return@launch
                fields = snapshot
                owner = current
                available = trusted
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (check == epoch) message = error.localizedMessage ?: "无法读取本机账号。" }
        }
    }
    private fun exportIntent(o:ProductSession) = Intent().setComponent(ComponentName(LIFE_SOURCE_PACKAGE,"com.shadow.life.LifeHandoffExportActivity"))
        .putExtra("owner",handoffOwner(o).toString())
    fun begin():Intent? {
        val current=owner ?: return null
        return try {
            app.checkLifeAccount(current)
            check(available && handoffTrusted(app,LIFE_SOURCE_PACKAGE)) { "请安装支持交接且签名受信任的旧 Life。" }
            saved["expected"]=handoffOwner(current).toString()
            saved["generation"]=current.generation
            message=null
            exportIntent(current)
        } catch (e:Exception) { message=e.localizedMessage; null }
    }
    fun importScaleKey() {
        val current = owner ?: return
        if (busy) return
        busy = true
        message = null
        val started = epoch
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { importLifeScaleKey(app, current) }
                if (started == epoch) message = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (started == epoch) message = "未能从 Life 读取体脂秤密钥，请检查两边的登录状态后重试。"
            } finally {
                busy = false
            }
        }
    }

    fun cancelled() {
        saved.remove<String>("expected");saved.remove<Long>("generation")
        message="本次交接已取消，可以重新开始。"
    }
    fun receive(result:Intent) {
        if(busy)return
        val expected=saved.remove<String>("expected")
        val generation=saved.remove<Long>("generation")
        busy=true
        viewModelScope.launch {
            try {
                val c=withContext(Dispatchers.IO) {
                    val o=checkNotNull(app.sessions.active())
                    check(expected!=null && o.generation==generation && matchesHandoffOwner(o,JSONObject(expected))){"交接期间账号已变化，请重新开始。"}
                    check(handoffTrusted(app,LIFE_SOURCE_PACKAGE)){"旧 Life 的签名未通过验证。"}
                    val uri=verifiedHandoffUri(result)
                    val provider=app.packageManager.resolveContentProvider(authority,0)
                    check(provider?.packageName==LIFE_SOURCE_PACKAGE && !provider.exported && provider.grantUriPermissions)
                    check(app.checkUriPermission(uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)==PackageManager.PERMISSION_GRANTED)
                    val key=checkNotNull(result.getByteArrayExtra("key"));val tag=checkNotNull(result.getByteArrayExtra("tag"))
                    try {
                        val counts=checkNotNull(app.contentResolver.openInputStream(uri)).use { store.receive(o,it,key,tag) }
                        app.checkLifeAccount(o)
                        val fields=store.importedFields(o)
                        LifeHomeLayout(app,o.accountId,o.subjectId).applyLegacy(fields["display/cards"],fields["display/compact"])
                        SyncScheduler.schedule(app,o.accountId)
                        counts
                    } finally { key.fill(0);tag.fill(0) }
                }
                message="已接收 ${c.commands} 条命令、${c.files} 个原件、${c.drafts} 项草稿内容和 ${c.preferences} 项偏好。重复内容已核对。"
            } catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){message=e.localizedMessage?.takeIf{it.any{ch->ch.code>127}} ?: "交接未完成，可以从旧 Life 重试。"}
            finally{busy=false;refresh()}
        }
    }
}
class LifeHandoffActivity : ComponentActivity() {
    private val model by viewModels<HandoffModel>()
    private val fromLife=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val data=result.data
        if(result.resultCode==Activity.RESULT_OK && data!=null)model.receive(data) else model.cancelled()
    }
    override fun onResume(){super.onResume();model.refresh()}
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as ShadowApp, model::ownerChanged)
            Scaffold(topBar={ShadowTopAppBar(title={Text("接收旧 Life 本机数据")},navigationIcon={TextButton(onClick=::finish){Text("返回")}})}) { padding->
                val owner=model.owner
                val groups=remember(model.fields){handoffGroups(model.fields)}
                LazyColumn(Modifier.fillMaxSize().padding(padding),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    item {
                        Text("两边登录同一个生活账号后，可将旧手机应用中的待同步记录和附件原件交给 Shadow。旧 Life 会保留原件。")
                        if(owner!=null) {
                            Text("生活账号 · "+owner.displayName.orEmpty().ifBlank{owner.subjectId},Modifier.padding(vertical=8.dp))
                            Button(onClick={model.begin()?.let{intent->runCatching{fromLife.launch(intent)}.onFailure{model.cancelled()}}},enabled=model.available && !model.busy){Text("打开旧 Life 选择交接")}
                            OutlinedButton(onClick=model::importScaleKey, enabled=!model.busy){Text("从 Life 导入体脂秤密钥")}
                            if(!model.available)Text("此台手机没有检测到支持交接且签名受信任的旧 Life。")
                        }
                        if(model.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                        model.message?.let{Text(it,Modifier.padding(vertical=8.dp))}
                    }
                    if(groups.isNotEmpty())item{Text("已接收的草稿与偏好",style=MaterialTheme.typography.titleMedium)}
                    items(groups,key={it.key}) { group->
                        var expanded by rememberSaveable(group.key,owner?.subjectId){mutableStateOf(false)}
                        var problem by remember(group.key,owner){mutableStateOf<String?>(null)}
                        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)){
                            TextButton(onClick={expanded=!expanded}){Text(group.title)}
                            if(expanded){
                                SelectionContainer { Text(group.display()) }
                                if(owner!=null && group.destinationCache)TextButton(onClick={
                                    try{
                                        val source=group.scope.split('/')
                                        check(source.size==4);java.time.LocalDate.parse(source[3])
                                        (application as ShadowApp).checkLifeAccount(owner)
                                        startActivity(LifeTravelActivity.intent(this@LifeHandoffActivity,owner,tripId=travelId(source[2])))
                                    }catch(e:Exception){problem="缓存的原旅程编号或日期无法核对。"}
                                }){Text("查看原旅程")}
                                if(owner!=null && group.canResume) TextButton(onClick={
                                    try { resumeHandoffDraft(this@LifeHandoffActivity,owner,group) }
                                    catch(e:Exception){problem=e.localizedMessage ?: "无法继续这份草稿。"}
                                }) { Text("继续填写") }
                                if(owner!=null && group.key.substringBefore('~')=="display/cards") TextButton(onClick={
                                    try{val app=application as ShadowApp;app.checkLifeAccount(owner)
                                        LifeHomeLayout(app,owner.accountId,owner.subjectId).applyLegacy(group.values["value"],model.fields["display/compact"],replace=true)
                                        problem="已应用到此账号的生活首页。"
                                    }catch(e:Exception){problem="未能保存首页布局。"}
                                }){Text("采用这份首页顺序")}
                                if(owner!=null && group.key.substringBefore('~') in setOf("display/hidden","display/references"))
                                    TextButton(onClick={
                                        try{HomeHealthPreferences(application as ShadowApp,owner).adopt(group);problem="已应用到此账号的健康设置。"}
                                        catch(e:Exception){problem=e.localizedMessage ?: "未能采用这份设置。"}
                                    }){Text(if(group.key.startsWith("display/hidden"))"采用这份指标显隐设置" else "采用这份参考范围")}
                                problem?.let{Text(it)}
                            }
                        } }
                    }
                }
            }
        } }
    }
}
