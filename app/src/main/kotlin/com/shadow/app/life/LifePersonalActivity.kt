package com.shadow.app.life

import com.shadow.app.ShadowLocalDateTimeField

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowRow
import java.time.ZoneId
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.bot.ResourceRef
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

class LifePersonalActivity : ComponentActivity() {
    companion object {
        internal fun clip(context:Context, session:ProductSession, recordingId:String, startMs:Int, endMs:Int, title:String):Intent {
            require(Regex("[a-z][a-z0-9_]{7,127}").matches(recordingId) && startMs>=0 && endMs>startMs)
            return intent(context,session,LocalDate.now()).putExtra("segment",recordingId).putExtra("clipStart",startMs)
                .putExtra("clipEnd",endMs).putExtra("clipTitle",title.take(200))
        }
        internal fun record(context:Context, session:ProductSession, kind:String, id:String):Intent {
            requireNotNull(PersonalSource.find(kind)).path(id)
            return intent(context,session,LocalDate.now()).putExtra("source",kind).putExtra("sourceId",id)
        }
        internal fun intent(context: Context, session: ProductSession, day: LocalDate) =
            Intent(context,LifePersonalActivity::class.java).putExtra("owner",session.accountId).putExtra("subject",session.subjectId)
                .putExtra("generation",session.generation).putExtra("day",day.toString())
    }
    private val model by viewModels<LifePersonalModel>()
    override fun onResume() { super.onResume(); model.checkOwner() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE); enableEdgeToEdge()
        setContent { BotTheme {
            val group = model.group
            val step = model.action
            val owner = model.owner
            val launch = rememberLifeChildLauncher(this)
            val scope = rememberCoroutineScope()
            var picking by rememberSaveable(group?.title, step?.title) { mutableStateOf<String?>(null) }
            fun back(): Unit = when {
                picking != null -> { picking = null }
                owner == null || model.viewingSource -> finish()
                step != null -> model.openAction(-1)
                group != null -> model.openGroup(-1)
                else -> finish()
            }
            BackHandler { back() }
            Scaffold(topBar = { ShadowTopAppBar(title = { Text(if (picking != null) "选择" + step?.fields?.find { it.key == picking }?.title.orEmpty() else if (model.viewingSource) model.sourceRecord?.let(::personalRowTitle) ?: "原记录" else step?.title ?: group?.title ?: "个人记录") },navigationIcon = {
                IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }) }) { padding ->
                key(group?.title,step?.title) {
                    val autoBrowse = remember(step) { step?.canOpenWithResults(model.values) == true }
                    var filtersOpen by rememberSaveable { mutableStateOf(!autoBrowse) }
                    val revisionOnly = step?.capability in setOf("health.set_workout_route", "health.set_rest_day")
                    var optionalFieldsOpen by rememberSaveable {
                        mutableStateOf(revisionOnly && !model.values["expected_revision"].isNullOrBlank())
                    }
                    val formList = androidx.compose.foundation.lazy.rememberLazyListState()
                    LaunchedEffect(owner, step) {
                        if (owner != null && autoBrowse && !model.viewingSource && !model.queried && model.error == null && !model.busy) model.run()
                    }
                    val referenceField = step?.fields?.find { it.key == picking }
                    val referenceSource = referenceField?.let { group?.referenceSource(it.key) }
                    if (referenceField != null && referenceSource != null && owner != null) {
                        Box(Modifier.padding(padding)) {
                            PersonalReferencePicker(referenceField, referenceSource, owner, model.date) { values, title ->
                                model.selectReference(referenceField.key, values, title)
                                picking = null
                            }
                        }
                    } else {
                        val formItems: LazyListScope.() -> Unit = {
                            when {
                                owner == null -> item { Text(model.error ?: "正在读取生活账号…") }
                                model.viewingSource -> item {
                                    val row = model.sourceRecord
                                    when {
                                        model.error != null -> JournalError(requireNotNull(model.error),model::checkOwner)
                                        row == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            PersonalRecordReading(requireNotNull(model.source).capability, row, ZoneId.systemDefault(), heading = false)
                                            if (model.source == PersonalSource.Clip) LifeClipPlayback(application as com.shadow.life.ShadowApp,owner,row)
                                            TextButton(onClick = model::useSource) { Text("使用这条记录") }
                                            LifeRecordDiscussion(this@LifePersonalActivity,owner,ResourceRef("life.${requireNotNull(model.source).kind}",requireNotNull(model.sourceId)))
                                        }
                                    }
                                }
                                group == null -> itemsIndexed(model.groups) { index,item ->
                                    ShadowCard(padding = 12.dp) {
                                        ShadowRow(lifeFeatureMark(item.title), item.title, item.actions.take(3).joinToString(" · ") { it.title },
                                            titleMaxLines = 3, open = { model.openGroup(index) })
                                    }
                                }
                                step == null -> {
                                    if (model.pickedTitle.isNotEmpty()) item { Text("已选 · ${model.pickedTitle}") }
                                    itemsIndexed(group.actions) { index,item ->
                                        ShadowCard(padding = 12.dp) {
                                            ShadowRow(lifeFeatureMark(group.title), item.title, titleMaxLines = 3,
                                                open = { model.openAction(index) })
                                        }
                                    }
                                }
                                else -> {
                                    val frozen = model.busy || model.receiptId != null
                                    val browse = step.path != null
                                    val hasFilters = browse && step.fields.isNotEmpty()
                                    if (hasFilters) item {
                                        Column {
                                            val sources = step.fields.mapNotNull { model.referenceNames[it.key] }
                                            if (!filtersOpen && sources.isNotEmpty()) DataCaption(sources.joinToString(" · "))
                                            ShadowFilterChip(selected = filtersOpen, onClick = { filtersOpen = !filtersOpen },
                                                label = { Text(if (filtersOpen) "收起查询条件" else "调整查询条件") })
                                        }
                                    }
                                    val fieldList = if (browse && !filtersOpen) emptyList() else step.fields
                                    // Revision and existing-object identifiers are an optional pair on create-or-update commands.
                                    val manual = fieldList.filter { field ->
                                        !browse && (revisionOnly && field.key == "expected_revision" ||
                                            step.fields.any { it.key == "id" || it.key == "case_id" } && field.key in setOf("id", "case_id", "expected_revision"))
                                    }
                                    items(fieldList.filterNot { it in manual }, key = { "field/" + it.key }) { field ->
                                        val value = model.values[field.key].orEmpty()
                                        if (group.referenceSource(field.key) != null) {
                                            var manualId by rememberSaveable { mutableStateOf(false) }
                                            Column {
                                                DataCaption(field.title)
                                                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !frozen, onClick = { picking = field.key }) {
                                                    Text(model.referenceNames[field.key] ?: value.ifBlank { "从记录中选择" + field.title })
                                                }
                                                TextButton(enabled = !frozen, onClick = { manualId = !manualId }) {
                                                    Text(if (manualId) "收起编号" else "手动填写编号")
                                                }
                                                if (manualId) PersonalInput(field, value, !frozen, model.values["time_zone"]) { model.edit(field.key, it) }
                                            }
                                        } else PersonalInput(field, value, !frozen, model.values["time_zone"]) { model.edit(field.key, it) }
                                    }
                                    if (manual.isNotEmpty()) item {
                                        TextButton(onClick = { optionalFieldsOpen = !optionalFieldsOpen }) {
                                            Text(if (optionalFieldsOpen) "收起修订信息" else if (manual.any { model.values[it.key].orEmpty().isNotBlank() }) "当前记录与修订" else if (revisionOnly) "修订信息（选填）" else "编辑已有记录")
                                        }
                                    }
                                    if (optionalFieldsOpen) items(manual, key = { "field/" + it.key }) { field ->
                                        PersonalInput(field, model.values[field.key].orEmpty(), !frozen, model.values["time_zone"]) { model.edit(field.key, it) }
                                    }
                                    if (model.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                    model.error?.let { item { Text(it,color = MaterialTheme.colorScheme.error) } }
                                    if (model.receiptId == null) item {
                                        if (!browse || filtersOpen || model.error != null) {
                                            Button(enabled = !model.busy && (!browse || step.canOpenWithResults(model.values)), onClick = {
                                                if (browse) filtersOpen = false
                                                model.run()
                                            }) { Text(if (browse) "查询" else "保存") }
                                        }
                                    } else item {
                                        Text(model.receipt?.message ?: "正在读取提交回执…")
                                        if (model.receipt?.status == JournalStatus.COMMITTED) TextButton(onClick = {
                                            scope.launch {
                                                try {
                                                    val target = model.committed()
                                                    if (target != null) launch(LifeDayDetailActivity.intent(this@LifePersonalActivity,owner,target))
                                                    else model.openAction(-1)
                                                } catch (cancel: CancellationException) { throw cancel }
                                                catch (e:Exception) { model.error = e.message }
                                            }
                                        }) { Text("查看已保存的记录") }
                                        TextButton(onClick = { model.openAction(-1) }) { Text("返回${group.title}") }
                                    }
                                    if (model.summary.isNotEmpty()) item { ShadowCard {
                                        LifeMetricGrid(model.summary)
                                        if (step.capability == "money.reconcile_expenses") DataCaption("已确认支出包含下方同额记录。")
                                    } }
                                    if (model.queried && !model.busy && model.error == null && model.rows.isEmpty()) item { ShadowEmptyState(lifeDomainMark(step.capability.substringBefore('.')), if (step.capability == "money.reconcile_expenses") "当前期间没有同额候选。" else "当前条件下没有记录。") }
                                    items(model.rows) { row ->
                                        ShadowCard(highlight = Mark.Travel.takeIf { step.capability == "travel.rail_ticket" }) {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                val zone = model.values["time_zone"]?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
                                                PersonalRecordReading(step.capability, row, zone)
                                                val openRecord: (DayRecordTarget) -> Unit = { target ->
                                                    launch(LifeDayDetailActivity.intent(this@LifePersonalActivity, owner, target))
                                                }
                                                if (step.capability == "library.saved_filters") TextButton(onClick = { model.browseSavedFilter(row) }) { Text("用这个条件查看资料") }
                                                PersonalEvidenceLinks(step.capability, row, openRecord)
                                                val target = step.target(row,model.values)
                                                if (target != null) {
                                                    TextButton(onClick = { openRecord(target) }) { Text("打开原记录") }
                                                    target.cardRef()?.let { LifeRecordDiscussion(this@LifePersonalActivity,owner,it) }
                                                }
                                                val editable = step.capability != "life.offline_day" || row.optBoolean("editable")
                                                if (step.pick.isNotEmpty() && editable) TextButton(onClick = { model.pick(row) }) {
                                                    Text(step.edit?.let { cap -> group.actions.find { it.capability == cap && it.path == null }?.title } ?: "选用这条记录")
                                                }
                                                if (step.capability == "health.lab_results") {
                                                    val report = row.reviewText("report_id")
                                                    val page = row.optInt("page")
                                                    val rev = row.optLong("report_revision")
                                                    if (report != null && page > 0 && rev > 0) TextButton(onClick = {
                                                        launch(LifeReferenceActivity.forAccount(this@LifePersonalActivity, report, owner.accountId, owner.subjectId, rev, page))
                                                    }) { Text("在原报告中查看") }
                                                }
                                                if (step.capability == "health.lab_results") Row {
                                                    TextButton(onClick = { model.choose("left_id",row.getString("id")) }) { Text("选为第一项") }
                                                    TextButton(onClick = { model.choose("right_id",row.getString("id")) }) { Text("选为第二项") }
                                                }
                                            }
                                        }
                                    }
                                    if (model.next.isNotEmpty()) item { OutlinedButton(enabled = !model.busy,onClick = { model.run(true) }) { Text("下一页") } }
                                }
                            }
                        }
                        val list: @Composable () -> Unit = {
                            LazyColumn(Modifier.fillMaxSize().imePadding(), state = formList, contentPadding = PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp), content = formItems)
                        }
                        val canRefresh = owner != null && !model.viewingSource && model.receiptId == null &&
                            model.queried && !filtersOpen && step?.canOpenWithResults(model.values) == true
                        Box(Modifier.padding(padding).fillMaxSize().consumeWindowInsets(padding)) {
                            if (canRefresh) ShadowRefresh(model.busy, { model.run() }, "刷新记录", Modifier.fillMaxSize()) { list() }
                            else list()
                        }
                    }
                }
            }
        } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun PersonalInput(field: PersonalField, value: String, enabled: Boolean, zoneName: String?, change: (String) -> Unit) {
    if (field.type == "date") {
        LifeDateField(value, field.title, enabled, change)
        return
    }
    if (field.type == "instant") {
        val zone = zoneName?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        ShadowLocalDateTimeField(value, field.title, enabled, zone, chooseOffset = true, change = change)
        return
    }
    val choices = if (field.type == "bool") mapOf("true" to "是","false" to "否") else field.choices
    if (choices.isNotEmpty()) {
        Text(field.title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEach { (key,title) -> ShadowFilterChip(enabled = enabled,selected = value == key,onClick = { change(key) },label = { Text(title) }) }
        }
        return
    }
    val hint = when (field.type) {
        "id" -> "可从上一页查询并选用记录"
        "refs" -> "每行填写来源类型与编号，以空格分开"
        "points" -> "每行填写时刻、程度或备注，以空格分开"
        "allocations" -> "每行填写退款编号和分配金额"
        "evidence" -> "填写实际出处，或选用原餐食和照片的编号"
        else -> null
    }
    val keyboard = when (field.type) {
        "int" -> KeyboardType.Number
        "decimal","seconds" -> KeyboardType.Decimal
        else -> KeyboardType.Text
    }
    ShadowTextField(value,change,enabled = enabled,modifier = Modifier.fillMaxWidth(),label = { Text(field.title) },
        supportingText = hint?.let { { Text(it) } }, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        singleLine = field.type !in setOf("points","refs","allocations","long"))
}
