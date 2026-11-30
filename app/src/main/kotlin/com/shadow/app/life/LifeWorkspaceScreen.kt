package com.shadow.app.life

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shadow.bot.ResourceRef
import java.time.LocalDate

internal enum class LifeWorkspacePage(val title: String) {
    Today("生活"), Meals("饮食记录"), Weight("体重趋势"), QuickRecord("快速记录")
}

internal enum class LifeQuickAction(val title: String) {
    Training("训练计划"), AfterSale("购买售后"), Kitchen("厨房"),
    Money("记收支"), Purchase("记购买"), Refund("选支出记退款"), Workout("记训练"),
    Trip("新建旅程"), Visit("记录到访"), Measurement("记健康指标"), Library("收存资料"), Item("新建物品"), Project("新建项目")
}

private val workspaceTools = listOf(LifeQuickAction.Training, LifeQuickAction.AfterSale, LifeQuickAction.Kitchen)

internal enum class JournalForm(val title: String) { Meal("记一餐"), Weight("记体重") }

@Composable
internal fun LifeWorkspaceScreen(
    initialPage: LifeWorkspacePage,
    onExit: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onDiscuss: ((ResourceRef, String) -> Unit)? = null,
    onDevices: (() -> Unit)? = null,
    initialDate: LocalDate? = null,
    initialMealId: String? = null,
    initialAccountId: String? = null,
    onTimeline: ((LocalDate) -> Unit)? = null,
    onInbox: (() -> Unit)? = null,
    onCollections: (() -> Unit)? = null,
    initialSubjectId: String? = null,
    onSearch: (() -> Unit)? = null,
    onQuick: ((LifeQuickAction) -> Unit)? = null,
    onOpenSubmission: ((String) -> Unit)? = null,
    onWeightSample: ((JournalWeight) -> Unit)? = null,
    model: LifeJournalViewModel = viewModel(),
) {
    val state by model.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(model, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) model.onForeground()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LifeWorkspaceContent(initialPage, state, onExit, onLogin, onLogout, model::selectDate,
        model::refresh, model::saveMeal, model::saveWeight, { model.retrySync(it) }, onDiscuss, onDevices, initialDate, initialMealId, initialAccountId, onTimeline, onInbox, onCollections, initialSubjectId, onSearch, onQuick, onOpenSubmission, onWeightSample)
}

@Composable
internal fun LifeWorkspaceContent(
    initialPage: LifeWorkspacePage,
    state: LifeJournalState,
    onExit: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onDate: (LocalDate) -> Unit,
    onRefresh: () -> Unit,
    onSaveMeal: (String, List<String>, String, String) -> Unit,
    onSaveWeight: (String, String) -> Unit,
    onRetry: (String) -> Unit,
    onDiscuss: ((ResourceRef, String) -> Unit)?,
    onDevices: (() -> Unit)? = null,
    initialDate: LocalDate? = null,
    initialMealId: String? = null,
    initialAccountId: String? = null,
    onTimeline: ((LocalDate) -> Unit)? = null,
    onInbox: (() -> Unit)? = null,
    onCollections: (() -> Unit)? = null,
    initialSubjectId: String? = null,
    onSearch: (() -> Unit)? = null,
    onQuick: ((LifeQuickAction) -> Unit)? = null,
    onOpenSubmission: ((String) -> Unit)? = null,
    onWeightSample: ((JournalWeight) -> Unit)? = null,
) {
    // An incoming record belongs to the first account that opens it. Signing in to another
    // account later must never replay that link against the new account's records.
    val targetDate = initialDate?.toString()
    val hasTarget = initialAccountId != null || initialMealId != null || initialDate != null
    val context = androidx.compose.ui.platform.LocalContext.current
    var sourceOwner by rememberSaveable(initialPage, targetDate, initialMealId, initialAccountId) { mutableStateOf(initialAccountId) }
    key(initialPage, state.accountId, state.subjectId, targetDate, initialMealId, initialAccountId) {
        var page by rememberSaveable { mutableStateOf(initialPage) }
        var mealId by rememberSaveable { mutableStateOf<String?>(null) }
        var form by rememberSaveable { mutableStateOf<JournalForm?>(null) }
        var showQueue by rememberSaveable { mutableStateOf(false) }
        var externalMeal by rememberSaveable { mutableStateOf(false) }
        var targetHandled by rememberSaveable { mutableStateOf(false) }
        val wrongOwner = sourceOwner != null && state.accountId != null && sourceOwner != state.accountId ||
            initialSubjectId != null && state.subjectId != null && initialSubjectId != state.subjectId
        var accountMenu by remember { mutableStateOf(false) }

        LaunchedEffect(state.accountId, state.verifyingOwner) {
            if (hasTarget && !state.verifyingOwner && !targetHandled && !wrongOwner && state.accountId != null) {
                if (sourceOwner == null) sourceOwner = state.accountId
                targetHandled = true
                initialDate?.takeUnless { it == state.date }?.let(onDate)
                if (initialMealId != null) {
                    page = LifeWorkspacePage.Meals
                    externalMeal = true
                    mealId = initialMealId
                }
            }
        }

        fun back() {
            when {
                wrongOwner -> onExit()
                form != null -> form = null
                mealId != null -> if (externalMeal) onExit() else mealId = null
                showQueue -> showQueue = false
                page != initialPage -> page = initialPage
                else -> onExit()
            }
        }
        BackHandler { if (state.verifyingOwner) onExit() else back() }
        val savedContent = rememberSaveableStateHolder()
        if (state.verifyingOwner || (hasTarget && !wrongOwner && state.accountId != null && !targetHandled)) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(Modifier.safeDrawingPadding().padding(20.dp), contentAlignment = Alignment.TopCenter) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        } else savedContent.SaveableStateProvider("content") {
            val title = when {
                wrongOwner -> "生活记录"
                form != null -> form!!.title
                mealId != null -> "餐食详情"
                showQueue -> "提交记录"
                else -> page.title
            }
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = ::back) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                        }
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        if (state.accountId != null && !wrongOwner && form == null) Box {
                            IconButton(onClick = { accountMenu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "生活账号")
                            }
                            DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                                state.accountName?.takeIf(String::isNotBlank)?.let {
                                    Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                                    HorizontalDivider()
                                }
                                if (onInbox != null) DropdownMenuItem(text = { Text("提醒收件箱") }, onClick = {
                                    accountMenu = false
                                    onInbox()
                                })
                                if (onDevices != null) DropdownMenuItem(text = { Text("设备与采集") }, onClick = {
                                    accountMenu = false
                                    onDevices()
                                })
                                DropdownMenuItem(text = { Text("提交记录") }, onClick = {
                                    accountMenu = false
                                    externalMeal = false
                                    mealId = null
                                    form = null
                                    showQueue = true
                                })
                                DropdownMenuItem(text = { Text("退出 Life 账号") }, onClick = {
                                    accountMenu = false
                                    onLogout()
                                })
                            }
                        }
                    }
                    if (state.storageError != null || state.accountId == null) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when {
                                state.storageError != null -> {
                                    Text(state.storageError, color = MaterialTheme.colorScheme.error)
                                    OutlinedButton(onClick = onRefresh) { Text("重试") }
                                }
                                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                else -> {
                                    Text("登录 Life 后即可查看和记录饮食、体重。")
                                    Button(onClick = onLogin) { Text("登录 Life 账号") }
                                }
                            }
                        }
                        return@Column
                    }
                    if (wrongOwner) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("这条记录来自不同的 Life 账号。")
                            TextButton(onClick = onExit) { Text("返回来源页面") }
                        }
                        return@Column
                    }
                    val listState = key(page, state.date) { rememberLazyListState() }
                    val openForm = form
                    if (openForm != null) {
                        JournalRecordEditor(openForm, state, onDate, onSaveMeal, onSaveWeight, onRetry) {
                            form = null
                            if (page == LifeWorkspacePage.QuickRecord) {
                                page = if (openForm == JournalForm.Meal) LifeWorkspacePage.Meals else LifeWorkspacePage.Weight
                            }
                        }
                        return@Column
                    }

                    val detailListState = key(mealId, showQueue) { rememberLazyListState() }
                    val selectedMeal = mealId
                    val latest = state.submission
                    LazyColumn(
                        state = if (selectedMeal != null || showQueue) detailListState else listState,
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (showQueue) {
                            state.formError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                            if (state.submissions.isEmpty()) item { Text("还没有从这里提交的记录。") }
                            state.submissions.forEach { submission ->
                                item(key = submission.commandId) { SubmissionRow(submission, onRetry, onOpenSubmission) }
                            }
                        } else if (selectedMeal != null) {
                            val meal = state.meals.find { it.id == selectedMeal }
                            when {
                                state.mealError != null -> item { JournalError(state.mealError, onRefresh) }
                                state.loading && meal == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                meal == null -> item { Text("此记录已不在所选日期，返回即可查看当前列表。") }
                                else -> {
                                    val before = meal.snapshot
                                    val edit = if (before != null && state.subjectId != null && state.sessionGeneration != null) ({
                                        context.startActivity(LifeMealEditActivity.intent(context, state.accountId, state.subjectId, state.sessionGeneration, before))
                                    }) else null
                                    val manage = if (state.subjectId != null && state.sessionGeneration != null) ({
                                        context.startActivity(LifeMealItemsActivity.intent(context, state.accountId, state.subjectId, state.sessionGeneration, state.date, meal.id))
                                    }) else null
                                    mealDetail(meal, state.date, onDiscuss, edit, manage)
                                }
                            }
                        } else {
                            if (latest != null) item {
                                TextButton(onClick = { showQueue = true }) { Text("提交记录 · ${latest.message}") }
                            }
                            when (page) {
                                LifeWorkspacePage.Today -> {
                                    item { JournalDateSelector(state.date, onDate) }
                                    item {
                                        JournalDaySummary(state, onMeals = { page = LifeWorkspacePage.Meals },
                                            onWeight = { page = LifeWorkspacePage.Weight })
                                    }
                                    item { RecordActions { form = it } }
                                    if (onQuick != null) item { TextButton(onClick = { page = LifeWorkspacePage.QuickRecord }) { Text("更多记录方式") } }
                                    if (onTimeline != null) item { OutlinedButton(onClick = { onTimeline(state.date) }) { Text("全天记录") } }
                                    if (onSearch != null) item { TextButton(onClick = onSearch) { Text("搜索生活记录") } }
                                    if (onCollections != null) item { OutlinedButton(onClick = onCollections) { Text("浏览全部记录") } }
                                    if (onQuick != null) item {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            workspaceTools.forEach { tool -> FilledTonalButton(onClick = { onQuick(tool) }) { Text(tool.title) } }
                                        }
                                    }
                                    mealList(state, onRefresh, onMeal = { mealId = it })
                                }
                                LifeWorkspacePage.Meals -> {
                                    item { JournalDateSelector(state.date, onDate) }
                                    item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilledTonalButton(onClick = { form = JournalForm.Meal }) { Text("记一餐") }
                                        if (onQuick != null) OutlinedButton(onClick = { onQuick(LifeQuickAction.Kitchen) }) { Text("厨房") }
                                    } }
                                    mealList(state, onRefresh, onMeal = { mealId = it })
                                }
                                LifeWorkspacePage.Weight -> {
                                    item { JournalDateSelector(state.date, onDate) }
                                    weightHistory(state, onRefresh, onRecord = { form = JournalForm.Weight }, onDiscuss, onWeightSample)
                                }
                                LifeWorkspacePage.QuickRecord -> {
                                    item { JournalDateSelector(state.date, onDate) }
                                    item { RecordActions { form = it } }
                                    if (onQuick != null) items(LifeQuickAction.entries.filterNot(workspaceTools::contains)) { action ->
                                        OutlinedButton(onClick = { onQuick(action) }, modifier = Modifier.fillMaxWidth()) { Text(action.title) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun SubmissionRow(submission: JournalSubmission, onRetry: (String) -> Unit, onOpen: ((String) -> Unit)?) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(submission.message)
            if (submission.status != JournalStatus.COMMITTED) {
                TextButton(onClick = { onRetry(submission.commandId) }) { Text("重新同步") }
            } else if (onOpen != null) TextButton(onClick = { onOpen(submission.commandId) }) { Text("查看原记录") }
        }
    }
}

@Composable internal fun JournalError(message: String, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(message, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onRetry) { Text("重新读取") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun RecordActions(onRecord: (JournalForm) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onRecord(JournalForm.Meal) }) { Text("记一餐") }
        OutlinedButton(onClick = { onRecord(JournalForm.Weight) }) { Text("记体重") }
    }
}
