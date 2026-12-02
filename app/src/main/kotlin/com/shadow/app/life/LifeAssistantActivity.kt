package com.shadow.app.life

import com.shadow.app.Mark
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
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import org.json.JSONObject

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
            val owner=m.owner;val host=this@LifeAssistantActivity
            val child=rememberLifeChildLauncher(host);val drafts=rememberSaveableStateHolder()
            val back={ if(m.selectedReceipt!=null)m.closeReceipt() else if(m.form!=null && m.known && !m.busy && (m.submission==null || m.verified))m.cancelForm() else finish() }
            BackHandler(onBack=back)
            Scaffold(topBar={TopAppBar(title={Text(if(m.section=="threads")"生活助手" else assistantSections[m.section].orEmpty())},navigationIcon={
                IconButton(onClick=back){Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回")}
            })}){padding->
                if(owner==null) Box(Modifier.padding(padding).padding(20.dp)){
                    m.error?.let{JournalError(it,m::resume)} ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                } else drafts.SaveableStateProvider(listOf(owner.accountId,owner.subjectId,owner.generation).joinToString("|")) {
                    fun go(section:String,id:String?=null,evidence:String?=null){child(intent(host,owner,section,id,evidence))}
                    var prompt by rememberSaveable(m.thread){mutableStateOf("")}
                    var title by rememberSaveable{mutableStateOf("")}
                    val receipt=m.selectedReceipt
                    LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        if(m.busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                        m.error?.let{item{JournalError(it,m::resume)}}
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
                                AssistantRow(entry,m::edit)
                                AssistantEntryDiscussion(host,owner,m.section,entry.getString("id"))
                            }
                            m.section!="threads" -> {
                                item{AssistantFilters(m)}
                                if(m.items.isEmpty() && m.error==null && !m.busy)item{Text("当前条件下没有记录。")}
                                items(m.items,key={it.getString("id")}) {row->AssistantRow(row,m::edit);AssistantEntryDiscussion(host,owner,m.section,row.getString("id"))}
                                if(m.next!=null)item{TextButton(onClick=m::moreItems,enabled=!m.busy){Text("更多记录")}}
                            }
                            m.thread==null -> {
                                item{ImportChoice("工作区","threads",assistantSections){if(it!="threads")go(it)}}
                                item{ShadowTextField(title,{title=it.take(500)},Modifier.fillMaxWidth(),label={Text("新会话标题（选填）")},singleLine=true)
                                    Button(enabled=!m.busy && !m.uncertain,onClick={m.create(title){id->title="";go("threads",id)}}){Text("创建会话")}}
                                if(m.uncertain)item{AssistantUnknown(m,true)}
                                item{Text("历史会话",style=MaterialTheme.typography.titleLarge)}
                                if(m.threads.isEmpty() && !m.busy && m.error==null)item{Text("当前账号还没有可读取的会话。")}
                                items(m.threads,key={it.getString("id")}){t->
                                    OutlinedCard(onClick={go("threads",t.getString("id"))},modifier=Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp)){
                                        Text(t.getString("title"),style=MaterialTheme.typography.titleMedium)
                                        t.importText("last_message")?.let{Text(it.take(160),maxLines=3)}
                                    }}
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
                                    AssistantMessage(msg.getString("role")=="user", msg.getString("content")) {
                                        LifeRecordDiscussion(host,owner,com.shadow.bot.ResourceRef("life.assistant_message",msg.getString("id"),parentId=m.thread))
                                    }
                                }
                                val run=m.run
                                if(run!=null) {
                                    item{Text("运行进度  ${assistantLabels[run.status] ?: run.status}",style=MaterialTheme.typography.titleMedium)}
                                    if(run.status=="running" && run.answer.isNotBlank())item{AssistantMessage(false,run.answer){}}
                                    if(run.prompt.isNotBlank() && run.status=="awaiting_input")item{Text(run.prompt)}
                                    if(run.status=="running")item{OutlinedButton(onClick=m::stop,enabled=run.synced && !m.busy){Text("中断这次运行")}}
                                    items(run.operations,key={it.id}){op->OutlinedButton(onClick={m.receipt(op)},enabled=!m.busy){Text("查看已保存的回执 · ${op.capability}")}}
                                }
                                if(m.runs.size>1)item{
                                    ImportChoice("查看运行",run?.id.orEmpty(),m.runs.associate{r->r.getString("id") to "${assistantLabels[r.getString("status")]} · ${r.getString("started_at")}"} ,m::selectRun)
                                }
                                if(m.uncertain)item{AssistantUnknown(m,false)}
                                item{ShadowTextField(prompt,{prompt=it},Modifier.fillMaxWidth(),label={Text("给生活助手发消息")},maxLines=6)
                                    Button(onClick={m.send(prompt){prompt=""}},enabled=prompt.isNotBlank() && !m.busy && !m.uncertain && run?.status!="running"){Text("发送")}}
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
    var day by rememberSaveable(m.on){mutableStateOf(m.on)}
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        if(m.section!="tasks") {
            ShadowTextField(day,{day=it},Modifier.fillMaxWidth(),label={Text("查看日期")},singleLine=true)
            TextButton(onClick={m.filter(day,m.all)},enabled=!m.busy){Text("按日期查看")}
        }
        Row {Checkbox(checked=m.all,enabled=!m.busy,onCheckedChange={m.filter(day,it)})
            Text(if(m.section=="tasks")"包括已完成和已取消任务" else "包括归档或已失效记录",Modifier.padding(top=12.dp))}
        Button(enabled=!m.busy,onClick={m.edit(null)}){Text("新建${assistantSections[m.section]}")}
    }
}
@Composable private fun AssistantRow(r:JSONObject,edit:(JSONObject)->Unit){
    OutlinedCard(onClick={edit(r)},modifier=Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text(r.importText("statement") ?: r.getString("title"),style=MaterialTheme.typography.titleMedium)
        Text(listOfNotNull(assistantLabels[r.importText("state")],assistantScopes[r.importText("scope")],assistantLabels[r.importText("kind")]).joinToString(" · "))
        r.importText("current_step")?.let { ItineraryLine(null,"当前",it,null) }
        r.importText("next_step")?.let { ItineraryLine(null,"下一步",it,null) }
        r.importText("limitations")?.let { Text("适用限制",style=MaterialTheme.typography.labelMedium); Text(it) }
        if(r.optJSONObject("lease")?.optBoolean("active")==true)Text("助手正在处理这项任务。")
        if(!r.optBoolean("evidence_current",true))Text("来源已经变化，请重新核对。")
    }}
}


@Composable private fun AssistantEntryDiscussion(host:ComponentActivity, owner:ProductSession, section:String, id:String) {
    val kind=when(section) { "tasks" -> "assistant_task"; "intentions" -> "assistant_intention"; "learning" -> "assistant_learning"; else -> return }
    LifeRecordDiscussion(host,owner,com.shadow.bot.ResourceRef("life.$kind",id))
}

@Composable private fun AssistantMessage(fromUser: Boolean, message: String, discussion: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (fromUser) Alignment.End else Alignment.Start) {
        Text(if (fromUser) "我" else "生活助手", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(Modifier.widthIn(max = 560.dp), shape = MaterialTheme.shapes.medium,
            color = if (fromUser) Mark.Assistant.wash else MaterialTheme.colorScheme.surface,
            contentColor = if (fromUser) Mark.Assistant.ink else MaterialTheme.colorScheme.onSurface,
            border = if (fromUser) null else androidx.compose.foundation.BorderStroke(.5.dp, MaterialTheme.colorScheme.outlineVariant)) {
            SelectionContainer { Text(message,Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
        }
        discussion()
    }
}
