package com.shadow.app.life

import com.shadow.app.ShadowDateField

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState

import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowFilterChip
import com.shadow.app.MarkTile
import com.shadow.app.ShadowTextField

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import org.json.JSONObject
import kotlinx.coroutines.launch

private fun LazyListState.nearLatestReply(): Boolean {
    val layout = layoutInfo
    val last = layout.visibleItemsInfo.lastOrNull() ?: return true
    return last.index == layout.totalItemsCount - 1 && last.offset + last.size - layout.viewportEndOffset < 120
}

private suspend fun LazyListState.scrollToLatestReply(animated: Boolean = false) {
    val index = layoutInfo.totalItemsCount - 1
    if (index < 0) return
    if (animated) animateScrollToItem(index) else scrollToItem(index)
    val layout = layoutInfo
    val last = layout.visibleItemsInfo.lastOrNull { it.index == index } ?: return
    val remaining = last.offset + last.size - layout.viewportEndOffset + layout.afterContentPadding
    if (!isScrollInProgress && remaining > 0) scrollBy(remaining.toFloat())
}

class LifeAssistantActivity:ComponentActivity() {
    companion object {
        internal fun intent(context:Context,owner:ProductSession,page:String="threads",threadId:String?=null,executionId:String?=null):Intent {
            require(page in assistantSections && (threadId==null || page=="threads") && (executionId==null || page=="learning"))
            listOfNotNull(threadId,executionId).forEach(::assistantId)
            return Intent(context,LifeAssistantActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("page",page).putExtra("thread",threadId).putExtra("evidence",executionId)
        }
    }
    private val m by viewModels<LifeAssistantModel>()
    override fun onResume(){super.onResume();m.resume()}
    override fun onPause(){m.pause();super.onPause()}
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent{BotTheme{
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { m.resume() }
            val owner=m.owner;val host=this@LifeAssistantActivity
            val child=rememberLifeChildLauncher(host);val drafts=rememberSaveableStateHolder()
            val back: () -> Unit = {
                when {
                    m.selectedReceipt != null -> m.closeReceipt()
                    m.form != null && m.known && !m.busy && (m.submission == null || m.verified) -> m.cancelForm()
                    m.returnToInitialSection() -> Unit
                    else -> finish()
                }
            }
            BackHandler(onBack=back)
            Scaffold(topBar={ShadowTopAppBar(title={Text(if(m.section=="threads")"生活助手" else assistantSections[m.section].orEmpty())},navigationIcon={
                IconButton(onClick=back){Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回")}
            })}){padding->
                if(owner==null) Box(Modifier.padding(padding).padding(20.dp)){
                    m.error?.let{JournalError(it,m::resume)} ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                } else drafts.SaveableStateProvider(listOf(owner.accountId,owner.subjectId,owner.generation).joinToString("|")) {
                    fun go(section:String,id:String?=null,evidence:String?=null){child(intent(host,owner,section,id,evidence))}
                    var prompt by rememberSaveable(m.thread){mutableStateOf("")}
                    var title by rememberSaveable{mutableStateOf("")}
                    val receipt=m.selectedReceipt
                    val history = key(m.section) { rememberLazyListState() }
                    val scope = rememberCoroutineScope()
                    var followLatest by rememberSaveable(m.thread) { mutableStateOf(intent.getStringExtra("focusMessage") == null) }
                    val dragging by history.interactionSource.collectIsDraggedAsState()
                    LaunchedEffect(history) {
                        var userScroll = false
                        snapshotFlow { Triple(dragging, history.isScrollInProgress, history.nearLatestReply()) }
                            .collect { (touchDrag, scrolling, atEnd) ->
                                if (touchDrag) userScroll = true
                                if (userScroll) followLatest = atEnd
                                if (!touchDrag && !scrolling) userScroll = false
                            }
                    }
                    LaunchedEffect(m.thread, m.messages.lastOrNull()?.optString("id"), m.run?.id, m.run?.answer?.length,
                        m.busy, receipt, followLatest) {
                        if (m.section == "threads" && m.thread != null && receipt == null && !m.busy && followLatest && m.error == null) {
                            withFrameNanos { }
                            if (history.isScrollInProgress) return@LaunchedEffect
                            history.scrollToLatestReply()
                        }
                    }
                    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                        if (m.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = history, contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            m.error?.let{item{JournalError(it,m::resume)}}
                            if (receipt == null && m.form == null && m.focusedEntry == null && m.thread == null && intent.getStringExtra("entryId") == null) item {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    assistantSections.forEach { (section, label) ->
                                        ShadowFilterChip(section == m.section, { m.selectSection(section) }, label = { Text(label) }, enabled = !m.busy)
                                    }
                                }
                            }
                            when {
                                receipt!=null -> {
                                    item{Text("执行回执",style=MaterialTheme.typography.headlineSmall);Text(receipt.capability);SelectionContainer{Text(receipt.id)}}
                                    items(receipt.targets()){t -> OutlinedButton(onClick={child(LifeDayDetailActivity.intent(host,owner,t))}){Text("查看原记录 · ${assistantResourceName(t.kind)}")}}
                                    if(receipt.targets().isEmpty()) item{Text("本次执行的资源编号")}
                                    items(receipt.resources){(kind,id,rev)->SelectionContainer{Text("${assistantResourceName(kind)}  $id  ·  版本 $rev")}}
                                    item{Button(onClick={go("learning",evidence=receipt.id)}){Text("用这份回执记录经验")}}
                                }
                                m.section!="threads" && m.form!=null -> item{AssistantEditor(m)}
                                m.focusedEntry!=null -> item {
                                    val entry=requireNotNull(m.focusedEntry)
                                    AssistantRow(m.section, entry,m::edit)
                                    AssistantEntryDiscussion(host,owner,m.section,entry.getString("id"))
                                }
                                m.section!="threads" -> {
                                    item{AssistantFilters(m)}
                                    if(m.items.isEmpty() && m.error==null && !m.busy)item{ShadowEmptyState(Mark.Assistant, "当前条件下没有记录。")}
                                    val groupKey = if (m.section == "tasks") "state" else "kind"
                                    for ((group, rows) in m.items.groupBy { it.optString(groupKey) }) {
                                        val label = assistantLabels[group] ?: group
                                        if (label.isNotBlank()) item { Text("$label · ${rows.size}", style = MaterialTheme.typography.titleMedium) }
                                        items(rows,key={it.getString("id")}) { row ->
                                            AssistantRow(m.section, row, m::edit, groupKey)
                                            AssistantEntryDiscussion(host,owner,m.section,row.getString("id"))
                                        }
                                    }
                                    if(m.next!=null)item{TextButton(onClick=m::moreItems,enabled=!m.busy){Text("更多记录")}}
                                }
                                m.thread==null -> {
                                    item {
                                        ShadowCard(padding = 14.dp) {
                                            ShadowTextField(title, { title = it.take(500) }, Modifier.fillMaxWidth(),
                                                label = { Text("新会话标题（选填）") }, singleLine = true)
                                            Button(enabled = !m.busy && !m.uncertain, onClick = { m.create(title) { id -> title = ""; go("threads", id) } }) {
                                                Text("创建会话")
                                            }
                                        }
                                    }
                                    if(m.uncertain)item{AssistantUnknown(m,true)}
                                    item { LifeSectionTitle("历史会话") }
                                    if(m.threads.isEmpty() && !m.busy && m.error==null)item{ShadowEmptyState(Mark.Assistant, "当前账号还没有可读取的会话。")}
                                    items(m.threads,key={it.getString("id")}){t->
                                        ShadowCard(onClick = { go("threads", t.getString("id")) }, padding = 14.dp) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                MarkTile(Mark.Assistant)
                                                Column(Modifier.weight(1f)) {
                                                    Text(t.getString("title"), style = MaterialTheme.typography.titleMedium)
                                                    t.importText("last_message")?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                                                }
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    item { LifeRecordDiscussion(host,owner,com.shadow.bot.ResourceRef("life.assistant_thread",requireNotNull(m.thread))) }
                                    m.focusedMessage?.let { message->item {
                                        Text("定位到的消息",style=MaterialTheme.typography.labelLarge)
                                        SelectionContainer{Text(message.getString("text"))}
                                        LifeRecordDiscussion(host,owner,com.shadow.bot.ResourceRef("life.assistant_message",message.getString("id"),parentId=m.thread))
                                    } }
                                    if(m.earlier!=null)item{TextButton(onClick=m::moreMessages,enabled=!m.busy){Text("更早的对话")}}
                                    items(m.messages,key={it.getString("id")}){msg->
                                        AssistantMessage(msg.getString("role")=="user", msg.getString("content"),
                                            assistantClock(msg.importText("created_at"))) {
                                            LifeRecordDiscussion(host,owner,com.shadow.bot.ResourceRef("life.assistant_message",msg.getString("id"),parentId=m.thread))
                                        }
                                    }
                                    val run=m.run
                                    if(run!=null) {
                                        item{Text("运行进度  ${assistantLabels[run.status] ?: run.status}",style=MaterialTheme.typography.titleMedium)}
                                        if(m.pendingAnswer.isNotBlank()) item(key = "run-answer-${run.id}") {
                                            AssistantMessage(false, m.pendingAnswer, streaming = run.status == "running") {}
                                        }
                                        if(run.prompt.isNotBlank() && run.status=="awaiting_input" && !run.answer.contains(run.prompt))item{Text(run.prompt)}
                                        if(run.status=="running")item{OutlinedButton(onClick=m::stop,enabled=run.synced && !m.busy){Text("中断这次运行")}}
                                        items(run.operations,key={it.id}){op->OutlinedButton(onClick={m.receipt(op)},enabled=!m.busy){Text("查看已保存的回执 · ${op.capability}")}}
                                    }
                                    if(m.runs.size>1)item{
                                        ImportChoice("查看运行", run?.id.orEmpty(), m.runs.associate { r ->
                                            val status = r.getString("status")
                                            r.getString("id") to listOfNotNull(assistantLabels[status] ?: status,
                                                assistantClock(r.importText("started_at"))).joinToString(" · ")
                                        }, m::selectRun)
                                    }
                                    if(m.uncertain)item{AssistantUnknown(m,false)}
                                }
                            }
                        }
                        if (m.section == "threads" && m.thread != null && receipt == null) {
                            val hasNewer by remember(history) { derivedStateOf {
                                history.layoutInfo.totalItemsCount > 0 && !history.nearLatestReply()
                            } }
                            if (hasNewer) TextButton(onClick = {
                                scope.launch {
                                    history.scrollToLatestReply(animated = true)
                                    followLatest = true
                                }
                            },
                                modifier = Modifier.align(Alignment.End)) { Text("查看最新") }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ShadowTextField(prompt, { prompt = it }, Modifier.weight(1f), label = { Text("给生活助手发消息") }, maxLines = 3)
                                Button(onClick = { m.send(prompt) { prompt = ""; followLatest = true } },
                                    enabled = prompt.isNotBlank() && !m.busy && !m.uncertain && m.run?.status != "running") { Text("发送") }
                            }
                        }
                    }
                }
            }
        }}
    }
}
private fun assistantResourceName(k:String)=mapOf("meal" to "餐食","purchase" to "购买","money_entry" to "收支","measurement" to "测量","trip" to "旅程",
    "library_item" to "资料","owned_item" to "物品","project" to "项目","recipe" to "菜谱","return_case" to "购买售后","health_measurement" to "健康测量").getOrDefault(k,k)
@Composable private fun AssistantUnknown(m:LifeAssistantModel,create:Boolean){
    Text(if(create)"创建会话时连接中断，请先查看历史会话。" else "发送结果暂时未知，请先在原会话核对消息和运行。")
    TextButton(onClick=m::checkAttempt,enabled=!m.busy){Text("重新读取历史")}
    TextButton(onClick=m::newAttempt,enabled=!m.busy){Text(if(create)"已核对，再创建会话" else "已核对，继续编写消息")}
}
@Composable private fun AssistantFilters(m:LifeAssistantModel){
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        if(m.section!="tasks") {
            ShadowDateField(m.on, "查看日期", !m.busy, clearable = false) { m.filter(it, m.all) }
        }
        ShadowFilterChip(selected = m.all, enabled = !m.busy, onClick = { m.filter(m.on, !m.all) },
            label = { Text(if (m.section == "tasks") "包括已完成和已取消任务" else "包括归档或已失效记录") })
        Button(enabled=!m.busy,onClick={m.edit(null)}){Text("新建${assistantSections[m.section]}")}
    }
}
@Composable private fun AssistantRow(section: String, row: JSONObject, edit: (JSONObject)->Unit, groupedBy: String? = null) {
    val mark = when (section) { "tasks" -> Mark.Investment; "intentions" -> Mark.Life; else -> Mark.Library }
    ShadowCard(onClick = { edit(row) }, padding = 16.dp) {
        val meta = listOfNotNull(
            assistantScopes[row.importText("scope")],
            assistantLabels[row.importText("kind")].takeUnless { groupedBy == "kind" },
            assistantLabels[row.importText("state")].takeUnless { groupedBy == "state" },
        )
        if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = mark.ink)
        Text(row.importText("statement") ?: row.getString("title"), style = MaterialTheme.typography.titleMedium)
        when (section) {
            "tasks" -> {
                AssistantTaskSteps(row.importText("current_step"), row.importText("next_step"))
                val missing = row.optJSONArray("missing")?.let { values -> (0 until values.length()).map(values::getString) }.orEmpty()
                if (missing.isNotEmpty()) Text("待补材料 · " + missing.joinToString("、"), color = Mark.Money.ink)
                if (row.optJSONObject("lease")?.optBoolean("active") == true) Text("助手正在处理这项任务。")
            }
            "intentions" -> {
                val conditions = listOfNotNull(
                    row.importText("minutes")?.let { "时间上限 $it 分钟" },
                    row.importText("amount")?.let { "预算 $it ${row.importText("currency").orEmpty()}" },
                    row.importText("valid_from")?.let { "$it 起" },
                    row.importText("valid_to_exclusive")?.let { "$it 起失效" },
                    row.importText("goal_outcome")?.let { assistantLabels[it] ?: it },
                )
                if (conditions.isNotEmpty()) DataCaption(conditions.joinToString(" · "))
            }
            "learning" -> {
                row.importText("outcome")?.let { DataCaption("实践结果 · " + (assistantLabels[it] ?: it)) }
                row.importText("limitations")?.let { EvidenceLine("适用限制", it) }
                val receipts = row.optJSONArray("operation_ids")?.length() ?: 0
                if (receipts > 0) DataCaption("来源回执 · $receipts 份")
            }
        }
        if (!row.optBoolean("evidence_current", true)) Text("来源已经变化，请重新核对。", color = MaterialTheme.colorScheme.error)
    }
}

@Composable private fun AssistantTaskSteps(current: String?, next: String?) {
    val steps = listOfNotNull(current?.let { "当前" to it }, next?.let { "下一步" to it })
    if (steps.isEmpty()) return
    val ink = Mark.Health.ink
    val divider = MaterialTheme.colorScheme.outlineVariant
    Column {
        steps.forEachIndexed { index, (label, detail) ->
            Row(Modifier.fillMaxWidth().drawBehind {
                val inset = 4.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - inset else inset
                val center = Offset(x, size.height / 2)
                val radius = 3.dp.toPx()
                if (index > 0) drawLine(divider, Offset(x, 0f), Offset(x, center.y - radius), strokeWidth = 1.dp.toPx())
                if (index < steps.lastIndex) drawLine(divider, Offset(x, center.y + radius), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                drawCircle(ink, radius, center, style = if (label == "当前") Fill else Stroke(1.5.dp.toPx()))
            }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, color = ink, style = MaterialTheme.typography.labelMedium)
                Text(detail, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable private fun EvidenceLine(label: String, value: String) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.bodyMedium)
}

@Composable private fun AssistantEntryDiscussion(host:ComponentActivity, owner:ProductSession, section:String, id:String) {
    val kind=when(section) { "tasks" -> "assistant_task"; "intentions" -> "assistant_intention"; "learning" -> "assistant_learning"; else -> return }
    LifeRecordDiscussion(host,owner,com.shadow.bot.ResourceRef("life.$kind",id))
}

private fun assistantClock(value: String?): String? = value?.let {
    runCatching {
        java.time.OffsetDateTime.parse(it.replace(' ', 'T')).atZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }.getOrNull()
}

@Composable private fun AssistantMessage(fromUser: Boolean, message: String, time: String? = null,
    streaming: Boolean = false, discussion: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (fromUser) Alignment.End else Alignment.Start) {
        Text(listOfNotNull(if (fromUser) "我" else "生活助手", time).joinToString(" · "),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(Modifier.widthIn(max = 560.dp), shape = MaterialTheme.shapes.medium,
            color = if (fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            contentColor = if (fromUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface) {
            SelectionContainer {
                val padding = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                if (fromUser || streaming) Text(message, padding)
                else com.shadow.app.MarkdownText(message, padding)
            }
        }
        discussion()
    }
}
