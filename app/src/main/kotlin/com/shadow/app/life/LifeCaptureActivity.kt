package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowTimeField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

import com.shadow.app.ShadowSwitchRow

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowCard
import com.shadow.app.Mark
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.ShadowChipRow
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowTopAppBar
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.shadow.life.CaptureAppPermissions
import com.shadow.life.ProductSession
import org.json.JSONObject
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class LifeCaptureActivity:ComponentActivity(){
    companion object {
        internal fun intent(context:Context,owner:ProductSession,kind:String?=null,id:String?=null,date:LocalDate?=null):Intent {
            require((kind==null)==(id==null))
            if(kind!=null) CapturePage(kind,requireNotNull(id))
            return Intent(context,LifeCaptureActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("kind",kind).putExtra("id",id).putExtra("day",date?.toString())
        }
    }
    private val model by viewModels<LifeCaptureModel>()
    private val archive by viewModels<CaptureArchiveModel>()
    override fun onResume(){super.onResume();model.onForeground()}
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);enableEdgeToEdge()
        setContent{BotTheme{
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp, model::ownerChanged)
            val launch=rememberLifeChildLauncher(this)
            val jobs=rememberCoroutineScope()
            val files=rememberCaptureFilePickers(archive)
            val pages = rememberSaveableStateHolder()
            var section by rememberSaveable { mutableStateOf(model.landingTab) }
            var sectionHistory by rememberSaveable { mutableStateOf(emptyList<String>()) }
            fun selectSection(next: String) {
                if (section == next) return
                val visited = sectionHistory + section
                val earlier = visited.indexOf(next)
                sectionHistory = if (earlier < 0) visited else visited.take(earlier)
                section = next
            }
            val sourceSettings = section == "sources" && model.target == null && model.edit == null && model.command == null
            val back = com.shadow.app.rememberDraftBack(model.owner != null && model.draftChanged, model.edit != null && model.busy) {
                if (model.edit != null && model.command == null && !model.busy) model.reset()
                else if (model.owner != null && model.target == null && model.edit == null && model.command == null && sectionHistory.isNotEmpty()) {
                    section = sectionHistory.last()
                    sectionHistory = sectionHistory.dropLast(1)
                } else finish()
            }
            BackHandler(onBack=back)
            val showSections = model.owner != null && model.receipt == null && !model.removed &&
                model.command == null && model.edit == null && model.target == null
            val allowSearch = "life.capture_search" in model.caps
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background){ Column(Modifier.fillMaxSize()
                .nestedScroll(scroll.nestedScrollConnection)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
                ShadowTopAppBar(title = {
                    Text(model.edit?.label ?: when (model.target?.kind) {
                        "recording" -> "录音详情"
                        "activity_capture" -> "活动来源"
                        "capture_order" -> "订单来源"
                        else -> when (section.takeIf { showSections }) {
                            "sources" -> "采集来源"
                            "search" -> "搜索来源"
                            else -> "采集工作区"
                        }
                    })
                }, navigationIcon = {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
                }, scrollBehavior = scroll, actions = {
                    if (showSections) {
                        if (section != "sources") IconButton(onClick = { selectSection("sources") }) {
                            Icon(Icons.Outlined.Settings, "采集来源")
                        }
                        if (section != "search" && allowSearch) IconButton(onClick = { selectSection("search") }) {
                            Icon(Icons.Outlined.Search, "搜索来源")
                        }
                    } else if (model.owner != null && model.edit == null && !sourceSettings) IconButton(onClick = model::resume, enabled = !model.busy && !model.loadingInitial && !model.refreshing) {
                        Icon(Icons.Outlined.Refresh, "刷新采集")
                    }
                })
                val owner = model.owner
                if (showSections && section !in setOf("sources", "search")) CaptureSectionSelector(section, ::selectSection)
                if (!sourceSettings || owner == null) {
                    if (model.busy || model.loadingInitial || owner == null && model.issue == null ||
                        model.refreshing && (model.target != null || section == "search")) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    model.issue?.let { issue ->
                        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                            if (!model.busy && model.edit == null) JournalError(issue, model::resume)
                            else Text(issue, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if(owner!=null){
                    fun open(kind:String,id:String){launch(intent(this@LifeCaptureActivity,owner,kind,id,model.day))}
                    fun linked(kind:String,id:String){
                        when(kind){
                            "library_item" -> launch(LifeReferenceActivity.forAccount(this@LifeCaptureActivity,id,owner.accountId,owner.subjectId))
                            "recording","activity_capture","capture_order" -> open(kind,id)
                            else -> launch(LifeDayDetailActivity.intent(this@LifeCaptureActivity,owner,dayRecordForCard(kind,id,null)))
                        }
                    }
                    val receipt=model.receipt
                    when{
                        receipt!=null -> Column(Modifier.padding(16.dp)){
                            Text(receipt.message)
                            if(receipt.conflict||receipt.canCorrect)TravelButton("重新读取当前版本"){model.reset();model.resume()}
                            else TravelButton(if(receipt.status==JournalStatus.COMMITTED)"重新回读" else "按原请求重试",model::retry)
                        }
                        model.removed -> Text("来源已删除",Modifier.padding(16.dp))
                        model.command!=null -> Text("正在核对本机请求")
                        model.edit!=null -> CaptureForm(model,requireNotNull(model.edit))
                        model.target!=null && model.record!=null -> {
                            val target=requireNotNull(model.target)
                            val row = requireNotNull(model.record)
                            val contentId = if (target.kind == "recording") listOf(target.id, row.optString("asset_version_id"), recordingDuration(row)).joinToString("/")
                                else target.kind + "/" + target.id
                            pages.SaveableStateProvider(libraryOwnerKey(owner, contentId)) {
                                CaptureDetail(model, owner, target, row, ::linked, { start, end, title ->
                                    launch(LifePersonalActivity.clip(this@LifeCaptureActivity, owner, target.id, start, end, title))
                                }) {
                                    dayRecordForCard(target.kind,target.id,null).cardRef()?.let{LifeRecordDiscussion(this@LifeCaptureActivity,owner,it)}
                                }
                            }
                        }
                        model.target == null -> pages.SaveableStateProvider(libraryOwnerKey(owner, "capture-workspace")) {
                            fun devices() {
                                jobs.launch {
                                    val verified = withContext(Dispatchers.IO) {
                                        runCatching { model.app.checkLifeAccount(owner) }.isSuccess
                                    }
                                    if (!verified) model.resume()
                                    else if (model.owner == owner) launch(Intent(this@LifeCaptureActivity, DeviceSettingsActivity::class.java))
                                }
                            }
                            val workspacePages = rememberSaveableStateHolder()
                            if (section == "sources") LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                item { InvestmentShakeSettings(model.app, owner) }
                                item {
                                    ShadowCard(padding = 12.dp) {
                                        ShadowRow(Mark.Scale, "采集权限与设备", titleMaxLines = 2, open = ::devices)
                                        ShadowRowDivider()
                                        ShadowRow(Mark.Money, "订单与应用规则", titleMaxLines = 2, open = { selectSection("orders") })
                                    }
                                }
                            } else workspacePages.SaveableStateProvider("records") {
                                CaptureWorkspace(model, owner, model.workspace, section, ::linked, ::devices, { selectSection("archive") }) {
                                    CaptureArchivePanel(archive, files, model.day, model.caps)
                                }
                            }
                        }
                    }
                }
            }}
        }}
    }
}

private val periods=linkedMapOf("day" to "日报","week" to "周报","month" to "月报")
internal val behaviors=linkedMapOf("unknown" to "待分类","reading" to "阅读","browsing" to "浏览","communication" to "交流","shopping" to "购物","media" to "视听",
    "work" to "工作","learning" to "学习","exercise" to "运动","travel" to "出行","rest" to "休息","other" to "其他")
internal val domains=linkedMapOf("unknown" to "待分类","work" to "工作","growth" to "成长","life" to "生活","health" to "健康","relationships" to "人际","leisure" to "休闲")
internal val activityKinds=mapOf("app_usage" to "应用使用","screen_text" to "屏幕材料","recording" to "录音","manual" to "手记","stay" to "停留")
internal fun captureClock(model:LifeCaptureModel,value:String)=Instant.parse(value).atZone(model.zone).format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))
private fun clockRange(model:LifeCaptureModel,r:JSONObject)=captureClock(model,r.getString("started_at"))+" — "+captureClock(model,r.getString("ended_at"))
private fun orderName(r:JSONObject)=listOfNotNull(capturePlatforms[r.getString("platform")],r.getString("external_id"),captureState[r.getString("status")]).joinToString(" · ")
private fun secTime(ms:Int)="%d:%02d.%03d".format(ms/60000,(ms/1000)%60,ms%1000)

@Composable private fun CaptureWorkspace(model:LifeCaptureModel,owner:ProductSession,w:JSONObject?,section:String,open:(String,String)->Unit,devices:()->Unit,
    openQueue: () -> Unit, archive:@Composable ()->Unit){
    val caps=model.caps
    fun rule(r:JSONObject?){
        val f=r?.let{JSONObject(it.toString())}?:JSONObject().put("revision",0).put("app_package","").put("source_account","")
            .put("platform","generic").put("enabled",true).put("auto_accounting",false)
        f.put("local",r?.let{captureLocalAuto(model.app,owner,it.getString("app_package"))}?:false)
        val pkg=r?.getString("app_package").orEmpty()
        f.put("shake",pkg.isNotEmpty() && CaptureAppPermissions.shake(model.app,owner,pkg))
        f.put("screen",pkg.isNotEmpty() && CaptureAppPermissions.screen(model.app,owner,pkg))
        model.begin(CaptureEdit.Rule,f)
    }
    val orderProgress=if(section=="orders"){
    val dao=model.app.database.commands()
    val attachments by remember(owner) { dao.observeOrderAttachments(owner.accountId,owner.subjectId) }.collectAsState(emptyList())
    val commands by remember(owner) { dao.observeRecentCaptures(owner.accountId,owner.subjectId) }.collectAsState(emptyList())
    val newestReceipt = commands.firstOrNull { it.commandId.startsWith("cmd_payment_") && it.state == "committed" }
    LaunchedEffect(owner,section,newestReceipt?.commandId) {
        if (section=="orders" && newestReceipt!=null) model.refreshOrderProgress(owner)
    }
    val originals=w?.travelRows("image_materials").orEmpty()
    val orderProgress=remember(attachments,commands,originals,model.day) {
        orderCaptureProgress(attachments,commands,originals,model.day,model.zone)
    }
    val watching=orderProgress.any { it.pending && it.savedAt.isAfter(Instant.now().minusSeconds(3600)) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner,section,watching,lifecycle) {
        if (section!="orders" || !watching) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { delay(15000); model.refreshOrderProgress(owner) }
        }
    }
        orderProgress
    }else emptyList()
    var orderFilter by rememberSaveable { mutableStateOf("全部订单") }
    var showOlderProgress by rememberSaveable(model.day) { mutableStateOf(false) }
    val tabPages = rememberSaveableStateHolder()
    tabPages.SaveableStateProvider(section) {
      key(model.day) {
        var grouped by rememberSaveable { mutableStateOf(section!="activities") }
        val available=section in listOf("activities","reviews","search") && "life.capture_moments" in caps
        if(available)ShadowChipRow{
            ShadowFilterChip(grouped,{grouped=true},label={Text(if(section=="reviews")"凭证回顾" else "浏览片段")})
            ShadowFilterChip(!grouped,{grouped=false},label={Text(when(section){
                "activities"->"原始活动与补采"
                "reviews"->"报告与时长"
                else->"逐条搜索"
            })})
        }
        LaunchedEffect(owner,w,section,available,grouped){
            if(w!=null && !(available&&grouped))model.readSection(owner,w,section)
        }
        if(available && grouped) {
            if(w!=null)CaptureMomentsPanel(model,owner,section=="reviews",open,devices)
        }
        else if (section == "search" && "life.capture_search" in caps) CaptureSearchPanel(model, owner, open)
        else ShadowRefresh(model.refreshing, model::resume, "刷新采集记录", Modifier.fillMaxSize(),
            enabled = !model.loadingInitial && !model.busy) {
        LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        if (section != "archive") item(key="day"){JournalDateSelector(model.day,model::chooseDay);model.message?.let{Text(it)}}
        if(section=="orders") item(key="takeout-reminders"){TakeoutReminderSettings(model.app, owner)}
        if(section=="orders" && orderProgress.isNotEmpty()) {
            item(key="order-progress-heading"){TravelHeading("长图同步与识别")}
            val shown = if (showOlderProgress) orderProgress else orderProgress.take(4)
            items(shown,key={"order-progress/"+it.batchId}){
                OrderCaptureProgressCard(it, model, runCatching { CaptureAppPermissions.sync(model.app,owner) }.getOrDefault(true), openQueue)
            }
            if (orderProgress.size > 4) item(key = "order-progress-more") {
                TextButton(onClick = { showOlderProgress = !showOlderProgress }) { Text(if (showOlderProgress) "收起较早批次" else "查看全部 ${orderProgress.size} 批") }
            }
        }
        if (w == null) {
            if (section == "archive") item { CaptureQueuePanel(model,owner,null) }
            return@LazyColumn
        }
        when(section){
            "archive"->item{archive();CaptureQueuePanel(model,owner,w)}
            "search"->item{Text("当前服务未提供来源搜索。")}
            "recordings"->{
                item {
                    ShadowCard(padding = 12.dp) {
                        ShadowRow(Mark.Library, "录音与设备", open = devices)
                    }
                }
                if(w.travelRows("recordings").isEmpty())item{ShadowEmptyState(Mark.Library, "当天没有录音片段。")}
                items(w.travelRows("recordings"), key = { "recording/" + it.getString("id") }) { r ->
                    CaptureIntervalCard(r, model.zone, captureState[r.getString("state")]) { open("recording",r.getString("id")) }
                }
                if(w.travelText("recordings_next_before_id")!=null)item{TravelButton("更多录音"){model.more(true)}}
                model.policy?.let{p->item{val settings=p.getJSONObject("policy")
                    TravelHeading("原音存储");Text("共 ${p.getLong("recorded_seconds")/60} 分钟 · ${p.getLong("audio_bytes")/1024} KiB")
                    Text("待处理 ${p.getInt("queued_recordings")} · 失败 ${p.getInt("failed_recordings")}")
                    if(CaptureEdit.Policy.cap in caps)TravelButton("设置处理预算与保存期限"){
                        model.begin(CaptureEdit.Policy,JSONObject(settings.toString()).put("revision",p.getInt("revision")))}
                    if(CaptureEdit.Cleanup.cap in caps && (!settings.isNull("audio_keep_days")||!settings.isNull("screen_keep_days")))
                        TravelButton("按保存期限清理"){model.begin(CaptureEdit.Cleanup,JSONObject())}
                    for(deleted in p.travelRows("recent_deletions"))Text("已删除 · "+captureClock(model,deleted.getString("deleted_at")))
                    Text(settings.travelText("audio_keep_days")?.let{"普通原音保留 $it 天"}?:"原音未设置定期清理")
                }};model.partial["policy"]?.let{item{JournalError(it,model::resume)}}
            }
            "activities"->{
                item{CaptureUsageImport(model,owner)
                    if(CaptureEdit.Manual.cap in caps)TravelButton("手动记录一段活动"){
                        model.begin(CaptureEdit.Manual,JSONObject().put("time",java.time.LocalTime.now(model.zone).withSecond(0).withNano(0).toString())
                            .put("title","").put("minutes","").put("device_id",model.app.sessions.installationId()).put("source_id","manual_"+java.util.UUID.randomUUID().toString().replace("-","")))
                    }}
                model.partial["activities"]?.let{item{JournalError(it,model::resume)}}
                model.activity?.let{a->
                    item {
                        ShadowCard(padding = 14.dp) {
                            LifeSectionTitle("当天的采集活动")
                            ValueFacts(listOf("应用使用" to usageDuration(a.getLong("usage_seconds")),
                                "已采集活动" to "${a.getInt("total")} 条"))
                        }
                    }
                    if (a.travelRows("items").isEmpty()) item { ShadowEmptyState(Mark.Library, "当天没有已采集的活动。") }
                    items(a.travelRows("items"), key = { "activity/" + it.getString("id") }) { r ->
                        CaptureIntervalCard(r, model.zone, activityKinds[r.getString("kind")]) { open("activity_capture",r.getString("id")) }
                    }
                    if(a.travelText("next_before_id")!=null)item{TravelButton("更多活动"){model.more(false)}}
                }
                if(model.activity==null&&model.partial["activities"]==null)item{if("life.activities" in caps)LinearProgressIndicator() else Text("当前账号未授权查看活动明细。")}
            }
            "orders"->{
                val orders = w.travelRows("orders")
                val ungrouped = w.ungroupedPayments()
                val total = orders.size + ungrouped.size
                val shown = orders.filter { it.matchesOrderFilter(orderFilter) }
                val materials = ungrouped.filter { it.matches(orderFilter) }
                item {
                    ShadowChipRow {
                        val labels = linkedMapOf("全部订单" to "全部", "待核对" to "待核对", "已关联账目" to "已关联")
                        for ((key, label) in labels) ShadowFilterChip(orderFilter == key, { orderFilter = key },
                            label = { Text(label, style = MaterialTheme.typography.labelMedium) })
                    }
                    if (total > 0) DataCaption("当天已加载 $total 份订单材料")
                }
                if (shown.isEmpty() && materials.isEmpty()) item {
                    ShadowEmptyState(Mark.Money, if (total==0) "当天没有订单材料。" else "当天没有符合筛选条件的订单。")
                }
                items(materials, key = { "payment/" + it.captureId }) { result ->
                    UngroupedPaymentCard(result) { open("activity_capture",result.captureId) }
                    result.relatedRecordId?.let { id -> TravelButton("查看相关消费线索"){open("money_entry",id)} }
                }
                items(shown, key = { "order/" + it.getString("id") }) { r ->
                    CaptureOrderCard(r) { open("capture_order", r.getString("id")) }
                    r.travelText("related_record_id")?.let { id -> TravelButton("查看相关消费线索"){open("money_entry",id)} }
                }
                val editable = CaptureEdit.Rule.cap in caps && "life.capture_record" in caps
                val rules = w.travelRows("rules")
                if (editable || rules.isNotEmpty()) item {
                    TravelHeading("应用采集规则")
                    if (editable) TravelButton("添加应用规则") { rule(null) }
                }
                items(rules) { row ->
                    ShadowCard(padding = 14.dp) {
                        Text(lifeApplicationName(row.getString("app_package")), style = MaterialTheme.typography.titleSmall)
                        DataCaption(listOfNotNull(capturePlatforms[row.getString("platform")], row.getString("source_account"),
                            if (row.getBoolean("enabled")) "已启用" else "已关闭",
                            "自动记账".takeIf { row.getBoolean("auto_accounting") }).joinToString(" · "))
                        if (editable && row.has("revision")) TextButton(onClick = { rule(row) }) { Text("编辑规则") }
                    }
                }
            }
            "originals"->{
                val originals=w.travelRows("image_materials");val meals=w.optJSONArray("recorded_meals")?.mealRows().orEmpty()
                if (originals.isEmpty() && meals.isEmpty()) item {
                    ShadowEmptyState(Mark.Library, if (w.has("recorded_meals")) "当天没有可见的截图资料或餐食。" else "当天没有可见的截图资料。")
                }
                if (originals.isNotEmpty()) item { TravelHeading("截图原件") }
                items(originals, key = { "library/" + it.getString("item_id") }) { r ->
                    CaptureSourceRow(r.getString("title"), r.travelText("captured_at")?.let { captureClock(model,it) }
                        ?: r.travelText("captured_on").orEmpty(), Icons.AutoMirrored.Outlined.List) { open("library_item",r.getString("item_id")) }
                }
                if (meals.isNotEmpty()) item { TravelHeading("当天餐食") }
                items(meals, key = { "meal/" + it.getString("meal_id") }) { r ->
                    CaptureSourceRow(mealLabels[r.getString("meal_type")] ?: "已记录餐食", "", Icons.Outlined.DateRange) { open("meal", r.getString("meal_id")) }
                }
            }
            "reviews"->{
                if (w.travelRows("reviews").isEmpty()) item { ShadowEmptyState(Mark.Library, "当天还没有采集回顾。") }
                if(CaptureEdit.Review.cap in caps)item{TravelButton("生成回顾"){model.begin(CaptureEdit.Review,JSONObject().put("period","day"))}}
                for(r in w.travelRows("reviews")){
                    item{TravelHeading(periods[r.getString("period")].orEmpty()+" · "+r.getString("from_on"))
                        Text(if(r.getBoolean("stale"))"来源已变化，可重新生成。" else r.getString("body"))}
                    if(!r.getBoolean("stale"))items(r.travelRows("source_refs")){source->
                        TravelButton(source.getString("title")){open("activity_capture",source.getString("id"))}
                    }
                }
                model.partial["insights"]?.let{item{JournalError(it,model::resume)}}
                if(model.insights!=null)item{CaptureAnalysis(model,owner)}
            }
        }
        if(w.optBoolean("truncated") && section in listOf("orders","originals"))item{Text("当日列表达到服务显示上限。")}
      } } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun CaptureDetail(model:LifeCaptureModel,owner:ProductSession,target:CapturePage,row:JSONObject,open:(String,String)->Unit,
    clip:(Int,Int,String)->Unit,discussion:@Composable ()->Unit){
    val duration=if(target.kind=="recording")recordingDuration(row)else 0
    var start by rememberSaveable(target.id, duration){mutableIntStateOf(0)}
    var end by rememberSaveable(target.id, duration){mutableIntStateOf(duration)}
    var draggedRange by remember(target.id, duration) { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        item {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (target.kind == "capture_order") orderName(row) else row.getString("title"), style = MaterialTheme.typography.headlineSmall)
                    if (target.kind == "capture_order") Text("来源账号 · " + row.getString("source_account"), style = MaterialTheme.typography.bodyMedium)
                    else Text(clockRange(model,row), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if(!row.optBoolean("assistant_excluded"))discussion();model.message?.let{Text(it)}
        }
        when(target.kind){
            "recording"->{
                item{Text(captureState[row.getString("state")] ?: row.getString("state"));row.travelText("error")?.let{Text(it,color=MaterialTheme.colorScheme.error)}}
                if(row.getBoolean("audio_available"))item{
                    val range = draggedRange ?: (start.toFloat()..end.toFloat())
                    Text("选段 ${secTime(range.start.toInt())} — ${secTime(range.endInclusive.toInt())}")
                    if (duration > 1) {
                        val slider = remember(duration) {
                            RangeSliderState(range.start, range.endInclusive, trackRange = 0f..duration.toFloat())
                        }
                        // A new selection may lie entirely beyond the previous end.
                        if (range.start > slider.endValue) {
                            slider.endValue = range.endInclusive
                            slider.startValue = range.start
                        } else {
                            slider.startValue = range.start
                            slider.endValue = range.endInclusive
                        }
                        RangeSlider(state = slider, onValueChange = { draggedRange = it },
                            onValueChangeFinished = {
                                draggedRange?.let {
                                    start = it.start.toInt().coerceIn(0, duration - 1)
                                    end = it.endInclusive.toInt().coerceIn(start + 1, duration)
                                }
                                draggedRange = null
                            })
                    }
                    val segment=remember(target.id,row,start,end){JSONObject().put("start_ms",start).put("end_ms",end).put("asset_version_id",row.getString("asset_version_id"))}
                    LifeClipPlayback(model.app,owner,segment)
                    if("life.save_clip" in model.caps)TravelButton("保存为精选片段"){clip(start,end,row.getString("title"))}
                    if(start!=0 || end!=duration)TravelButton("选整段"){start=0;end=duration}
                }else item{Text("原音已过保留期。")}
                val spans=row.travelRows("spans")
                item { TravelHeading("转写文字") }
                if (spans.isEmpty()) item { Text(when (row.getString("state")) {
                    "queued", "running" -> "转写完成后会在这里显示文字。"
                    "failed" -> "这段原音未能完成转写。"
                    else -> "这段原音没有转写文字。"
                }) }
                items(spans.size){index->val span=spans[index]
                    val s=span.getInt("start_ms");val e=span.getInt("end_ms")
                    Text(listOfNotNull(secTime(s)+" — "+secTime(e),span.travelText("speaker")).joinToString(" · "));Text(span.getString("text"))
                    if(row.getBoolean("audio_available"))TravelButton("选中这段原音"){start=s;end=e}
                    if(CaptureEdit.Transcript.cap in model.caps&&row.getString("state")=="completed")TravelButton("更正这段文字"){
                        model.begin(CaptureEdit.Transcript,JSONObject().put("index",index).put("text",span.getString("text")).put("start",s).put("end",e).put("revision",row.getInt("revision")))}
                }
                if(CaptureEdit.Protect.cap in model.caps)item{TravelButton(if(row.getBoolean("protected"))"解除原音保留" else "保留原音"){
                    model.begin(CaptureEdit.Protect,JSONObject());model.save()}}
                if(CaptureEdit.DeleteRecording.cap in model.caps && "life.capture_record" in model.caps)item{TravelButton("删除这段录音"){model.begin(CaptureEdit.DeleteRecording,JSONObject())}}
                if(CaptureEdit.Retry.cap in model.caps&&row.getString("state")=="failed")item{TravelButton("重试转写"){model.begin(CaptureEdit.Retry,JSONObject());model.save()}}
            }
            "activity_capture"->{
                item {
                    val payment = row.currentPayment()
                    payment?.let { PaymentFacts(it,model.paymentReceipt) }
                    row.travelText("app_package")?.let { Text(lifeApplicationName(it), style = MaterialTheme.typography.labelMedium) }
                    if (row.getString("device_id") == "recording_processor") TravelButton("打开原始录音") { open("recording", row.getString("source_id")) }
                    row.travelText("library_item_id")?.let { id -> TravelButton("打开资料原件") { open("library_item", id) } }
                    row.travelText("capture_order_id")?.let { id -> TravelButton("查看归集订单") { open("capture_order", id) } }
                    val ledger = if (payment != null) payment.recordId else row.travelText("consumption_record_id")
                        ?: row.optJSONObject("linked_ledger")?.takeIf { it.travelText("state") == "confirmed" }?.travelText("record_id")
                    ledger?.let {
                        id -> TravelButton(if (payment?.isRefund == true) "查看退款流水" else if (payment == null) "查看记账记录" else "查看原账与更正本笔分类") { open("money_entry", id) }
                    }
                    if(payment?.isRefund==true) payment.relatedRecordId?.let { id -> TravelButton("查看原付款") { open("money_entry",id) } }
                    if(payment!=null && !payment.isRefund && ledger==null && "life.day" in model.caps)NearbyPayments(model,owner,row,open)
                    row.travelText("related_consumption_record_id")?.let { id -> TravelButton("查看相关消费线索") { open("money_entry",id) } }
                }
                row.travelText("text")?.let { body -> item {
                    TravelHeading("采集原文")
                    androidx.compose.foundation.text.selection.SelectionContainer { Text(body) }
                } }
                item {
                    if(row.getString("kind")=="screen_text" && CaptureEdit.Visibility.cap in model.caps) {
                        val hidden=row.optBoolean("assistant_excluded")
                        DataCaption("仅影响此页在片段、回顾和助手检索中的可见性，独立保存的订单和账目不变。")
                        TravelButton(if(hidden)"恢复助手可见" else "不供助手使用"){
                            model.begin(CaptureEdit.Visibility,JSONObject().put("excluded",!hidden).put("revision",row.getInt("revision")))
                            model.save()
                        }
                    }
                    if(row.getString("kind")=="screen_text")CaptureOrderEvidence(model,owner,target.id)
                    if(!row.isNull("latitude"))Text("${row.getString("latitude")}, ${row.getString("longitude")} · 精度 ${row.getString("accuracy_m")} 米")
                    Text(listOfNotNull(behaviors[row.travelText("behavior")],domains[row.travelText("life_domain")],row.travelText("project_title")).joinToString(" · "))
                    if(CaptureEdit.Classify.cap in model.caps && "life.projects" in model.caps)TravelButton("更正活动分类"){
                        model.begin(CaptureEdit.Classify,JSONObject().put("revision",row.getInt("classification_revision")).put("behavior",row.getString("behavior")).put("life_domain",row.getString("life_domain")).put("project_id",row.opt("project_id")?:JSONObject.NULL))
                    }
                    if(CaptureEdit.Protect.cap in model.caps)TravelButton(if(row.getBoolean("protected"))"解除长期保留" else "长期保留活动"){
                        model.begin(CaptureEdit.Protect,JSONObject());model.save()}
                    if (CaptureEdit.Archive.cap in model.caps && row.travelText("text") != null && row.isNull("library_item_id")) {
                        TravelButton("另存到生活资料") { model.begin(CaptureEdit.Archive, JSONObject()); model.save() }
                    }
                    if(CaptureEdit.DeleteActivity.cap in model.caps)TravelButton("删除这条活动"){model.begin(CaptureEdit.DeleteActivity,JSONObject())}

                }
            }
            "capture_order"->{
                item{
                    val payment = row.currentPayment()
                    payment?.let { PaymentFacts(it) }
                    if(row.optBoolean("conflict"))Text("多份来源存在冲突，请核对原始材料。")
                    val fields=remember(row){runCatching{JSONObject(row.getString("fields"))}.getOrNull()}
                    val currency = fields?.travelText("currency") ?: row.travelText("currency")
                    fun money(raw: String, code: String? = currency) = if (code == null) raw.decimalText() else lifeMoneyText(raw, code)
                    for((key,label) in mapOf("merchant" to "商户","product" to "商品","payment_method_label" to "扣款方式","paid_amount" to "实付","order_amount" to "订单金额","refund_amount" to "退款观察",
                        "payment_time" to "付款时间","order_time" to (if(payment?.isRefund==true) "退款创建时间" else "下单时间"),"order_id" to "订单号","transaction_id" to "交易号"))
                        fields?.travelText(key)?.let{Text("$label · ${if (key.endsWith("_amount")) money(it) else it}")}
                    fields?.let { details ->
                        if (details.has("complete") && !details.optBoolean("complete")) Text("仍有截图分段待接收或识别。")
                        for(product in details.optJSONArray("items")?.mealRows().orEmpty()) Text(listOfNotNull(
                            product.getString("name"),product.travelText("specification"),product.travelText("quantity")?.let{"×$it"},
                            product.travelText("paid_amount")?.let{"实付 ${money(it, product.travelText("currency") ?: currency)}"},
                            product.travelText("unit_price")?.let{"单价 ${money(it, product.travelText("currency") ?: currency)}"}
                        ).joinToString(" · "))
                        details.travelText("packing_fee")?.let{Text("打包费 ${money(it)}")}
                        details.travelText("delivery_fee")?.let{Text("配送费 ${money(it)}")}
                    }
                    fields?.optJSONObject("takeout")?.let{takeout->
                        Text(if(takeout.optBoolean("amounts_reconciled"))"外卖费用已核对" else "外卖费用待核对")
                        val code = takeout.travelText("currency") ?: currency
                        for(dish in takeout.optJSONArray("items")?.mealRows().orEmpty())Text(listOfNotNull(dish.getString("name")+" ×"+dish.optString("quantity"),
                            dish.travelText("paid_amount")?.let{"实付 ${money(it, dish.travelText("currency") ?: code)}"}).joinToString(" · "))
                        takeout.travelText("packing_fee")?.let{Text("打包费 ${money(it, code)}")}
                        takeout.travelText("delivery_fee")?.let{Text("配送费 ${money(it, code)}")}
                    }
                    val ledger = if(payment!=null)payment.recordId else row.travelText("record_id")
                    ledger?.let{id->TravelButton(if(payment?.isRefund==true)"查看退款流水" else if(payment==null)"查看记账记录" else "查看原账与更正本笔分类"){open("money_entry",id)}}
                    if(payment?.isRefund==true) payment.relatedRecordId?.let { id -> TravelButton("查看原付款") { open("money_entry",id) } }
                    else row.travelText("related_record_id")?.let{id->TravelButton("查看相关消费线索"){open("money_entry",id)}}
                    if(fields!=null && !row.optBoolean("conflict") && payment?.outcome!="conflict" &&
                        row.optString("status")!="cancelled" && canReviewMeal(fields)) OrderMeals(model,owner,fields,ledger)
                    TravelHeading("原始材料 · ${row.getInt("source_count")} 条")
                    val sources=row.optJSONArray("source_ids")
                    if(sources==null)Text("当前服务只提供材料数量。")
                    else for(i in 0 until sources.length())TravelButton("查看第 ${i+1} 条材料"){open("activity_capture",sources.getString(i))}
                }
            }
        }
    }
}

@Composable private fun CaptureForm(model:LifeCaptureModel,action:CaptureEdit){
    val f=model.fields
    fun set(key:String,value:Any){model.set(JSONObject(f.toString()).put(key,value))}
    @Composable fun field(key:String,label:String,enabled:Boolean=true,next:Boolean=false){
        ShadowTextField(if (f.isNull(key)) "" else f.optString(key), { set(key, it) }, Modifier.fillMaxWidth(),
            enabled = enabled && !model.busy, label = { Text(label) }, singleLine = key != "text",
            imeAction = if (next) ImeAction.Next else ImeAction.Unspecified,
            keyboardOptions = KeyboardOptions(keyboardType = if (key in setOf("minutes", "daily_audio_minutes",
                "daily_screenshots", "audio_keep_days", "screen_keep_days")) KeyboardType.Number else KeyboardType.Text))
    }
    @Composable fun toggle(key:String,label:String,enabled:Boolean=true){
        ShadowSwitchRow(label, f.optBoolean(key), { value ->
            val next = JSONObject(f.toString()).put(key, value)
            if (!value && key == "enabled") next.put("auto_accounting", false)
            if (!value && key in setOf("enabled", "auto_accounting")) next.put("local", false)
            model.set(next)
        }, enabled = enabled)
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        item{Text(action.label,style=MaterialTheme.typography.headlineMedium)}
        when(action){
            CaptureEdit.Transcript->item{Text(secTime(f.getInt("start"))+" — "+secTime(f.getInt("end")));field("text","转写")}
            CaptureEdit.Rule->item{
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if(f.getInt("revision")==0){
                        val apps=linkedMapOf("com.eg.android.AlipayGphone" to "支付宝","com.tencent.mm" to "微信","com.taobao.taobao" to "淘宝","com.jingdong.app.mall" to "京东","com.sankuai.meituan" to "美团","com.sankuai.meituan.takeoutnew" to "美团外卖","me.ele" to "饿了么","me.ele.mall" to "饿了么商城")
                        TravelTabs(apps,f.optString("app_package")){pkg->
                            val platform=when(pkg){"com.eg.android.AlipayGphone"->"alipay";"com.tencent.mm"->"wechat";"com.taobao.taobao"->"taobao";"com.jingdong.app.mall"->"jd";"com.sankuai.meituan.takeoutnew"->"meituan";else->"generic"}
                            model.set(JSONObject(f.toString()).put("app_package",pkg).put("platform",platform).put("local",false).put("screen",false).put("shake",false))
                        }
                    }
                    ShadowTextField(f.optString("app_package"),{pkg->model.set(JSONObject(f.toString()).put("app_package",pkg).put("local",false).put("screen",false).put("shake",false))},
                        enabled=f.getInt("revision")==0,modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("应用包名")})
                    TravelTabs(capturePlatforms,f.getString("platform")){p->model.set(JSONObject(f.toString()).put("platform",p)
                        .put("local",f.optBoolean("local") && p in setOf("wechat","alipay")))}
                    field("source_account","来源账号");toggle("enabled","归集订单")
                    toggle("auto_accounting","识别到付款后自动记账",f.getBoolean("enabled"))
                    TravelHeading("本机屏幕采集")
                    Text("需在系统无障碍设置中授权 Shadow。开启屏幕文字后，该应用的可读页面会归入本账号。")
                    toggle("screen","采集该应用的可读屏幕文字")
                    if(f.optString("app_package") in CaptureAppPermissions.shakePackages)
                        toggle("shake","在该应用摇动手机收录单笔订单")
                    if(f.optBoolean("shake") && f.optString("app_package") in setOf("me.ele","me.ele.mall","com.taobao.taobao"))
                        Text("外卖默认读取文字。Android 14 及以上发现疑似漏菜时，可点「本机识别」截取订单窗口补读缺行。只保存订单文字，图片不上传。")
                    if(f.getString("platform") in setOf("wechat","alipay"))
                        toggle("local","在本机识别该应用的付款结果",f.getBoolean("enabled")&&f.getBoolean("auto_accounting"))
                }
            }
            CaptureEdit.Goal->item{
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    field("title","目标名称",next=true);field("minutes","目标分钟数")
                    TravelTabs(mapOf("day" to "每天","week" to "每周"),f.getString("period")){set("period",it)}
                    TravelTabs(mapOf("at_least" to "至少","at_most" to "最多"),f.getString("direction")){set("direction",it)}
                    TravelTabs(mapOf("" to "所有行为")+behaviors,f.travelText("behavior").orEmpty()){set("behavior",it)}
                    TravelTabs(mapOf("" to "所有领域")+domains,f.travelText("life_domain").orEmpty()){set("life_domain",it)}
                    model.owner?.let{CaptureProjectPicker(model,it,f.travelText("project_id").orEmpty()){id->set("project_id",id)}}
                    if(f.has("id"))toggle("active","启用目标")
                }
            }
            CaptureEdit.Manual -> item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    field("title", "活动名称")
                    ShadowTimeField(f.optString("time"), "结束时间", clearable = false) { set("time", it) }
                    field("minutes", "持续分钟数")
                }
            }
            CaptureEdit.Expense->item{Text("将按当前账号可核对的付款金额、时间与交易身份补记消费。同一付款已有记录时会复用。")}
            CaptureEdit.Policy->item{
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    toggle("process_recordings","处理录音");toggle("process_screenshots","处理截图")
                    field("daily_audio_minutes","每日录音额度（分钟）",next=true);field("daily_screenshots","每日截图额度（张）",next=true)
                    field("audio_keep_days","原音保留天数（留空长期保留）",next=true);field("screen_keep_days","屏幕材料保留天数（留空长期保留）")
                    Text("缩短期限后，已转写原音和未保护的屏幕材料可能在下次清理时删除。")
                }
            }
            CaptureEdit.Cleanup->item{Text("依照当前账号保存期限，清理最多 50 条过期屏幕材料及 50 段过期原音。手动保留的内容继续保存。")}
            CaptureEdit.DeleteRecording->item{Text("删除原音与关联转写后，采集和回顾将无法再读取这段录音。")}
            CaptureEdit.Visibility->item{Text("更新本页在片段、回顾与助手中的可见性。")}
            CaptureEdit.Archive->item{Text("将此条采集的正文和来源保存到生活资料。")}
            CaptureEdit.DeleteActivity->item{Text("确认删除本条采集的正文和衍生材料？独立的记账记录继续保留。")}
            CaptureEdit.Review->item{TravelTabs(periods,f.getString("period")){set("period",it)}}
            CaptureEdit.Classify -> item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TravelHeading("行为")
                    TravelTabs(behaviors, f.getString("behavior")) { set("behavior", it) }
                    TravelHeading("生活领域")
                    TravelTabs(domains, f.getString("life_domain")) { set("life_domain", it) }
                    model.owner?.let { CaptureProjectPicker(model, it, f.travelText("project_id").orEmpty()) { id -> set("project_id", id) } }
                    if (model.record?.travelText("app_package") != null) toggle("remember_app", "设置为此应用的默认分类")
                }
            }
            else->Unit
        }
        item {
            val destructive = action in setOf(CaptureEdit.DeleteActivity, CaptureEdit.DeleteRecording, CaptureEdit.Cleanup)
            Button(onClick = model::save, enabled = !model.busy,
                colors = if (destructive) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) { Text(action.label) }
        }
    }
}
