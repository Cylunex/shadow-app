package com.shadow.app.life

import com.shadow.app.ShadowRefresh

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shadow.bot.ResourceRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable internal fun rememberJournalDateSelection(
    state: LifeJournalState, today: LocalDate, visible: Boolean, datedLink: Boolean,
    editing: Boolean, following: androidx.compose.runtime.MutableState<Boolean> = rememberSaveable { mutableStateOf(!datedLink && state.date == today) },
    onDate: (LocalDate) -> Unit,
): (LocalDate) -> Unit {
    var followToday by following
    val ready = visible && followToday && !editing && !state.verifyingOwner && !state.saving && state.accountId != null
    LaunchedEffect(today, ready) {
        if (ready && state.date != today) onDate(today)
    }
    return { selected ->
        followToday = selected == today
        onDate(selected)
    }
}

internal enum class LifeWorkspacePage(val title: String) {
    Today("生活"), Meals("饮食记录"), Weight("体重趋势"), QuickRecord("快速记录")
}

internal enum class LifeQuickAction(val title: String) {
    Directory("关联项目"), Finance("消费规划"), Assistant("生活助手"), Capture("采集与归档"), Dining("食堂与饮食偏好"),
    Personal("个人记录"), Import("账单导入"), Travel("旅行地图"), Review("复盘与健康档案"),
    Training("训练计划"), AfterSale("购买售后"), Kitchen("厨房"), MealTemplates("餐食模板"),
    Meal("记一餐"), Weight("记体重"), Money("记收支"), Purchase("记购买"), Refund("选支出记退款"), Workout("记训练"),
    Trip("新建旅程"), Visit("记录到访"), Measurement("记健康指标"), Library("收存资料"), Item("新建物品"), Project("新建项目")
}

private val workspaceTools = linkedMapOf(
    LifeQuickAction.Training to Mark.Health, LifeQuickAction.AfterSale to Mark.Money, LifeQuickAction.Kitchen to Mark.Meal,
    LifeQuickAction.Import to Mark.Money, LifeQuickAction.Travel to Mark.Travel, LifeQuickAction.Review to Mark.Health,
    LifeQuickAction.Personal to Mark.Life, LifeQuickAction.Finance to Mark.Money, LifeQuickAction.Assistant to Mark.Assistant,
    LifeQuickAction.Capture to Mark.Library, LifeQuickAction.Dining to Mark.Meal, LifeQuickAction.Directory to Mark.More,
)

private val quickRecordTools = linkedMapOf(
    LifeQuickAction.Money to Mark.Money, LifeQuickAction.Purchase to Mark.Money, LifeQuickAction.Refund to Mark.Money,
    LifeQuickAction.Workout to Mark.Health, LifeQuickAction.Trip to Mark.Travel, LifeQuickAction.Visit to Mark.Travel,
    LifeQuickAction.Measurement to Mark.Health, LifeQuickAction.Library to Mark.Library,
    LifeQuickAction.Item to Mark.More, LifeQuickAction.Project to Mark.Life,
)

internal enum class JournalForm(val title: String) { Meal("快速记餐"), Weight("快速记体重") }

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
    onOpenHome: ((HomeSection,DayRecordTarget?) -> Unit)? = null,
    onFeatures: (() -> Unit)? = null,
    datedWeightTrend: Boolean = false,
    editHomeLayout: Boolean = false,
    model: LifeJournalViewModel = viewModel(),
    shellNavigation: (@Composable () -> Unit)? = null,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(model, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) model.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LifeWorkspaceContent(initialPage, state, onExit, onLogin, onLogout, model::selectDate,
        model::refresh, model::saveMeal, model::saveWeight, { model.retrySync(it) }, onDiscuss, onDevices, initialDate, initialMealId, initialAccountId, onTimeline, onInbox, onCollections, initialSubjectId, onSearch, onQuick, onOpenSubmission, onWeightSample, onOpenHome, onFeatures, datedWeightTrend, editHomeLayout,
        onWeightDays = model::selectWeightRange, photoPreview = model::previewMealPhoto, cachedHomeCards = { model.homeCards(state.date) }, shellNavigation = shellNavigation)
}

@OptIn(ExperimentalMaterial3Api::class)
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
    onSaveWeight: (String, String, String) -> Unit,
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
    onOpenHome: ((HomeSection,DayRecordTarget?) -> Unit)? = null,
    onFeatures: (() -> Unit)? = null,
    datedWeightTrend: Boolean = false,
    editHomeLayout: Boolean = false,
    photoPreview: (suspend (String, String, Int) -> android.graphics.Bitmap)? = null,
    cachedHomeCards: (() -> MutableMap<HomeSection, HomeCard>)? = null,
    onWeightDays: (LocalDate, Int) -> Unit,
    shellNavigation: (@Composable () -> Unit)? = null,
) {
    // An incoming record belongs to the first account that opens it. Signing in to another
    // account later must never replay that link against the new account's records.
    val targetDate = initialDate?.toString()
    val hasTarget = initialAccountId != null || initialMealId != null || initialDate != null
    val context = androidx.compose.ui.platform.LocalContext.current
    var sourceOwner by rememberSaveable(initialPage, targetDate, initialMealId, initialAccountId) { mutableStateOf(initialAccountId) }
    key(initialPage, state.accountId, state.subjectId, state.sessionGeneration, targetDate, initialMealId, initialAccountId) {
        var page by rememberSaveable { mutableStateOf(initialPage) }
        var mealId by rememberSaveable { mutableStateOf<String?>(null) }
        var form by rememberSaveable { mutableStateOf<JournalForm?>(null) }
        var showQueue by rememberSaveable { mutableStateOf(false) }
        var externalMeal by rememberSaveable { mutableStateOf(false) }
        var targetHandled by rememberSaveable { mutableStateOf(false) }
        val wrongOwner = sourceOwner != null && state.accountId != null && sourceOwner != state.accountId ||
            initialSubjectId != null && state.subjectId != null && initialSubjectId != state.subjectId
        var accountMenu by remember { mutableStateOf(false) }
        var confirmLogout by rememberSaveable { mutableStateOf(false) }
        var editingHome by rememberSaveable { mutableStateOf(editHomeLayout) }
        val layout = remember(state.accountId,state.subjectId) { LifeHomeLayout(context,state.accountId.orEmpty(),state.subjectId.orEmpty()) }
        var tiles by remember(layout) { mutableStateOf(layout.read()) }
        val homeApp=context.applicationContext as? com.shadow.life.ShadowApp
        val onHome=page==LifeWorkspacePage.Today && mealId==null && form==null && !showQueue && !wrongOwner && !state.verifyingOwner && state.accountId!=null && onOpenHome!=null
        val scaleOwner = if (!wrongOwner && !state.verifyingOwner && onOpenHome != null && state.accountId != null &&
            state.subjectId != null && state.sessionGeneration != null) DeviceOwner(state.accountId, state.sessionGeneration, state.subjectId) else null
        val activeTiles=tiles.filter(HomeTile::visible).mapTo(mutableSetOf()){it.section}
        val expandedTiles=tiles.filter{it.visible && !it.compact}.mapTo(mutableSetOf()){it.section}
        val remoteTiles = activeTiles - setOf(HomeSection.Scale, HomeSection.Meals)
        var homeRevision by remember{mutableIntStateOf(0)}
        val jobs = rememberCoroutineScope()
        val homeCards=remember(state.date,state.accountId,state.subjectId,state.sessionGeneration){
            if (state.accountId != null) cachedHomeCards?.invoke() ?: mutableStateMapOf() else mutableStateMapOf()
        }
        val homeLifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        val homeVisible = homeLifecycle.isAtLeast(Lifecycle.State.RESUMED)
        val today by com.shadow.app.rememberOverviewDay(homeVisible)
        val following = rememberSaveable { mutableStateOf(initialDate == null && initialMealId == null && state.date == today) }
        val selectDate = rememberJournalDateSelection(state, today, homeVisible, initialDate != null || initialMealId != null,
            editing = form != null || mealId != null, following = following, onDate = onDate)
        val showWeight = page == LifeWorkspacePage.Weight || page == LifeWorkspacePage.Today &&
            (HomeSection.Summary in activeTiles || HomeSection.Scale in activeTiles)
        val weightSettings = if (showWeight &&
            !wrongOwner && !state.verifyingOwner && state.accountId != null && state.subjectId != null && state.sessionGeneration != null)
            rememberHealthSettings(DeviceOwner(state.accountId, state.sessionGeneration, state.subjectId), homeVisible to homeRevision) else null
        LaunchedEffect(onHome,homeVisible,homeRevision,state.journalRevision,state.accountId,state.subjectId,state.sessionGeneration,state.date,activeTiles,expandedTiles) {
            if(!onHome || !homeVisible || homeApp==null)return@LaunchedEffect
            try{
                val current=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){homeApp.sessions.active()}
                check(current!=null && current.accountId==state.accountId && current.subjectId==state.subjectId && current.generation==state.sessionGeneration)
                loadHomeCards(homeApp,current,state.date,remoteTiles,expandedTiles){homeCards.putAll(it)}
            }catch(c:kotlinx.coroutines.CancellationException){throw c}
            catch(e:Exception){homeCards.putAll(remoteTiles.associateWith{HomeCard("无法读取此账号的首页数据。",error=true)})}
        }
        val showScaleReading = onHome && HomeSection.Scale in activeTiles
        val currentSettings by rememberUpdatedState(weightSettings)
        LaunchedEffect(showScaleReading, state.accountId, state.subjectId, state.sessionGeneration, state.date) {
            val account = state.accountId ?: return@LaunchedEffect
            val subject = state.subjectId ?: return@LaunchedEffect
            if (showScaleReading && homeApp != null) {
                try {
                    kotlinx.coroutines.flow.combine(homeApp.deviceSync.observe(account), snapshotFlow { currentSettings }) { status, settings ->
                        homeScaleCard(status, subject, settings)
                    }.collect { homeCards[HomeSection.Scale] = it }
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    homeCards[HomeSection.Scale] = HomeCard("本机读数暂时无法读取。", error = true)
                }
            }
        }
        LaunchedEffect(layout,state.verifyingOwner){if(!state.verifyingOwner)tiles=layout.read()}
        if (editingHome && onHome && (!hasTarget || targetHandled)) HomeLayoutEditor(tiles, { tiles = it; layout.save(it) }) {
            editingHome = false
            if (editHomeLayout) onExit()
        }
        if (confirmLogout && state.accountId != null && !wrongOwner && !state.verifyingOwner) {
            AlertDialog(
                onDismissRequest = { confirmLogout = false },
                title = { Text("退出 Life 账号？") },
                text = { Text("退出后会暂停此账号在本机的后台采集与同步。") },
                dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("取消") } },
                confirmButton = {
                    TextButton(onClick = {
                        confirmLogout = false
                        onLogout()
                    }) { Text("确认退出") }
                },
            )
        }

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

        var formDirty by remember(form) { mutableStateOf(false) }
        val back = com.shadow.app.rememberDraftBack(form != null && formDirty, form != null && state.saving) {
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
        val pagePositions = LifeWorkspacePage.entries.associateWith { item ->
            key(item, state.date) { rememberLazyListState() }
        }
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
            val scroll = key(title) { TopAppBarDefaults.pinnedScrollBehavior() }
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val insets = WindowInsets.safeDrawing
                Column(Modifier.fillMaxSize().windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .nestedScroll(scroll.nestedScrollConnection)) {
                    LifePageHeading(title, back, scroll = scroll, windowInsets = insets.only(WindowInsetsSides.Top)) {
                        if (onHome && !editingHome) shellNavigation?.invoke()
                        if (onHome && onSearch != null) IconButton(onClick = onSearch) {
                            Icon(Icons.Outlined.Search, "搜索生活记录")
                        }
                        if (state.accountId != null && !wrongOwner && form == null) Box {
                            IconButton(onClick = { accountMenu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "生活账号")
                            }
                            DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                                state.accountName?.takeIf(String::isNotBlank)?.let {
                                    Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                                    HorizontalDivider()
                                }
                                if(homeApp!=null && onOpenHome!=null)DropdownMenuItem(text={Text("健康指标与参考目标")},onClick={
                                    accountMenu = false
                                    jobs.launch {
                                        val current = withContext(Dispatchers.IO) {
                                            runCatching { homeApp.sessions.active() }.getOrNull()
                                        }
                                        if (current != null && state.accountId == current.accountId &&
                                            state.subjectId == current.subjectId && state.sessionGeneration == current.generation)
                                            context.startActivity(LifeHomeHealthSettingsActivity.intent(context,current))
                                    }
                                })
                                if (onHome) {
                                    DropdownMenuItem(text = { Text("自定义首页布局") }, onClick = {
                                        accountMenu = false
                                        editingHome = true
                                    })
                                    if (HomeSection.Browse !in activeTiles && onTimeline != null) {
                                        DropdownMenuItem(text = { Text("全天记录") }, onClick = {
                                            accountMenu = false
                                            onTimeline(state.date)
                                        })
                                    }
                                } else {
                                    if (onFeatures != null) DropdownMenuItem(text = { Text("查找生活功能") }, onClick = {
                                        accountMenu = false
                                        onFeatures()
                                    })
                                    if (onSearch != null) DropdownMenuItem(text = { Text("搜索原始记录") }, onClick = {
                                        accountMenu = false
                                        onSearch()
                                    })
                                }
                                if (onInbox != null) DropdownMenuItem(text = { Text("提醒收件箱") }, onClick = {
                                    accountMenu = false
                                    onInbox()
                                })
                                if (onDevices != null) DropdownMenuItem(text = { Text("设备与采集") }, onClick = {
                                    accountMenu = false
                                    onDevices()
                                })
                                DropdownMenuItem(text = { Text("接收旧 Life 本机数据") }, onClick = {
                                    accountMenu = false
                                    context.startActivity(android.content.Intent(context, LifeHandoffActivity::class.java))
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
                                    confirmLogout = true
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
                    if (page == LifeWorkspacePage.Today && form == null && mealId == null && !showQueue &&
                        state.subjectId != null && state.sessionGeneration != null && onDevices != null) {
                        LifeActiveCaptureBar(DeviceOwner(state.accountId, state.sessionGeneration, state.subjectId), onDevices)
                    }
                    val listState = pagePositions.getValue(page)
                    val openForm = form
                    if (openForm != null) {
                        JournalRecordEditor(openForm, state, selectDate, onSaveMeal, onSaveWeight, onRetry, { formDirty = it },
                            onTemplate = onQuick?.let { { it(LifeQuickAction.MealTemplates) } }) {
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
                    val journalItems: LazyListScope.() -> Unit = {
                        val cachedAt = when {
                            showQueue -> null
                            selectedMeal != null || page == LifeWorkspacePage.Meals -> state.mealsCachedAt
                            page == LifeWorkspacePage.Weight -> state.weightsCachedAt
                            page == LifeWorkspacePage.Today -> listOfNotNull(state.mealsCachedAt, state.weightsCachedAt).minOrNull()
                            else -> null
                        }
                        if (cachedAt != null) item { LifeOfflineLabel(cachedAt) }
                        if (showQueue) {
                            state.formError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                            if (state.submissions.isEmpty()) item { ShadowEmptyState(Mark.Life, "还没有从这里提交的记录。") }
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
                                    val void=if (state.subjectId!=null && state.sessionGeneration!=null) ({
                                        context.startActivity(LifeRecordVoidActivity.intent(context,VoidKind.Meal,meal.id,state.accountId,state.subjectId,state.sessionGeneration))
                                    }) else null
                                    val diet=if(state.subjectId!=null && state.sessionGeneration!=null) ({
                                        context.startActivity(LifeHealthInsightsActivity.destination(context,state.accountId,state.subjectId,state.sessionGeneration,"diet",state.date,meal.id))
                                    }) else null
                                    if (state.mealsCachedAt == null) {
                                        val preview: (suspend (String, Int) -> android.graphics.Bitmap)? = photoPreview?.let { read ->
                                            { imageId, size -> read(meal.id, imageId, size) }
                                        }
                                        val template = if (state.subjectId != null && state.sessionGeneration != null && meal.foods.isNotEmpty()) ({
                                            context.startActivity(LifeMealTemplatesActivity.intent(context, state.accountId, state.subjectId,
                                                state.sessionGeneration, state.date, meal.id))
                                        }) else null
                                        val repeat = if (state.subjectId != null && state.sessionGeneration != null && meal.foods.isNotEmpty()) ({
                                            context.startActivity(LifeMealItemsActivity.intent(context, state.accountId, state.subjectId,
                                                state.sessionGeneration, LocalDate.now()).putExtra("repeatMeal", meal.id))
                                        }) else null
                                        mealDetail(meal, state.date, onDiscuss, edit, manage, void, diet, state.sessionGeneration, preview, template, repeat)
                                    }
                                    else mealDetail(meal, state.date, null)
                                }
                            }
                        } else {
                            if (latest != null) item {
                                TextButton(onClick = { showQueue = true }) { Text("提交记录 · ${latest.message}") }
                            }
                            when (page) {
                                LifeWorkspacePage.Today -> {
                                    if (onOpenHome != null) item("common-services") {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            LifeSectionTitle("常用服务")
                                            LifeShortcutGrid(listOfNotNull(
                                                LifeShortcut(Mark.Money, "账本") { onOpenHome(HomeSection.Money, null) },
                                                LifeShortcut(Mark.Health, "健康") { onOpenHome(HomeSection.Health, null) },
                                                LifeShortcut(Mark.Meal, "饮食") { page = LifeWorkspacePage.Meals },
                                                onFeatures?.let { LifeShortcut(Mark.More, "全部功能", it) },
                                            ), columns = 4)
                                        }
                                    }
                                    item("home-date") { JournalDateSelector(state.date, selectDate) }
                                    tiles.filter(HomeTile::visible).forEach { tile ->
                                        when (tile.section) {
                                            HomeSection.Summary -> {
                                                item("summary") {
                                                    JournalDaySummary(state, onMeals = { page = LifeWorkspacePage.Meals },
                                                        onWeight = { page = LifeWorkspacePage.Weight }, onRefresh = onRefresh,
                                                        showMeals = onOpenHome == null || HomeSection.Meals !in activeTiles, settings = weightSettings)
                                                }
                                                if (onOpenHome != null) item("summary-domains") {
                                                    HomeDomainCard(tile, homeCards[tile.section],
                                                        { target -> onOpenHome(tile.section, target) }, { homeRevision++ })
                                                }
                                            }
                                            HomeSection.Entries -> {
                                                item("record-actions") {
                                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        LifeSectionTitle("快速记录")
                                                        RecordActions({ form = it }, onQuick, onQuick?.let { { page = LifeWorkspacePage.QuickRecord } })
                                                    }
                                                }
                                            }
                                            HomeSection.Browse -> {
                                                item("browse-actions") {
                                                    LifeShortcutGroup("查阅记录", listOfNotNull(
                                                        onTimeline?.let { LifeShortcut(Mark.Life, "全天记录") { it(state.date) } },
                                                        onSearch?.let { LifeShortcut(Mark.Library, "搜索生活记录", it) },
                                                        onCollections?.let { LifeShortcut(Mark.More, "浏览全部记录", it) },
                                                    ))
                                                }
                                            }
                                            HomeSection.Tools -> if (onQuick != null) item("workspace-tools") {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    LifeSectionTitle("生活功能")
                                                    LifeShortcutGrid(workspaceTools.map { (tool, mark) -> LifeShortcut(mark, tool.title) { onQuick(tool) } })
                                                }
                                            } else Unit
                                            HomeSection.Meals -> {
                                                if (onOpenHome != null) item("meals-summary") {
                                                    val reading = remember(state.meals, state.mealError, state.loading, state.mealsCachedAt) {
                                                        journalMealsHomeCard(state)
                                                    }
                                                    HomeDomainCard(tile, reading, { page = LifeWorkspacePage.Meals }, onRefresh)
                                                }
                                                if (!tile.compact && (onOpenHome == null || (state.mealError == null && state.meals.isNotEmpty()))) {
                                                    mealList(state, onRefresh, onMeal = { mealId = it },
                                                        showHeading = onOpenHome == null, showEnergy = onOpenHome == null)
                                                }
                                            }
                                            else -> if(onOpenHome!=null)item(key="home-"+tile.section.name){
                                                val card = when {
                                                    tile.section != HomeSection.Scale -> homeCards[tile.section]
                                                    weightSettings == null -> HomeCard("体重显示设置暂未就绪。")
                                                    "weight" in weightSettings.hidden -> HomeCard("已在健康设置中隐藏体重。")
                                                    else -> homeCards[tile.section]
                                                }
                                                HomeDomainCard(tile,card,{target->
                                                    if (tile.section == HomeSection.Scale && target == null) page = LifeWorkspacePage.Weight
                                                    else onOpenHome(tile.section,target)
                                                },{homeRevision++})
                                            }
                                        }
                                    }
                                    if (tiles.none(HomeTile::visible)) item { TextButton(onClick = { editingHome=true }) { Text("选择首页内容") } }
                                }
                                LifeWorkspacePage.Meals -> {
                                    item { JournalDateSelector(state.date, selectDate) }
                                    item { MealDayOverview(state, { form = JournalForm.Meal }, onQuick) }
                                    mealList(state, onRefresh, onMeal = { mealId = it }, showCoverage = false, photoPreview = photoPreview)
                                }
                                LifeWorkspacePage.Weight -> {
                                    if (homeApp != null && scaleOwner != null) item(key = "weigh") { InlineScaleCard(homeApp, scaleOwner) }
                                    item { JournalDateSelector(state.date, selectDate) }
                                    weightHistory(state, onRefresh, onRecord = { form = JournalForm.Weight }, onDiscuss.takeIf { state.weightsCachedAt == null }, onWeightSample, datedWeightTrend, weightSettings, { end, days -> following.value = end == today; onWeightDays(end, days) },
                                        fullEntry = onQuick?.let { open -> { open(LifeQuickAction.Weight) } })
                                }
                                LifeWorkspacePage.QuickRecord -> {
                                    item { JournalDateSelector(state.date, selectDate) }
                                    item { RecordActions({ form = it }, onQuick) }
                                    if (onQuick != null) item {
                                        val quickForms = listOf(
                                            LifeShortcut(Mark.Meal, JournalForm.Meal.title) { form = JournalForm.Meal },
                                            LifeShortcut(Mark.Scale, JournalForm.Weight.title) { form = JournalForm.Weight },
                                        )
                                        LifeShortcutGroup("更多记录方式", quickForms + quickRecordTools.map { (tool, mark) -> LifeShortcut(mark, tool.title) { onQuick(tool) } })
                                    }
                                }
                            }
                        }
                    }
                    @Composable fun journalContent() {
                        LazyColumn(Modifier.fillMaxSize(),
                            state = if (selectedMeal != null || showQueue) detailListState else listState,
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp), content = journalItems)
                    }
                    if (!showQueue && (selectedMeal != null || page != LifeWorkspacePage.QuickRecord)) {
                        ShadowRefresh(state.loading, {
                            onRefresh()
                            if (selectedMeal == null && page == LifeWorkspacePage.Today) homeRevision++
                        }, if (selectedMeal != null) "刷新餐食详情" else when (page) {
                            LifeWorkspacePage.Meals -> "刷新餐食"
                            LifeWorkspacePage.Weight -> "刷新体重"
                            else -> "刷新生活记录"
                        }, Modifier.fillMaxSize()) {
                            journalContent()
                        }
                    } else journalContent()
                }
            }
        }
    }
}

@Composable private fun SubmissionRow(submission: JournalSubmission, onRetry: (String) -> Unit, onOpen: ((String) -> Unit)?) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(submission.message)
            if (submission.voided) {
                Text("已作废，历史版本已保留", style = MaterialTheme.typography.bodySmall)
            } else if (submission.conflict || submission.canCorrect) {
                if (onOpen != null && (submission.measurementChange || submission.visitChange)) {
                    TextButton(onClick = { onOpen(submission.commandId) }) {
                        Text(if (submission.visitChange) "打开行程核对" else "读取最新版本")
                    }
                } else Text(if (submission.conflict) "请从原记录读取最新版本后更正。" else "请核对原表单后重新提交。")
            } else if (submission.status != JournalStatus.COMMITTED) {
                TextButton(onClick = { onRetry(submission.commandId) }) { Text("重新同步") }
            } else if (onOpen != null) TextButton(onClick = { onOpen(submission.commandId) }) { Text("查看原记录") }
        }
    }
}

@Composable internal fun JournalError(message: String, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.errorContainer) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(message, color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onRetry, colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer)) {
                Text("重新读取")
            }
        }
    }
}

@Composable private fun RecordActions(onRecord: (JournalForm) -> Unit, onQuick: ((LifeQuickAction) -> Unit)?, more: (() -> Unit)? = null) {
    LifeShortcutGrid(listOfNotNull(
        LifeShortcut(Mark.Meal, LifeQuickAction.Meal.title) { onQuick?.invoke(LifeQuickAction.Meal) ?: onRecord(JournalForm.Meal) },
        LifeShortcut(Mark.Scale, LifeQuickAction.Weight.title) { onQuick?.invoke(LifeQuickAction.Weight) ?: onRecord(JournalForm.Weight) },
        more?.let { LifeShortcut(Mark.Quick, "更多记录方式", it) },
    ), columns = if (more == null) 2 else 3)
}
