package com.shadow.app.life

import androidx.compose.material.icons.outlined.KeyboardArrowDown

import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark
import com.shadow.app.ShadowCard

import com.shadow.app.ShadowTextField

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class LifeImportActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, batchId: String? = null, candidateId: String? = null, fileId: String? = null): Intent {
            listOfNotNull(batchId,candidateId,fileId).forEach(::importId)
            require((candidateId == null || batchId != null) && (fileId == null || batchId == null))
            return Intent(context,LifeImportActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("batch",batchId).putExtra("candidate",candidateId).putExtra("file",fileId)
        }
    }
    private val model by viewModels<LifeImportModel>()
    override fun onResume() { super.onResume(); model.resume() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent { BotTheme {
            val host = this@LifeImportActivity
            val m = model
            val owner = m.owner
            val child = rememberLifeChildLauncher(host)
            val drafts = rememberSaveableStateHolder()
            var monthly by rememberSaveable { mutableStateOf(false) }
            var creating by rememberSaveable { mutableStateOf(false) }
            var picked by rememberSaveable { mutableStateOf<String?>(null) }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri?.scheme == "content") {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // Some document providers only grant temporary access.
                    }
                    picked = uri.toString()
                }
            }
            LaunchedEffect(picked,owner,m.busy) {
                if (!m.busy && owner != null) picked?.let { picked = null; m.picked(it.toUri()) }
            }
            fun target(batch: String? = null,row: String? = null,file: String? = null) {
                if (owner != null) child(intent(host,owner,batch,row,file))
            }
            fun open(a: ImportAck) { when(a.cap) {
                IMPORT_STAGE -> target(batch=a.id); IMPORT_FILE -> target(file=a.id); IMPORT_RESOLVE -> target(a.batch,a.id)
            } }
            fun ledger(id: String) { if (owner != null) child(LifeDayDetailActivity.intent(host,owner,DayRecordTarget("money","money_entry",id,null))) }
            val back = { if (monthly) monthly = false else if (creating && m.plans.isEmpty() && !m.busy) creating = false else finish() }
            BackHandler(onBack=back)
            val title = when {
                m.candidateId != null -> "候选账目"; m.fileId != null -> "账单原件"; m.batchId != null -> "账单批次"
                monthly -> "按月核对账单"; creating -> "导入账单"; else -> "账单导入"
            }
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = { ShadowTopAppBar(title = { Text(title) },navigationIcon = {
                IconButton(onClick=back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }, scrollBehavior = scroll) }) { padding ->
                if (owner == null) {
                    Box(Modifier.padding(padding).consumeWindowInsets(padding).padding(20.dp)) {
                        m.error?.let { JournalError(it,m::resume) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                } else drafts.SaveableStateProvider(listOf(owner.accountId, owner.subjectId, owner.generation).joinToString("|")) {
                    if (monthly) ImportMonthPage(Modifier.padding(padding).consumeWindowInsets(padding), owner,
                        intent.getStringExtra("month"), m::loadMonth) { batch, row -> target(batch, row) }
                    else key(m.plans.isNotEmpty(), creating) {
                    val b = m.batch
                    val f = m.file
                    val canRefresh = !creating && m.plans.isEmpty()
                    ShadowRefresh(canRefresh && m.busy, m::resume, "刷新账单导入", Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), enabled = canRefresh) {
                        LazyColumn(Modifier.fillMaxSize().imePadding(),contentPadding=PaddingValues(20.dp),
                            verticalArrangement=Arrangement.spacedBy(14.dp)) {
                            if (m.busy && !canRefresh) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            m.error?.let { item { JournalError(it,if(m.plans.isEmpty()) m::resume else m::retry) } }
                            when {
                                m.plans.isNotEmpty() -> importReceipts(m,::open)
                                m.fileId != null && f != null -> {
                                    item { Text(f.getString("source_name"),style=MaterialTheme.typography.headlineSmall)
                                        Text(if(f.getString("status")=="completed") "已完成" else "有候选待核对")
                                        Text(importCounts(f)) }
                                    items(f.children("pending_reasons")) { Text("${importIssue(it.getString("code"))} · ${it.getInt("count")} 笔") }
                                    item { LifeRecordDiscussion(host,owner,ResourceRef("life.import_file",m.fileId)) }
                                    items(f.children("batches")) { data -> OutlinedButton(onClick={ target(batch=data.getString("batch_id")) }) {
                                        Text("查看批次 · ${importCounts(data)}")
                                    } }
                                }
                                m.candidateId != null && b != null -> {
                                    val row = b.exact(m.candidateId)
                                    item { ImportCandidatePage(m,b,row,::ledger,{ id -> m.findCandidate(id) { parent -> target(parent,id) } }) }
                                    row.raw.optJSONObject("source_proposed")?.importText("counterparty")?.takeIf { it.length <= 200 }?.let { merchant -> item {
                                        TextButton(onClick = { child(LifeImportRulesActivity.intent(host, owner, merchant)) }) { Text("查看该商户的导入规则") }
                                    } }
                                    item { LifeRecordDiscussion(host,owner,ResourceRef("life.import_candidate",row.id,parentId=b.id)) }
                                }
                                m.batchId != null && b != null -> {
                                    item { Text(b.header.getString("source_name"),style=MaterialTheme.typography.headlineSmall)
                                        Text(importCounts(b.header)); Text(importAt(b.header.getString("created_at"))) }
                                    item { LifeRecordDiscussion(host,owner,ResourceRef("life.import_batch",b.id)) }
                                    item { ImportBatchPage(m,b) { target(b.id,it) } }
                                }
                                m.fileId != null || m.batchId != null -> Unit
                                creating -> item { ImportSourcePage(m) { picker.launch(arrayOf("*/*")) } }
                                else -> {
                                    item {
                                        ShadowCard(padding = 14.dp) {
                                            LifeSectionTitle("账单处理")
                                            Button(onClick = { creating = true }, enabled = !m.busy) { Text("选择账单并导入") }
                                            OutlinedButton(onClick = { monthly = true }) { Text("按月核对账单") }
                                            OutlinedButton(onClick = { child(LifeImportRulesActivity.intent(host, owner)) }) { Text("管理导入规则") }
                                        }
                                    }
                                    item { LifeSectionTitle("导入历史") }
                                    if (!m.busy && m.error==null && m.history.isEmpty()) item { ShadowEmptyState(Mark.Money, "当前生活账号还没有导入批次。") }
                                    items(m.history,key={ it.getString("id") }) { h ->
                                        ShadowCard(onClick = { target(batch = h.getString("id")) }, padding = 0.dp) {
                                            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                                Text(h.getString("source_name"),style=MaterialTheme.typography.titleMedium)
                                                DataCaption(listOfNotNull(importAt(h.getString("created_at")),importPlatforms[h.importText("platform")],h.importText("source_account")?.takeUnless { it=="default" }).joinToString(" · "))
                                                if (h.getInt("pending") > 0) Text("待核对 ${h.getInt("pending")} 笔", style = MaterialTheme.typography.titleMedium, color = Mark.Money.ink)
                                                DataCaption(importCounts(h, includePending = false))
                                                if(h.optInt("duplicates")>0) DataCaption("重复提示 ${h.getInt("duplicates")} 笔")
                                            }
                                        }
                                    }
                                    if (m.cursor!=null) item { TextButton(onClick=m::more,enabled=!m.busy) { Text("更多历史批次") } }
                                    if (m.local.isNotEmpty()) item { Text("此设备的导入回执",style=MaterialTheme.typography.titleMedium) }
                                    items(m.local,key={ it.second.commandId }) { (cap,row) ->
                                        Column {
                                            Text(when(cap) { IMPORT_FILE -> "原件导入"; IMPORT_STAGE -> "建立核对批次"; else -> "候选处理" })
                                            Text(row.message)
                                            if (row.status==JournalStatus.COMMITTED) TextButton(onClick={ m.openLocal(row.commandId,::open) }) { Text("查看对应记录") }
                                            else TextButton(onClick={ m.retryLocal(row.commandId) }) { Text("按原提交重新同步") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } }
            }
        } }
    }
}
private fun importAt(s: String) = runCatching { Instant.parse(s).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) }.getOrDefault(s)
internal fun importCounts(j: JSONObject, includePending: Boolean = true) = buildList {
    add("共 ${j.getInt("total")} 笔")
    if (includePending) add("待核对 ${j.getInt("pending")}")
    if(j.optInt("invalid")>0) add("需补全 ${j.getInt("invalid")}")
    add("已记账 ${j.getInt("confirmed")}"); if(j.optInt("ignored")>0) add("已忽略 ${j.getInt("ignored")}")
}.joinToString(" · ")

private fun LazyListScope.importReceipts(m: LifeImportModel,open: (ImportAck)->Unit) {
    val states = m.receipts.values
    item {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if(m.verified) "处理结果已与 Life 核对" else "导入处理回执",style=MaterialTheme.typography.titleLarge)
            Text("已提交 ${m.plans.size} 项 · 服务已确认 ${states.count { it?.status==JournalStatus.COMMITTED }} 项")
            if(m.opened?.duplicate==true) Text("这份账单已经导入，已找到原批次。")
            states.filterNotNull().map { it.message }.distinct().forEach { Text(it) }
            if(states.any { it?.conflict==true }) Text("候选已被其他操作修改，需按最新状态重新核对。")
            if(states.size==m.plans.size && states.any { it==null }) Text("部分候选尚未写入手机队列。已提交的项目仍按各自的回执处理。")
        }
    }
    if (m.verified && m.opened!=null && (m.opened?.cap!=IMPORT_RESOLVE || m.plans.size==1))
        item { Button(onClick={ m.opened?.let(open) }) { Text("查看对应记录") } }
    if (!m.verified) item { OutlinedButton(onClick=m::retry,enabled=!m.busy) { Text("核对原提交") } }
    if (states.size==m.plans.size && states.all { it==null || it.status==JournalStatus.COMMITTED || it.canCorrect || it.conflict })
        item { TextButton(onClick=m::clearResult,enabled=!m.busy) { Text(if(m.verified) "返回账单" else "读取最新账单重新处理") } }
}

@Composable
internal fun ImportChoice(label: String, value: String, options: Map<String,String>, onPick: (String)->Unit) {
    var showing by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { showing = true }) {
            Text("$label  ${options[value] ?: value}")
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded=showing,onDismissRequest={ showing=false }) {
            options.forEach { (k,v) -> DropdownMenuItem(text={ Text(v) },onClick={ showing=false; onPick(k) }) }
        }
    }
}

@Composable
private fun ImportSourcePage(m: LifeImportModel, pick: ()->Unit) {
    val s = m.source
    var password by remember { mutableStateOf("") }
    var approveFile by rememberSaveable(s.toString()) { mutableStateOf(false) }
    val file = s.getString("mode")=="file"
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Button(onClick=pick,enabled=!m.busy) { Text(s.importText("name") ?: "从手机选择文件") }
        ImportChoice("导入方式",s.getString("mode"),mapOf("review" to "逐笔核对","file" to "原件自动记账")) { m.sourceField("mode",it) }
        Text(if(file) "上传账单原件后，Life 会将可确认的交易记入账本，其余行留待核对。支持平台导出的文本、表格和压缩包，最大 20 MiB。" else "先生成候选账目。核对并确认后，所选交易才会记入账本。")
        if(!file) ImportChoice("文本格式",s.getString("format"),mapOf("csv" to "CSV","json" to "JSON","markdown" to "Markdown")) { m.sourceField("format",it) }
        ImportChoice("账单平台",s.optString("platform"),importPlatforms) { m.sourceField("platform",it) }
        ShadowTextField(s.optString("account"),{ m.sourceField("account",it) },Modifier.fillMaxWidth(),label={ Text("来源账户（选填）") },singleLine=true)
        ShadowTextField(s.optString("zone"),{ m.sourceField("zone",it) },Modifier.fillMaxWidth(),label={ Text("交易时区") },singleLine=true)
        if(file) {
            ShadowTextField(password,{ password=it; approveFile=false },Modifier.fillMaxWidth(),label={ Text("压缩包密码（选填）") },singleLine=true,password = true)
            ShadowTextField(s.optString("member"),{ m.sourceField("member",it) },Modifier.fillMaxWidth(),label={ Text("包内账单路径（有多个文件时）") },singleLine=true)
        }
        Button(enabled=!m.busy && s.importText("uri")!=null,onClick={ if(file && !approveFile) approveFile=true else m.submitSource(password) }) {
            Text(if(!file) "生成核对批次" else if(approveFile) "确认上传并自动记账" else "上传账单原件")
        }
    }
}
