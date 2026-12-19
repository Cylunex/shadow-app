package com.shadow.app.life

import androidx.compose.ui.text.input.ImeAction
import com.shadow.app.ShadowTextField
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable internal fun TrainingEditor(model: TrainingModel, draft: JSONObject, back: () -> Unit) {
    val isPlan = model.screen == TrainingScreen.PlanEditor
    val menu = remember(draft) { model.menu() }
    val choices = remember(menu) { trainingMenuExercises(menu) }
    val base = draft.optJSONObject("base")?.let(::TrainingPlan)
    val frozen = draft.has("frozen")
    val enabled = !model.busy && !frozen
    val restSeconds = trainingRestRemaining(if (isPlan || frozen) 0L else draft.optLong("restUntil"))
    var picker by rememberSaveable { mutableStateOf(false) }
    var replacing by rememberSaveable { mutableIntStateOf(-1) }
    var equipment by rememberSaveable { mutableStateOf("") }
    var difficulty by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var custom by rememberSaveable { mutableStateOf(false) }
    var drop by remember { mutableStateOf(false) }
    val rows = if (isPlan) emptyList() else draft.getJSONArray("rows").mealRows()
    val selected = if (isPlan) draft.getJSONArray("preferred").trainingStrings() else rows.map { it.getJSONObject("exercise").getString("id") }
    fun toggle(row: JSONObject) {
        val itemId = row.getString("id")
        if (!isPlan && replacing >= 0) {
            model.changeRows { it.put("rows",alternativeExercise(it.getJSONArray("rows"),replacing,row)) }
            if(model.error==null)replacing=-1
            return
        }
        model.change { copy ->
            if (isPlan) {
                val next = if (itemId in selected) selected - itemId else selected + itemId
                require(next.size <= 30) { "常用动作最多 30 个。" }
                copy.put("preferred",JSONArray(next)).put("menuChanged",true)
            } else {
                require(itemId !in selected && selected.size < 30) { "一次训练最多 30 个不同动作。" }
                copy.getJSONArray("rows").put(trainingExerciseDraft(row))
            }
        }
    }
    if(replacing>=0) {
        var match by rememberSaveable(replacing){mutableStateOf("")}
        AlertDialog(onDismissRequest={replacing=-1}, title={Text("替换未完成的组次")}, text={
            Column {
                Text("保留已完成的组，替换后的组需要重新填写。", style = MaterialTheme.typography.bodySmall)
                ShadowSearchBar(match, { match = it }, "搜索动作")
                LazyColumn(Modifier.heightIn(max=320.dp)) {
                    val options=choices.filter { row -> row.getString("id")!=selected.getOrNull(replacing) &&
                        row.getString("name").contains(match.trim(),true) }
                    if(options.isEmpty())item { Text("没有匹配的动作。") }
                    items(options,key={it.getString("id")}) { exercise ->
                        TextButton(onClick={toggle(exercise)}){Text(exercise.getString("name"))}
                    }
                }
                model.error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            }
        },confirmButton={TextButton(onClick={replacing=-1}){Text("返回训练")}})
    }
    if (drop) AlertDialog(onDismissRequest = {drop=false}, title = {Text("放弃这份本机草稿？")},
        dismissButton = { TextButton(onClick = {drop=false}) { Text("继续填写") } },
        confirmButton = { TextButton(onClick = { drop = false; model.discard(back) }) { Text("放弃草稿") } })
    if (custom) CustomExerciseDialog(close = {custom=false}) { exercise ->
        model.change { copy ->
            require(selected.size < 30 && choices.size < 100) { "已达到本次动作数量上限。" }
            val extra = copy.optJSONArray("extra") ?: JSONArray().also { copy.put("extra",it) }
            extra.put(exercise)
            if (isPlan) {
                copy.getJSONArray("preferred").put(exercise.getString("id"))
                copy.put("menuChanged",true)
            } else copy.getJSONArray("rows").put(trainingExerciseDraft(exercise))
        }
        custom = false
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(),contentPadding = PaddingValues(18.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (frozen) item { Text("这份训练记录已准备好提交，重试会使用同一次请求。") }
        else if (isPlan) {
            item { ShadowTextField(draft.optString("title"), { value -> model.change { it.put("title",value) } },Modifier.fillMaxWidth(),
                enabled = enabled,singleLine = true,label = { Text("计划名称") }) }
            if (base != null) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    trainingStates.forEach { (key,label) -> ShadowFilterChip(draft.optString("state") == key,{model.change { it.put("state",key) }},{Text(label)},enabled=enabled) }
                }
            }
            if (base == null || base.editableMenu && base.schedule is JSONObject) item {
                Text("每周训练日",style=MaterialTheme.typography.titleMedium)
                val days = draft.getJSONArray("weekdays").let { values -> List(values.length()) { values.getInt(it) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    trainingWeek.forEachIndexed { index,label ->
                        val day = index+1
                        ShadowFilterChip(day in days,{
                            model.change {
                                require(days != listOf(day)) { "请至少保留一个训练日。" }
                                it.put("weekdays",JSONArray(if (day in days) days - day else days + day)).put("daysChanged",true)
                            }
                        },{Text("周$label")},enabled=enabled)
                    }
                }
            }
            item {
                Text("常用动作 · ${selected.size}",style = MaterialTheme.typography.titleMedium)
                if (base?.editableMenu == false) Text("该计划的旧版动作内容将原样保留。")
            }
            items(selected,key = { "selected/$it" }) { id ->
                choices.find { it.getString("id") == id }?.let { exercise ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TrainingExerciseInfo(exercise, Modifier.weight(1f))
                        TextButton(onClick = { toggle(exercise) }, enabled = enabled && base?.editableMenu != false) { Text("移出计划") }
                    }
                }
            }
        } else {
            item {
                Text(draft.mealText("planTitle") ?: "自由训练",style = MaterialTheme.typography.titleLarge)
                Text(draft.getString("date") + " · " + draft.getString("zone"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    trainingFocus.forEach { (key,label) -> ShadowFilterChip(draft.getString("focus") == key,{model.change { it.put("focus",key) }},{Text(label)},enabled = enabled) }
                }
            }
            item { TrainingRestOptions(draft, enabled, model::change) }
            if (restSeconds > 0 || model.canUndoRows) stickyHeader("training-controls") {
                Column {
                    if (restSeconds > 0) TrainingRestTimer(restSeconds, enabled, model::change)
                    if (model.canUndoRows) Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
                        TextButton(onClick = model::undoRowChange) { Text("撤销上次动作或组次调整") }
                    }
                }
            }
            items(rows,key = { "actual/" + it.getJSONObject("exercise").getString("id") }) { row ->
                val exercise = row.getJSONObject("exercise")
                val index = rows.indexOf(row)
                TrainingSets(model, draft, exercise, row, index, enabled) {
                    val sets = row.getJSONArray("sets").mealRows()
                    val allowReplace = sets.any { !it.optBoolean("done") }
                    if (allowReplace || rows.size > 1) {
                        var menuOpen by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menuOpen = true }, enabled = enabled) {
                                Icon(Icons.Outlined.MoreVert, "${exercise.getString("name")} 的操作")
                            }
                            DropdownMenu(menuOpen, { menuOpen = false }) {
                                if (allowReplace) DropdownMenuItem(text = { Text("换动作") }, onClick = {
                                    menuOpen = false
                                    replacing = index
                                })
                                for ((offset, label) in listOf(-1 to "上移", 1 to "下移")) {
                                    if (index + offset in rows.indices) DropdownMenuItem(text = { Text(label) }, onClick = {
                                        menuOpen = false
                                        model.changeRows { copy ->
                                            val ordered = copy.getJSONArray("rows").mealRows().toMutableList()
                                            ordered.add(index + offset, ordered.removeAt(index))
                                            copy.put("rows", JSONArray(ordered))
                                        }
                                    })
                                }
                                if (sets.none { it.optBoolean("done") }) DropdownMenuItem(
                                    text = { Text("移除动作", color = MaterialTheme.colorScheme.error) },
                                    onClick = { menuOpen = false; model.changeRows { it.getJSONArray("rows").remove(index) } })
                            }
                        }
                    }
                }
                HorizontalDivider()
            }
        }
        if (!frozen && base?.editableMenu != false) {
            item { OutlinedButton(onClick = {picker = !picker;replacing=-1},enabled = enabled) { Text(if (picker) "收起动作库" else "从动作库选择") } }
            if (picker) {
                item {
                    ShadowSearchBar(query, { query = it }, "查找动作或部位")
                    TrainingFilter("器械",trainingEquipment,equipment){equipment=it}
                    TrainingFilter("难度",trainingDifficulty,difficulty){difficulty=it}
                    TextButton(onClick = {custom=true},enabled=enabled) { Text("录入自定义动作") }
                }
                val shown = choices.filter {
                    (equipment.isEmpty() || it.optString("equipment")==equipment) && (difficulty.isEmpty() || it.optString("difficulty")==difficulty) &&
                        (it.getString("name").contains(query.trim(),true) || trainingFocus[it.optString("focus")].orEmpty().contains(query.trim()))
                }
                if (shown.isEmpty()) item { Text("没有匹配的动作。") }
                items(shown,key={ "catalog/" + it.getString("id") }) { exercise ->
                    val marked = exercise.getString("id") in selected
                    Column {
                        TrainingExerciseInfo(exercise)
                        TextButton(onClick = { toggle(exercise) },enabled = enabled && (isPlan || !marked)) {
                            Text(if (marked && isPlan) "移出计划" else if (marked) "已加入训练" else "加入" + exercise.getString("name"))
                        }
                    }
                }
            }
        }
        model.error?.let { item { Text(it,color = MaterialTheme.colorScheme.error) } }
        item {
            if (rows.isNotEmpty()) {
                val totals = trainingTotals(rows)
                Text(listOfNotNull("已确认 ${totals.exercises} 个动作","${totals.sets} 组",
                    if (totals.reps > 0) "${totals.reps} 次" else null,
                    if (totals.seconds > 0) "${totals.seconds} 秒" else null).joinToString(" · "))
                if (totals.unconfirmed > 0) DataCaption("另有 ${totals.unconfirmed} 组已填写但未确认，保存时将跳过。")
            }
            Button(onClick=model::save,enabled=!model.busy,modifier=Modifier.fillMaxWidth()) {
                Text(if (frozen) "继续保存" else if (isPlan) "保存计划" else "保存已完成组")
            }
            if (!frozen) TextButton(onClick={drop=true},enabled=enabled) { Text("放弃本机草稿") }
        }
    }
}

@Composable private fun TrainingSets(model: TrainingModel, draft: JSONObject, exercise: JSONObject, row: JSONObject, index: Int, enabled: Boolean, actions: @Composable () -> Unit) {
    fun edit(change: (JSONArray) -> Unit) = model.change { copy -> change(copy.getJSONArray("rows").getJSONObject(index).getJSONArray("sets")) }
    val sets = row.getJSONArray("sets").mealRows()
    var history by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            TrainingExerciseInfo(exercise, Modifier.weight(1f))
            actions()
        }
        TextButton(onClick={history=!history}) { Text(if (history) "收起动作记录" else "查看以往组次") }
        if (history) ExerciseHistory(model,exercise,LocalDate.parse(draft.getString("date")),
            if(enabled && sets.size==1 && sets.single().optString("value").isBlank() && sets.single().optString("load").isBlank()) { previous -> model.change { copy ->
                val restored=previous.mealRows().map { set -> JSONObject().put("value",set.getString(exercise.getString("unit")))
                    .put("load",set.mealText("load_kg").orEmpty()).put("done",false) }
                copy.getJSONArray("rows").getJSONObject(index).put("sets",JSONArray(restored))
            } } else null)
        sets.forEachIndexed { number,set ->
            val marked = set.optBoolean("done")
            val reps = exercise.getString("unit") == "reps"
            val dumbbell = exercise.getString("equipment") == "dumbbell"
            val heading = "第 ${number + 1} 组"
            var problem by remember(set.toString()) { mutableStateOf<String?>(null) }
            @Composable fun Done() {
                Checkbox(marked, { value ->
                    if (value) {
                        problem = runCatching { trainingSet(exercise, set) }.exceptionOrNull()?.message
                        if (problem != null) return@Checkbox
                    }
                    model.change { copy ->
                    val current = copy.getJSONArray("rows").getJSONObject(index).getJSONArray("sets").getJSONObject(number)
                    current.put("done", value)
                    if (value) copy.put("restUntil", System.currentTimeMillis() + 1000L * copy.optInt("restSeconds", 60))
                } }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "${heading}完成" })
            }
            @Composable fun Load(modifier: Modifier) {
                ShadowTextField(set.optString("load"), { value -> edit { it.getJSONObject(number).put("load", value).put("done", false) } },
                    modifier, enabled = enabled, singleLine = true, label = { Text("每只 kg") }, imeAction = ImeAction.Next,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
            @Composable fun Count(modifier: Modifier) {
                ShadowTextField(set.optString("value"), { value -> edit { it.getJSONObject(number).put("value", value).put("done", false) } },
                    modifier, enabled = enabled, singleLine = true, label = { Text(if (reps) "次数" else "秒数") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth >= (if (dumbbell) 269 else 188).dp * LocalDensity.current.fontScale
                if (compact) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(heading, style = MaterialTheme.typography.labelMedium)
                    if (dumbbell) Load(Modifier.weight(1f))
                    Count(Modifier.weight(1f))
                    Done()
                } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        Done()
                    }
                    if (dumbbell) Load(Modifier.fillMaxWidth())
                    Count(Modifier.fillMaxWidth())
                }
            }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (sets.size>1 && !marked) TextButton(onClick = {
                model.changeRows { it.getJSONArray("rows").getJSONObject(index).getJSONArray("sets").remove(number) }
            }, enabled = enabled) { Text("移除此组") }
        }
        Row {
            TextButton(onClick = {
                edit { rows ->
                    require(rows.length() < 30) { "一个动作最多 30 组。" }
                    val previous = rows.optJSONObject(rows.length() - 1)
                    rows.put(JSONObject().put("load", previous?.optString("load").orEmpty())
                        .put("value", previous?.optString("value").orEmpty()))
                }
            }, enabled = enabled && sets.size < 30) { Text("添加一组") }
        }
    }
}
@Composable private fun ExerciseHistory(model: TrainingModel, exercise: JSONObject, date: LocalDate, reuse: ((JSONArray)->Unit)?) {
    var data by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        try {
            val result = mutableListOf<JSONObject>()
            val seen = mutableSetOf<String>()
            var cursor: String? = null
            do {
                val page = model.prior(exercise,cursor)
                for (actual in page) {
                    check(seen.add(actual.getString("record_id"))) { "动作历史分页没有继续。" }
                    if (LocalDate.parse(actual.getString("occurred_on")) <= date) result.add(actual)
                }
                cursor = page.lastOrNull()?.getString("record_id")
            } while (page.size == 3 && result.size < 3)
            data = result.take(3)
        } catch(cancel:CancellationException){throw cancel}
        catch(failed:Exception){error=failed.message ?: "动作历史暂不可读。"}
    }
    when {
        error != null -> JournalError(requireNotNull(error)) { attempt++ }
        data == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        data!!.isEmpty() -> Text("此前没有相同单位和器械的训练组次。")
        else -> data.orEmpty().forEachIndexed { index,actual ->
            if(index==0 && reuse!=null && actual.getJSONArray("sets").length() in 1..30)
                TextButton(onClick={reuse(actual.getJSONArray("sets"))}){Text("沿用上次组次")}
            Text(actual.getString("occurred_on"), style = MaterialTheme.typography.titleSmall)
            TrainingSetTable(actual.getJSONArray("sets").mealRows())
        }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun CustomExerciseDialog(close:()->Unit, save:(JSONObject)->Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    var caution by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf("") }
    var focus by rememberSaveable { mutableStateOf("chest") }
    var difficulty by rememberSaveable { mutableStateOf("moderate") }
    var dumbbell by rememberSaveable { mutableStateOf(false) }
    var timed by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest=close,title={Text("自定义动作")},confirmButton={TextButton(onClick={
        try { save(trainingCustom(name,focus,dumbbell,timed,difficulty,notes,caution,source)) } catch(invalid:IllegalArgumentException) { error=invalid.message }
    }){Text("加入动作")}},dismissButton={TextButton(onClick=close){Text("取消")}},text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item { ShadowTextField(name,{name=it},label={Text("动作名称")}) }
            item { FlowRow { trainingFocus.forEach { (key,label) -> ShadowFilterChip(focus==key,{focus=key},{Text(label)}) } } }
            item { FlowRow { mapOf("easy" to "入门","moderate" to "进阶","challenging" to "挑战").forEach { (key,label) -> ShadowFilterChip(difficulty==key,{difficulty=key},{Text(label)}) } } }
            item { Row { ShadowFilterChip(!dumbbell,{dumbbell=false},{Text("徒手")});ShadowFilterChip(dumbbell,{dumbbell=true},{Text("哑铃")}) } }
            item { Row { ShadowFilterChip(!timed,{timed=false},{Text("按次")});ShadowFilterChip(timed,{timed=true},{Text("按秒")}) } }
            item { ShadowTextField(notes,{notes=it},label={Text("动作说明")}) }
            item { ShadowTextField(caution,{caution=it},label={Text("注意事项")}) }
            item { ShadowTextField(source,{source=it},singleLine=true,label={Text("教学来源网址")}) }
            error?.let { item { Text(it,color=MaterialTheme.colorScheme.error) } }
        }
    })
}
