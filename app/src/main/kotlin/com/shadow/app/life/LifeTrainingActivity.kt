package com.shadow.app.life

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import com.shadow.app.ShadowCard
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowRow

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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

class LifeTrainingActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, planId: String? = null, sessionId: String? = null, date: LocalDate? = null): Intent {
            require(planId == null || sessionId == null)
            return Intent(context,LifeTrainingActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("plan",planId?.let(::trainingId))
                .putExtra("session",sessionId?.let(::trainingId)).putExtra("day",date?.toString())
        }
    }
    private val model by viewModels<TrainingModel>()
    override fun onResume() { super.onResume(); model.reload() }
    override fun onStop() { model.pause(); super.onStop() }
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { model.reload() }
            val pages = rememberSaveableStateHolder()
            BackHandler { model.back(::finish) }
            val title = when (model.screen) {
                TrainingScreen.Home -> "训练"
                TrainingScreen.Plan -> "训练计划"
                TrainingScreen.Fact -> "训练记录"
                TrainingScreen.PlanEditor -> if (model.id == null) "新建训练计划" else "编辑训练计划"
                TrainingScreen.Session -> "记录训练组次"
            }
            Scaffold(topBar = { ShadowTopAppBar(title = { Text(title) },navigationIcon = {
                IconButton(onClick = { model.back(::finish) }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }, actions = {
                if (model.receipt == null && model.screen in setOf(TrainingScreen.Home, TrainingScreen.Plan, TrainingScreen.Fact))
                    LifeShellNavigation(this@LifeTrainingActivity)
            }) }) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    val owner = model.owner
                    val stale = model.staleDetail
                    if (stale) JournalError("刷新失败，显示上次读取的训练内容。", model::reload)
                    when {
                        !model.ready || owner == null -> model.error?.let { JournalError(it,model::reload) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                        model.receipt != null -> TrainingReceipt(model) { model.back(::finish) }
                        else -> key(model.screen,model.id,owner.generation) {
                            when (model.screen) {
                                TrainingScreen.Home -> pages.SaveableStateProvider(libraryOwnerKey(owner, "training")) { TrainingHome(model) }
                                TrainingScreen.Plan -> model.plan?.let { plan -> TrainingPlanPage(model, plan, stale) {
                                    LifeRecordDiscussion(this@LifeTrainingActivity,owner,ResourceRef("life.workout_plan",plan.id))
                                } }
                                TrainingScreen.Fact -> model.fact?.let { fact -> TrainingFactPage(fact, stale,
                                    onPlan = { model.navigate(TrainingScreen.Plan,it) }, discuss = {
                                        LifeRecordDiscussion(this@LifeTrainingActivity,owner,ResourceRef("life.workout_session",fact.getString("id")))
                                    }) }
                                TrainingScreen.PlanEditor, TrainingScreen.Session -> model.draft?.let { TrainingEditor(model,it) { model.back(::finish) } }
                            }
                        }
                    }
                }
            }
        } }
    }
}

@Composable private fun TrainingReceipt(model: TrainingModel, back: () -> Unit) {
    val result = model.receipt ?: return
    Column(Modifier.padding(20.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(result.message,style = MaterialTheme.typography.titleMedium)
        when {
            model.opened != null -> Button(onClick = model::accept) { Text(if (model.screen == TrainingScreen.PlanEditor) "打开已保存计划" else "查看本次训练") }
            result.status == JournalStatus.COMMITTED -> TextButton(onClick = model::verify) { Text("重新读取已保存记录") }
            result.conflict || result.canCorrect -> OutlinedButton(onClick = model::correct) {
                Text(if (result.conflict && model.screen == TrainingScreen.PlanEditor) "读取最新计划并重新编辑" else "重新编辑")
            }
            else -> TextButton(onClick = model::retry,enabled = !model.busy) { Text("按原记录重试") }
        }
        model.error?.let { Text(it,color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = back) { Text("返回") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun TrainingHome(model: TrainingModel) {
    var history by rememberSaveable { mutableStateOf(false) }
    val kind = if (history) "workout_session" else "workout_plan"
    val lists = rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowFilterChip(!history, { history = false }, { Text("我的计划") })
            ShadowFilterChip(history, { history = true }, { Text("训练历史") })
        }
        lists.SaveableStateProvider(kind) {
            var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
            var next by remember { mutableStateOf<String?>(null) }
            var depth by rememberSaveable { mutableIntStateOf(1) }
            var loaded by remember { mutableIntStateOf(0) }
            var attempt by remember { mutableIntStateOf(0) }
            var loading by remember { mutableStateOf(true) }
            var failure by remember { mutableStateOf<String?>(null) }
            val seen = remember { mutableSetOf<String>() }
            LaunchedEffect(depth, attempt) {
                loading = true; failure = null
                try {
                    while (loaded < depth && (loaded == 0 || next != null)) {
                        val cursor = next
                        val page = model.list(kind, cursor)
                        check(page.next == null || page.next != cursor && page.next !in seen) { "训练分页未能继续。" }
                        rows = (rows + page.records).distinctBy { it.getString("id") }
                        cursor?.let(seen::add)
                        next = page.next
                        loaded++
                    }
                    depth = loaded
                } catch (cancel: CancellationException) { throw cancel }
                catch (problem: Exception) {
                    if (problem is LifeHttpFailure && problem.status in setOf(401, 403, 404)) {
                        rows = emptyList()
                        next = null
                        seen.clear()
                        loaded = 0
                    }
                    failure = problem.message ?: "无法读取训练列表。"
                }
                finally { loading = false }
            }
            val list = rememberLazyListState()
            var anchor by rememberSaveable { mutableIntStateOf(0) }
            var offset by rememberSaveable { mutableIntStateOf(0) }
            LaunchedEffect(list) {
                snapshotFlow { !loading && failure == null }.first { it }
                if (anchor != 0 || offset != 0) {
                    val count = snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > rows.size }
                    list.scrollToItem(anchor.coerceAtMost(count - 1), offset)
                }
                snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { (index, pixels) ->
                    anchor = index
                    offset = pixels
                }
            }
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!history) item("start-training") {
                    ShadowCard(padding = 14.dp) {
                        LifeSectionTitle("开始训练")
                        JournalDateSelector(model.date, model::selectTrainingDate, step = false)
                        model.recent?.let { slot ->
                            Button(onClick = { model.navigate(TrainingScreen.Session,slot.substringAfter('/').takeUnless { it == "new" }) }) { Text("继续上次训练") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { model.navigate(TrainingScreen.Session) }) { Text("自由训练") }
                            OutlinedButton(onClick = { model.navigate(TrainingScreen.PlanEditor) }) { Text("新建计划") }
                        }
                    }
                }
                for ((group, groupRows) in rows.groupBy { row ->
                    if (history) row.mealText("happened_on") ?: "日期未记录"
                    else trainingStates[row.mealText("state")] ?: "训练计划"
                }) {
                    item { Text(group, style = MaterialTheme.typography.titleMedium) }
                    items(groupRows, key = { it.getString("id") }) { row ->
                        ShadowCard(padding = 12.dp) {
                            ShadowRow(Mark.Health, row.getString("title"), note = row.mealText("summary").orEmpty(), titleMaxLines = 3,
                                open = { model.navigate(if (history) TrainingScreen.Fact else TrainingScreen.Plan, row.getString("id")) })
                        }
                    }
                }
                item {
                    when {
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        failure != null -> JournalError(requireNotNull(failure)) { attempt++ }
                        next != null -> TextButton(onClick = { depth = loaded + 1 }) { Text("更多记录") }
                        rows.isEmpty() -> ShadowEmptyState(Mark.Health, if (history) "还没有训练记录。" else "还没有训练计划。")
                    }
                }
            }
        }
    }
}

@Composable private fun TrainingPlanPage(model: TrainingModel, plan: TrainingPlan, stale: Boolean, discuss: @Composable () -> Unit) {
    val menu = plan.menu
    val preferred = menu?.let(::trainingPreferred).orEmpty()
    var progression by remember(plan, stale) { mutableStateOf<TrainingProgression?>(null) }
    val records = progression?.records
    var issue by remember(plan, stale) { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    LaunchedEffect(plan, stale, tries) {
        if (stale) return@LaunchedEffect
        issue = null
        try { progression = model.history() } catch (cancel: CancellationException) { throw cancel }
        catch (failed: Exception) { issue = failed.message ?: "训练历史暂不可读。" }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding = PaddingValues(18.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(plan.title,style = MaterialTheme.typography.headlineSmall)
            Text(trainingStates[plan.state] ?: plan.state)
            plan.note?.let { Text(it) }
            menu?.getJSONArray("days")?.mealRows()?.let { days ->
                LifeMetricGrid(days.sortedBy { it.getInt("weekday") }.map {
                    "周${trainingWeek[it.getInt("weekday")-1]}" to (trainingFocus[it.getString("focus")] ?: it.getString("focus"))
                })
            }
        }
        if (!stale && plan.state == "active") item {
            ShadowCard(padding = 14.dp) {
                JournalDateSelector(model.date,model::selectTrainingDate,step = false)
                val focus = menu?.getJSONArray("days")?.mealRows()?.find { it.getInt("weekday") == model.date.dayOfWeek.value }
                    ?.mealText("focus")
                if (menu != null) Text(focus?.let { "当天安排 · ${trainingFocus[it] ?: it}" } ?: "所选日期没有固定训练安排",
                    style = MaterialTheme.typography.titleMedium)
                Button(onClick = { model.navigate(TrainingScreen.Session,plan.id) }) { Text("按计划开始训练") }
            }
        }
        if (!stale) item { OutlinedButton(onClick = { model.navigate(TrainingScreen.PlanEditor,plan.id) }) { Text("编辑计划") }; discuss() }
        progression?.let { assessment ->
            val message = when (assessment.status) {
                "increase_duration" -> assessment.nextMinutes?.let { "可尝试训练 $it 分钟" }
                "hold" -> assessment.nextMinutes?.let { "建议维持 $it 分钟" } ?: "建议维持当前时长"
                "missing_data" -> "记录训练时长和主观强度后可生成建议。"
                else -> null
            }
            if (message != null) item { ShadowCard(padding = 14.dp) {
                Text("下一次训练", style = MaterialTheme.typography.titleMedium)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = when (assessment.status) {
                    "increase_duration" -> com.shadow.app.ShadowTone.Green.ink
                    "hold" -> com.shadow.app.ShadowTone.Blue.ink
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                })
            } }
        }
        if (menu != null) {
            item { Text("计划动作",style = MaterialTheme.typography.titleMedium) }
            val choices = trainingMenuExercises(menu)
            val selected = if (preferred.isEmpty()) choices else preferred.mapNotNull { id -> choices.find { it.getString("id") == id } }
            items(selected,key = { it.getString("id") }) { TrainingExerciseInfo(it) }
        }
        if (stale) return@LazyColumn
        item { Text("最近两次执行",style = MaterialTheme.typography.titleMedium) }
        when {
            issue != null -> item { JournalError(requireNotNull(issue)) { tries++ } }
            records == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            records.isEmpty() -> item { Text("还没有关联这个计划的执行记录。") }
            else -> items(records,key = { it.getString("id") }) { actual ->
                TextButton(onClick = { model.navigate(TrainingScreen.Fact,actual.getString("id")) }) {
                    Text(listOfNotNull(actual.getString("occurred_on"), trainingType(actual.getString("session_type")),
                        actual.optInt("duration_minutes", -1).takeIf { it >= 0 }?.let { "$it 分钟" },
                        actual.optInt("rpe", -1).takeIf { it >= 0 }?.let { "主观强度 $it/10" }).joinToString(" · "))
                }
            }
        }
    }
}
@Composable private fun TrainingFactPage(fact: JSONObject, stale: Boolean, onPlan: (String)->Unit, discuss: @Composable ()->Unit) {
    val detail = fact.optJSONObject("detail")
    val strength = detail?.optJSONObject("strength_session")?.takeIf { it.optInt("version") == 1 }
    LazyColumn(Modifier.fillMaxSize(),contentPadding = PaddingValues(18.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(trainingType(fact.getString("session_type")),style = MaterialTheme.typography.headlineSmall)
            val general = remember(fact) {
                DayRecordTarget("health", "workout_session", fact.getString("id"), null)
                    .readDetail(JSONObject().put("kind", "workout_session").put("fact", fact))
            }
            val readings = fact.readings(Triple("duration_minutes","运动时长","分钟"), Triple("distance_km","距离","公里"),
                Triple("calories_kcal","运动热量","千卡"), Triple("heart_rate_avg","平均心率","次/分"), Triple("rpe","主观强度",""))
            LifeMetricGrid(readings, itemColors = readings.map { (label, _) -> when (label) {
                "平均心率" -> com.shadow.app.ShadowTone.Pink.ink
                "距离" -> com.shadow.app.ShadowTone.Green.ink
                "运动时长" -> com.shadow.app.ShadowTone.Blue.ink
                "运动热量" -> com.shadow.app.ShadowTone.Orange.ink
                "主观强度" -> com.shadow.app.ShadowTone.Purple.ink
                else -> null
            } })
            general.fields.filterNot { (label, _) -> label in setOf("运动时长（分钟）","距离（公里）","运动热量（千卡）") }
                .forEach { (label, value) -> Text("$label · $value") }
            fact.mealText("time_zone")?.let { Text("时区 · $it") }
            (detail?.mealText("notes") ?: detail?.mealText("note"))?.let { Text(it) }
            detail?.mealText("custom_title")?.let { Text(it) }
        }
        item {
            val recording = remember(fact) { workoutRecording(fact) }
            WorkoutRecordingChart(recording)
        }
        strength?.let {
            val exercises = it.getJSONArray("exercises").mealRows()
            val sets = exercises.flatMap { exercise -> exercise.getJSONArray("sets").mealRows() }
            item {
                Text(trainingFocus[it.getString("focus")] ?: "实际动作",style = MaterialTheme.typography.titleLarge)
                val totals = listOf("reps" to "次", "seconds" to "秒").mapNotNull { (field, unit) ->
                    sets.mapNotNull { set -> set.mealText(field)?.toIntOrNull() }.takeIf { values -> values.isNotEmpty() }
                        ?.let { values -> "${values.sum()} $unit" }
                }
                DataCaption((listOf("${exercises.size} 个动作", "${sets.size} 组") + totals).joinToString(" · "))
            }
            items(exercises) { row ->
                ShadowCard(padding = 14.dp) {
                    TrainingExerciseInfo(row.getJSONObject("exercise"))
                    TrainingSetTable(row.getJSONArray("sets").mealRows())
                }
            }
        }
        if (stale) return@LazyColumn
        fact.mealText("plan_id")?.let { plan -> item { OutlinedButton(onClick = { onPlan(plan) }) { Text("打开关联计划") } } }
        item { discuss() }
    }
}
@Composable internal fun TrainingExerciseInfo(exercise: JSONObject, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(exercise.getString("id")) { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.semantics {
            stateDescription = if (expanded) "动作指导已展开" else "动作指导已收起"
        }) {
            Text(exercise.getString("name"), Modifier.weight(1f, fill = false))
            Icon(if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown, null)
        }
        if (expanded) {
            Text(listOfNotNull(trainingFocus[exercise.getString("focus")],if (exercise.getString("equipment") == "dumbbell") "哑铃" else "徒手",
                if (exercise.getString("unit") == "seconds") "按秒记录" else "按次记录").joinToString(" · "))
            Text(exercise.getString("guidance"))
            Text(exercise.getString("caution"))
            trainingDifficulty[exercise.optString("difficulty")]?.let { Text("难度 · $it") }
            val browser=androidx.compose.ui.platform.LocalUriHandler.current
            val source=exercise.mealText("source_url")?.takeIf { url ->
                runCatching { java.net.URI(url).let { it.scheme=="https" && it.host!=null && it.rawUserInfo==null } }.getOrDefault(false)
            }
            var failed by remember(source){mutableStateOf(false)}
            if(source!=null)TextButton(onClick={ failed=runCatching { browser.openUri(source) }.isFailure }){Text("打开教学参考")}
            if(failed)Text("未能打开教学参考，请检查浏览器。")
        }
    }
}
