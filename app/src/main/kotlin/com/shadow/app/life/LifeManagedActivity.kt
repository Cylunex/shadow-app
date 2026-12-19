package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowTimeField

import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.BusyMark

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
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import org.json.JSONObject
import java.time.LocalDate

class LifeManagedActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, collection: LifeCollection, id: String? = null): Intent {
            require(collection == LifeCollection.Items || collection == LifeCollection.Plans)
            id?.let(collection::managedPath)
            return Intent(context, LifeManagedActivity::class.java).putExtra("owner", owner.accountId)
                .putExtra("subject", owner.subjectId).putExtra("generation", owner.generation)
                .putExtra("collection", collection.name).putExtra("record", id)
        }
    }
    private val model by viewModels<LifeManagedModel>()
    override fun onResume() { super.onResume(); model.foreground() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { model.foreground() }
            val launchChild = rememberLifeChildLauncher(this@LifeManagedActivity)
            ManagedScreen(model, ::finish, openSource = {kind,id,revision->
                model.owner?.let { managedSourceIntent(this@LifeManagedActivity,it,kind,id,revision) }?.let(launchChild)
            }) { target ->
                val session = model.owner ?: return@ManagedScreen
                launchChild(LifeDayDetailActivity.intent(this@LifeManagedActivity, session, target))
            }
        } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ManagedScreen(model: LifeManagedModel, exit: () -> Unit, openSource:(String,String,Int)->Unit, detail: (DayRecordTarget) -> Unit) {
    val pendingMilestone = model.inlineMilestone
    val edit = model.mode.takeIf { pendingMilestone == null }
    val item = model.collection == LifeCollection.Items
    val title = when {
        model.owner == null -> if (item) "我的物品" else "生活项目"
        edit == ManagedEdit.Item && model.recordId == null -> "新建物品"
        edit == ManagedEdit.Project && model.recordId == null -> "新建项目"
        edit != null -> edit.label
        item -> "管理物品"
        else -> "管理项目"
    }
    val back = com.shadow.app.rememberDraftBack(edit != null && model.owner != null && model.draftChanged, edit != null && model.busy) {
        when {
            model.canDismissInline -> model.dismissInlineFailure()
            edit != null && model.recordId != null && model.owner != null -> model.leaveEditor()
            else -> exit()
        }
    }
    BackHandler(onBack = back)
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = { ShadowTopAppBar(title = { Text(title) }, navigationIcon = {
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
    }, scrollBehavior = scroll) }) { padding ->
        val canRefresh = edit == null && model.owner != null && pendingMilestone == null
        ShadowRefresh(canRefresh && model.busy, model::refresh, "刷新记录", Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), enabled = canRefresh) {
            key(edit, model.recordId) { LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (model.owner == null) {
                    item { val error = model.error
                        if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else JournalError(error, model::foreground) }
                } else if (edit != null) {
                    val receipt = model.receipt
                    if (!model.ready || model.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    model.error?.let { e -> item {
                        if (receipt != null || !model.ready) JournalError(e, model::retry)
                        else Text(e, color = MaterialTheme.colorScheme.error)
                    } }
                    if (receipt != null) {
                        item { Text(receipt.message, style = MaterialTheme.typography.titleMedium) }
                        if (receipt.status != JournalStatus.COMMITTED) item {
                            TextButton(onClick = model::retry, enabled = !model.busy) { Text("重新同步") }
                        }
                        if (receipt.conflict || receipt.canCorrect) item {
                            Button(onClick = model::revise, enabled = !model.busy) {
                                Text(if (receipt.conflict) "载入新版并重新编辑" else "修改后重新提交")
                            }
                        }
                    } else if (model.ready) {
                        managedForm(edit, model.fields, model.busy, model::field, model::save, requireNotNull(model.owner))
                    }
                } else {
                    if (model.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if (pendingMilestone == null) model.error?.let { e -> item { JournalError(e, model::refresh) } }
                    else item {
                        val receipt = model.receipt
                        val error = model.error
                        when {
                            error != null -> JournalError(error, when {
                                receipt != null -> model::retry
                                model.ready -> model::save
                                else -> model::foreground
                            })
                            receipt != null -> DataCaption(receipt.message)
                            model.busy || !model.ready -> DataCaption("正在提交里程碑…")
                            else -> TextButton(onClick = model::save) { Text("继续提交里程碑") }
                        }
                        if (model.canDismissInline) TextButton(onClick = model::dismissInlineFailure) { Text("取消这次更改") }
                        if (receipt != null && receipt.status != JournalStatus.COMMITTED) {
                            when {
                                receipt.conflict -> TextButton(onClick = model::revise, enabled = !model.busy) { Text("读取最新项目") }
                                receipt.canCorrect -> TextButton(onClick = model::revise, enabled = !model.busy) { Text("修改后重新提交") }
                                error == null -> TextButton(onClick = model::retry, enabled = !model.busy) { Text("重新同步") }
                            }
                        }
                    }
                    model.message?.let { m -> item { Text(m, color = MaterialTheme.colorScheme.primary) } }
                    model.row?.let { source ->
                        item { Text(source.getString(if (item) "name" else "title"), style = MaterialTheme.typography.headlineSmall) }
                        item { OutlinedButton(onClick = {
                            val kind = if (item) "owned_item" else "project"
                            detail(dayRecordForCard(kind, source.getString("id"), null))
                        }) { Text("查看详情") } }
                        if (item) {
                            managedItem(source, model::begin, model.busy, detail)
                            if (source.reviewRows("documents").isNotEmpty()) item { Text("随附资料", style = MaterialTheme.typography.titleMedium) }
                            for (doc in source.reviewRows("documents")) item {
                                val role = itemDocumentRoles[doc.getString("role")] ?: "资料"
                                ReviewRow(doc.reviewText("title") ?: role,"$role · 原件第 ${doc.getInt("library_revision")} 版") {
                                    openSource("library_item",doc.getString("library_item_id"),doc.getInt("library_revision"))
                                }
                            }
                        } else {
                            managedProject(source, model::begin, model.busy || pendingMilestone != null,
                                complete = model::completeMilestone, pendingMilestone = pendingMilestone)
                            for (link in source.reviewRows("links")) item {
                                val kind=link.getString("ref_kind")
                                val names=mapOf("library_item" to "资料","meal" to "餐食","money_entry" to "收支","recurring_plan" to "周期计划",
                                    "trip" to "行程","owned_item" to "物品","recipe" to "食谱","health_plan" to "健康计划")
                                val rev=link.getInt("ref_revision")
                                val role = when (val value = link.getString("role")) {
                                    "source" -> "来源"
                                    "evidence" -> "凭据"
                                    "reference" -> "参考"
                                    "related" -> "关联记录"
                                    else -> value
                                }
                                ReviewRow(names[kind] ?: "关联记录", "$role · 第 $rev 版",
                                    if(kind=="health_plan") null else ({openSource(kind,link.getString("ref_id"),rev)}))
                            }
                        }
                    }
                }
            } }
        }
    }
}

internal fun JSONObject.dailyHoldingCost(): String? = optJSONObject("holding_cost")?.let { cost ->
    cost.reviewRows("totals").joinToString(" + ") {
        val value = if (it.getString("daily") == "0" && it.getString("total") != "0") "< 0.000001" else it.getString("daily")
        "$value ${it.getString("currency")}/天"
    }
}

@Composable private fun HoldingCost(row: JSONObject) {
    val cost = row.optJSONObject("holding_cost")
    if (cost == null) {
        val hint = when(row.reviewText("cost_unavailable")) {
            "start" -> "补充购入或开始日期后可查看日均成本。"
            "future" -> "还没到开始日期。"
            "end" -> "持有状态与事件日期不完整，暂不估算。"
            "amount" -> "填写单件净购入成本后可查看日均成本。"
            "quantity" -> "订单缺少可均摊的件数，请填写单件净成本。"
            "refund" -> "退款或优惠尚未明确分摊，请填写单件净成本。"
            "purchase" -> "原订单价格不可用，可填写单件净成本。"
            else -> return
        }
        DataCaption(hint)
        return
    }
    Text("日均持有成本 · ${row.dailyHoldingCost()}",style=MaterialTheme.typography.titleMedium)
    DataCaption("${cost.getString("start")} 至 ${cost.getString("end")} · 持有 ${cost.getInt("days")} 天（含首尾，扣除中断）")
    val manual = cost.getString("basis") == "manual"
    val basis = if (manual) "手填单件净额" else "订单净额按 ${cost.getString("pieces")} 件均摊"
    DataCaption("$basis · ${cost.getString("acquisition")} ${cost.getString("currency")}")
    for (total in cost.reviewRows("totals")) {
        val currency = total.getString("currency")
        val maintenance = total.getString("maintenance")
        Text("累计 ${total.getString("total")} $currency" + if (maintenance != "0") "，含维护维修 $maintenance $currency" else "")
    }
    DataCaption(if (cost.optBoolean("maintenance_included")) "维护维修按已关联支出去重，分币种计算。" else "仅包含购入成本。")
    if (!manual) DataCaption("按当前行金额扣除已登记优惠和分配到该行的退款估算。")
}

internal fun LazyListScope.managedItem(row: JSONObject, begin: (ManagedEdit, JSONObject?) -> Unit, busy: Boolean,
    detail: (DayRecordTarget) -> Unit) {
    item {
        ShadowCard(padding = 16.dp) {
            val path = row.optJSONArray("location_path")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
            val location = path.takeIf { it.isNotEmpty() }?.joinToString(" › ") ?: row.managedText("location")
            Text(listOfNotNull(itemStates[row.getString("ownership_state")], location.ifBlank { null }).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium)
            val dates = listOf("started_on" to "购入或开始", "return_by" to "可退至", "warranty_ends_on" to "保修至")
                .mapNotNull { (field, label) -> row.reviewText(field)?.let { label to it } }
            if (dates.isNotEmpty()) LifeMetricGrid(dates)
            HoldingCost(row)
            row.optJSONObject("purchase")?.let { purchase ->
                val id = purchase.reviewText("record_id") ?: purchase.reviewText("purchase_id")
                val target = id?.let { DayRecordTarget("money", "purchase", it, null) }?.takeIf { it.path != null }
                ReviewRow(purchase.reviewText("raw_name") ?: "购入记录", "原订单与凭证", target?.let { { detail(it) } })
            }
            TextButton(onClick = { begin(ManagedEdit.Item, null) }, enabled = !busy) { Text("编辑物品资料") }
        }
    }
    item { Button(onClick = { begin(ManagedEdit.Event,null) }, enabled = !busy) { Text("记录事件") } }
    val events = row.children("events")
    if (events.isNotEmpty()) item { Text("物品经历", style = MaterialTheme.typography.titleMedium) }
    for ((day, entries) in events.groupBy { it.getString("occurred_on") }.toSortedMap(reverseOrder())) {
        item { Text(day, style = MaterialTheme.typography.labelLarge, color = Mark.Library.ink) }
        items(entries, key = { it.getString("id") }) { event ->
            val kind = event.getString("event_kind")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Spacer(Modifier.size(8.dp).background(Mark.Library.ink, CircleShape))
                Column {
                    Text(managedEvents[kind] ?: kind, style = MaterialTheme.typography.titleMedium)
                    DataCaption(listOfNotNull(event.reviewText("occurred_on"),event.reviewText("cost_amount")?.let { amount ->
                        listOfNotNull(amount.decimalText(),event.reviewText("cost_currency")).joinToString(" ")
                    }).joinToString(" · "))
                    event.reviewText("note")?.let { DataCaption(it) }
                }
            }
        }
    }
}

internal fun LazyListScope.managedProject(row: JSONObject, begin: (ManagedEdit, JSONObject?) -> Unit, busy: Boolean,
    complete: ((String) -> Unit)? = null, pendingMilestone: String? = null) {
    item {
        ShadowCard(padding = 16.dp) {
            val status = projectStates[row.getString("state")]
            val starts = row.managedText("starts_on").ifBlank { null }
            val ends = row.managedText("ends_on").ifBlank { null }
            DataCaption(listOfNotNull(status, starts?.let { "开始 $it" }, ends?.let { "截止 $it" }).joinToString(" · "))
            val goal = row.getString("goal")
            if (goal.isNotBlank()) {
                Text("项目目标", style = MaterialTheme.typography.titleMedium)
                Text(goal)
            }
            TextButton(onClick = { begin(ManagedEdit.Project, null) }, enabled = !busy) { Text("编辑项目资料") }
        }
    }
    for ((group, edit, states) in listOf(Triple("milestones",ManagedEdit.Milestone,milestoneStates),Triple("actions",ManagedEdit.Action,actionStates))) {
        val children = row.children(group)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val progress = row.lifeProgress(group)
                val counted = progress?.takeIf { it.total > 0 }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(counted?.let { "${edit.label} ${it.completed} / ${it.total}" } ?: edit.label,
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { begin(edit, null) },enabled = !busy) { Text("新增${edit.label}") }
                }
                if (counted != null) LifeProgressBar(counted)
            }
        }
        itemsIndexed(children, key = { _, entry -> group + entry.getString("id") }) { index, entry ->
            val state = entry.getString("state")
            val mark = when(state) { "completed" -> Mark.Health; "cancelled" -> Mark.Overview; else -> Mark.Life }
            val milestone = edit == ManagedEdit.Milestone
            val title = entry.getString("title")
            val id = entry.getString("id")
            val haptics = LocalHapticFeedback.current
            ShadowCard(onClick = if (busy) null else ({ begin(edit, entry) }), padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val badge: @Composable () -> Unit = {
                        Box(Modifier.size(32.dp).background(mark.wash, CircleShape), contentAlignment = Alignment.Center) {
                            Text(if (state == "completed") "✓" else if (milestone) "${index + 1}" else "•",
                            color = mark.ink, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    if (milestone && complete != null) {
                        if (state == "planned" && id != pendingMilestone) {
                            IconButton(onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                complete(id)
                            }, enabled = !busy, modifier = Modifier.semantics { contentDescription = "完成里程碑 · $title" }) { badge() }
                        } else Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            if (id == pendingMilestone) BusyMark(Mark.Life, 30.dp) else badge()
                        }
                    } else {
                        badge()
                    }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        val date = entry.reviewText("due_on")
                        val stamp = entry.reviewText("scheduled_at")
                        val zone = entry.reviewText("scheduled_time_zone")
                        val scheduled = if (stamp == null || zone == null) date else runCatching {
                            java.time.OffsetDateTime.parse(stamp).atZoneSameInstant(java.time.ZoneId.of(zone))
                                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) + " · $zone"
                        }.getOrDefault(date ?: stamp)
                        Text(listOfNotNull(states[state], scheduled, projectDueLabel(state, date)).joinToString(" · "),
                            color = mark.ink, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.managedForm(edit: ManagedEdit, fields: Map<String,String>, busy: Boolean,
    change: (String,String) -> Unit, save: () -> Unit, owner: ProductSession) {
    fun textField(key: String, label: String, max: Int, multiline: Boolean = false, next: Boolean = false) {
        item(key) { ShadowTextField(fields[key].orEmpty(), { if (it.length <= max) change(key,it) }, Modifier.fillMaxWidth(),
            label = { Text(label) }, singleLine = !multiline, minLines = if (multiline) 2 else 1, enabled = !busy,
            imeAction = if (next) ImeAction.Next else ImeAction.Unspecified) }
    }
    fun dateField(key: String, label: String) {
        item(key) { LifeDateField(fields[key].orEmpty(),label,!busy) { change(key,it) } }
    }
    fun choices(key: String, label: String, options: Map<String,String>) {
        item(key) { ManagedChoices(label,options,fields[key],!busy) { change(key,it) } }
    }
    when (edit) {
        ManagedEdit.Item -> {
            textField("name","物品名称",200,next=true)
            textField("location","存放位置",200,next=true)
            textField("path","分层位置（每行一层）",410,true)
            dateField("started_on","购入或开始日期")
            textField("acquisition_amount","单件净购入成本",25,next=true)
            textField("acquisition_currency","成本币种",3,next=true)
            item { DataCaption("填优惠和退款后的单件金额，免费填 0。手填优先，清空后恢复订单估算。不会新增账单。") }
            dateField("return_by","可退至")
            dateField("warranty_ends_on","保修至")
            item { ItemDocumentEditor(owner,fields["documents"] ?: "[]",!busy) { change("documents",it) } }
        }
        ManagedEdit.Event -> {
            choices("event_kind","事件",managedEvents)
            dateField("occurred_on","发生日期")
            if (!busy && fields["event_kind"] in setOf("maintenance","repair")) item("cost") {
                ItemExpenseEditor(owner,fields,change)
            }
            textField("note","事件说明",2000,true)
        }
        ManagedEdit.Project -> {
            textField("title","项目名称",200,next=true)
            textField("goal","项目目标",2000,true)
            choices("state","项目状态",projectStates)
            dateField("starts_on","开始日期")
            dateField("ends_on","结束日期")
        }
        ManagedEdit.Milestone, ManagedEdit.Action -> {
            textField("title","${edit.label}名称",200)
            choices("state","状态",if (edit == ManagedEdit.Action) actionStates else milestoneStates)
            dateField("due_on","截止日期")
            if (edit == ManagedEdit.Action) item("time") {
                ShadowTimeField(fields["time"].orEmpty(), "当地时间（可选）", !busy) { change("time", it) }
            }
        }
    }
    item { Button(onClick = save, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("保存") } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ManagedChoices(label: String, options: Map<String,String>, value: String?, enabled: Boolean, change: (String) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((code,name) in options) ShadowFilterChip(selected = code == value,onClick = { change(code) },enabled = enabled,label = { Text(name) })
    }
}

@Composable internal fun LifeDateField(value: String, label: String, enabled: Boolean, change: (String) -> Unit) {
    ShadowDateField(value, label, enabled, change = change)
}
