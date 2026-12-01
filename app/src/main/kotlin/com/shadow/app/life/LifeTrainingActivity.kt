package com.shadow.app.life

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import kotlinx.coroutines.CancellationException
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
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            BackHandler { model.back(::finish) }
            val title = when (model.screen) {
                TrainingScreen.Home -> "训练"
                TrainingScreen.Plan -> "训练计划"
                TrainingScreen.Fact -> "训练记录"
                TrainingScreen.PlanEditor -> if (model.id == null) "新建训练计划" else "编辑训练计划"
                TrainingScreen.Session -> "记录训练组次"
            }
            Scaffold(topBar = { TopAppBar(title = { Text(title) },navigationIcon = {
                IconButton(onClick = { model.back(::finish) }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }) }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    val owner = model.owner
                    when {
                        !model.ready || owner == null -> model.error?.let { JournalError(it,model::reload) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                        model.receipt != null -> TrainingReceipt(model) { model.back(::finish) }
                        else -> key(model.screen,model.id,owner.generation) {
                            when (model.screen) {
                                TrainingScreen.Home -> TrainingHome(model)
                                TrainingScreen.Plan -> model.plan?.let { plan -> TrainingPlanPage(model,plan) {
                                    LifeRecordDiscussion(this@LifeTrainingActivity,owner,ResourceRef("life.workout_plan",plan.id))
                                } }
                                TrainingScreen.Fact -> model.fact?.let { fact -> TrainingFactPage(fact,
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

@Composable private fun TrainingHome(model: TrainingModel) {
    var history by rememberSaveable { mutableStateOf(false) }
    val kind = if (history) "workout_session" else "workout_plan"
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        JournalDateSelector(model.date,model::selectTrainingDate,step = false)
        Row {
            TextButton(onClick = { model.navigate(TrainingScreen.PlanEditor) }) { Text("新建计划") }
            TextButton(onClick = { model.navigate(TrainingScreen.Session) }) { Text("自由训练") }
        }
        model.recent?.let { slot ->
            FilledTonalButton(onClick = { model.navigate(TrainingScreen.Session,slot.substringAfter('/').takeUnless { it == "new" }) }) { Text("继续上次训练") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!history,{history=false},{Text("我的计划")})
            FilterChip(history,{history=true},{Text("训练历史")})
        }
        key(kind) {
            var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
            var next by remember { mutableStateOf<String?>(null) }
            var cursor by remember { mutableStateOf<String?>(null) }
            var attempt by remember { mutableIntStateOf(0) }
            var loading by remember { mutableStateOf(true) }
            var failure by remember { mutableStateOf<String?>(null) }
            val seen = remember { mutableSetOf<String>() }
            LaunchedEffect(cursor,attempt) {
                loading = true; failure = null
                try {
                    val page = model.list(kind,cursor)
                    check(page.next == null || page.next != cursor && page.next !in seen) { "训练分页未能继续。" }
                    rows = (rows + page.records).distinctBy { it.getString("id") }
                    cursor?.let { seen.add(it) }; next = page.next
                } catch (cancel: CancellationException) { throw cancel }
                catch (problem: Exception) { failure = problem.message ?: "无法读取训练列表。" }
                finally { loading = false }
            }
            LazyColumn(Modifier.fillMaxSize(),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows,key = { it.getString("id") }) { row ->
                    OutlinedButton(onClick = { model.navigate(if (history) TrainingScreen.Fact else TrainingScreen.Plan,row.getString("id")) },modifier = Modifier.fillMaxWidth()) {
                        Column {
                            Text(row.getString("title"))
                            (if (history) row.mealText("happened_on") else trainingStates[row.mealText("state")])?.let { Text(it) }
                        }
                    }
                }
                item {
                    when {
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        failure != null -> JournalError(requireNotNull(failure)) { attempt++ }
                        next != null -> TextButton(onClick = { cursor = next }) { Text("更多记录") }
                        rows.isEmpty() -> Text(if (history) "还没有训练记录。" else "还没有训练计划。")
                    }
                }
            }
        }
    }
}

@Composable private fun TrainingPlanPage(model: TrainingModel, plan: TrainingPlan, discuss: @Composable () -> Unit) {
    val menu = plan.menu
    val preferred = menu?.let(::trainingPreferred).orEmpty()
    var records by remember { mutableStateOf<List<JSONObject>?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    LaunchedEffect(tries) {
        issue = null
        try { records = model.history() } catch (cancel: CancellationException) { throw cancel }
        catch (failed: Exception) { issue = failed.message ?: "训练历史暂不可读。" }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding = PaddingValues(18.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(plan.title,style = MaterialTheme.typography.headlineSmall)
            Text(trainingStates[plan.state] ?: plan.state)
            plan.note?.let { Text(it) }
            menu?.getJSONArray("days")?.mealRows()?.let { days ->
                Text(days.sortedBy { it.getInt("weekday") }.joinToString(" · ") { "周${trainingWeek[it.getInt("weekday")-1]} ${trainingFocus[it.getString("focus")]}" })
            }
        }
        if (plan.state == "active") item {
            JournalDateSelector(model.date,model::selectTrainingDate,step = false)
            Button(onClick = { model.navigate(TrainingScreen.Session,plan.id) }) { Text("按计划开始训练") }
        }
        item { OutlinedButton(onClick = { model.navigate(TrainingScreen.PlanEditor,plan.id) }) { Text("编辑计划") }; discuss() }
        if (menu != null) {
            item { Text("计划动作",style = MaterialTheme.typography.titleMedium) }
            val choices = trainingMenuExercises(menu)
            val selected = if (preferred.isEmpty()) choices else preferred.mapNotNull { id -> choices.find { it.getString("id") == id } }
            items(selected,key = { it.getString("id") }) { TrainingExerciseInfo(it) }
        }
        item { Text("最近两次执行",style = MaterialTheme.typography.titleMedium) }
        when {
            issue != null -> item { JournalError(requireNotNull(issue)) { tries++ } }
            records == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            records!!.isEmpty() -> item { Text("还没有关联这个计划的执行记录。") }
            else -> items(records.orEmpty(),key = { it.getString("id") }) { actual ->
                TextButton(onClick = { model.navigate(TrainingScreen.Fact,actual.getString("id")) }) { Text(actual.getString("occurred_on") + " · " + trainingType(actual.getString("session_type"))) }
            }
        }
    }
}
private fun trainingType(value: String) = if (value == "strength_training") "力量训练" else lifeRecordLabel(value) ?: value
@Composable private fun TrainingFactPage(fact: JSONObject, onPlan: (String)->Unit, discuss: @Composable ()->Unit) {
    val detail = fact.optJSONObject("detail")
    val strength = detail?.optJSONObject("strength_session")?.takeIf { it.optInt("version") == 1 }
    LazyColumn(Modifier.fillMaxSize(),contentPadding = PaddingValues(18.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(trainingType(fact.getString("session_type")),style = MaterialTheme.typography.headlineSmall)
            val general = remember(fact) {
                DayRecordTarget("health", "workout_session", fact.getString("id"), null)
                    .readDetail(JSONObject().put("kind", "workout_session").put("fact", fact))
            }
            general.fields.forEach { (label, value) -> Text("$label · $value") }
            fact.mealText("time_zone")?.let { Text("时区 · $it") }
            fact.mealText("heart_rate_avg")?.let { Text("平均心率 · $it") }
            fact.mealText("rpe")?.let { Text("主观强度 · $it") }
            (detail?.mealText("notes") ?: detail?.mealText("note"))?.let { Text(it) }
            detail?.mealText("custom_title")?.let { Text(it) }
        }
        item {
            val recording = remember(fact) { workoutRecording(fact) }
            WorkoutRecordingChart(recording)
        }
        strength?.let {
            item { Text(trainingFocus[it.getString("focus")] ?: "实际动作",style = MaterialTheme.typography.titleLarge) }
            items(it.getJSONArray("exercises").mealRows()) { row ->
                Column {
                    TrainingExerciseInfo(row.getJSONObject("exercise"))
                    row.getJSONArray("sets").mealRows().forEachIndexed { index,set -> Text("第 ${index+1} 组 · ${trainingSetText(set)}") }
                }
            }
        }
        fact.mealText("plan_id")?.let { plan -> item { OutlinedButton(onClick = { onPlan(plan) }) { Text("打开关联计划") } } }
        item { discuss() }
    }
}
@Composable internal fun TrainingExerciseInfo(exercise: JSONObject) {
    var expanded by rememberSaveable(exercise.getString("id")) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) { Text(exercise.getString("name")) }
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
