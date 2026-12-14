package com.shadow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.life.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal val LocalModuleRequests = staticCompositionLocalOf<MutableIntState?> { null }

internal suspend fun <T> MutableIntState?.trackModuleRead(read: suspend () -> T): T {
    if (this == null) return read()
    intValue++
    return try { read() } finally { intValue-- }
}

private val domainLinks = mapOf(
    HomeSection.Money to "browse/Money", HomeSection.Agenda to "finance/Occurrences",
    HomeSection.Activity to "insights/activity", HomeSection.Body to "insights/body", HomeSection.Sleep to "insights/sleep",
    HomeSection.Training to "training", HomeSection.Travel to "travel", HomeSection.Library to "browse/Library",
    HomeSection.Items to "browse/Items", HomeSection.Plans to "browse/Plans", HomeSection.Capture to "capture/recordings",
    HomeSection.Meals to "meals",
)

private fun sections(module: ShadowModule, tab: Int) = when (module) {
    ShadowModule.Money -> when (tab) {
        0 -> listOf(HomeSection.Agenda, HomeSection.Money)
        2 -> listOf(HomeSection.Agenda)
        else -> listOf(HomeSection.Money)
    }
    ShadowModule.Health -> when (tab) {
        0 -> listOf(HomeSection.Sleep, HomeSection.Activity, HomeSection.Training)
        1 -> listOf(HomeSection.Body, HomeSection.Sleep, HomeSection.Activity)
        2 -> listOf(HomeSection.Training)
        else -> listOf(HomeSection.Body)
    }
    ShadowModule.Food -> if (tab <= 1) listOf(HomeSection.Meals) else emptyList()
    ShadowModule.Travel -> listOf(HomeSection.Travel)
    ShadowModule.Library -> if (tab != 2) listOf(HomeSection.Library) else emptyList()
    ShadowModule.Daily -> when (tab) {
        2 -> listOf(HomeSection.Items)
        else -> listOf(HomeSection.Plans)
    }
    ShadowModule.Capture -> if (tab != 3) listOf(HomeSection.Capture) else emptyList()
    else -> emptyList()
}

@Composable internal fun ShadowModuleScreen(module: ShadowModule, state: ScreenState, vm: BotViewModel, search: () -> Unit) {
    val launcher = moduleLauncher(state, vm, search)
    val app = LocalContext.current.applicationContext as? ShadowApp
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val day by rememberOverviewDay(resumed)
    val layout = moduleLayouts.getValue(module)
    val pages = rememberSaveableStateHolder()
    var active by rememberSaveable(module) { mutableIntStateOf(0) }
    val colors = MaterialTheme.colorScheme
    val accent = shadowAccent(module.ordinal)
    val fromSearch = (state.destination as? Destination.Module)?.fromSearch == true
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp).heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (fromSearch) IconButton(onClick = search) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回搜索结果") }
            else IconButton(onClick = { vm.navigate(Destination.Ecosystem) }) { Icon(Icons.Outlined.Home, "返回概览") }
            Text(module.title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            if (module != ShadowModule.Assistant && LocalDensity.current.fontScale <= 1.35f) {
                IconButton(onClick = { vm.enterAssistant() }) { MarkIcon(Mark.Assistant, Modifier.size(24.dp).semantics { contentDescription = "打开助手" }) }
            }
            if (fromSearch) IconButton(onClick = { vm.navigate(Destination.Ecosystem) }) { Icon(Icons.Outlined.Home, "返回概览") }
            else IconButton(onClick = search) { Icon(Icons.Outlined.Search, "搜索功能和记录") }
            ModuleSwitchButton(launcher.pick)
        }
        Box(Modifier.weight(1f)) {
            pages.SaveableStateProvider(active) {
                val pending = remember(active) { mutableIntStateOf(0) }
                CompositionLocalProvider(LocalModuleRequests provides pending) {
                    ModulePage(module, layout, active, launcher, state, vm, app, day, resumed, accent)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surface, windowInsets = WindowInsets(0)) {
            layout.tabs.forEachIndexed { i, tab ->
                ShadowNavigationItem(active == i, tab.title, tab.mark, if (shadowDark) accent else colors.primary) { active = i }
            }
        }
    }
}

@Composable private fun ModulePage(module: ShadowModule, layout: ModuleLayout, active: Int,
    launcher: ModuleLauncher, state: ScreenState, vm: BotViewModel, app: ShadowApp?, day: LocalDate, resumed: Boolean, accent: Color) {
    val context = LocalContext.current
    val launch = rememberLifeIntentLauncher(vm, state)
    val shown = sections(module, active)
    val top = active == 0
    val tab = layout.tabs[active]
    var retry by remember { mutableIntStateOf(0) }
    val checked by activeOverviewOwner(app.takeIf { shown.isNotEmpty() }, resumed, retry)
    val owner = checked?.result?.getOrNull()
    var loadingCards by remember(day, owner, shown, retry) { mutableStateOf(owner != null && shown.isNotEmpty()) }
    val pending = LocalModuleRequests.current
    val sync = rememberJournalChanges(app, owner)
    LaunchedEffect(sync.revision) { if (sync.revision > 0 && resumed) retry++ }
    val cards = remember(day, owner, shown) { mutableStateMapOf<HomeSection, HomeCard>() }
    LaunchedEffect(app, owner, resumed, day, retry, active, checked?.revision) {
        if (app != null && owner != null && resumed && checked?.revision == retry && shown.isNotEmpty()) {
            val expanded = shown.filter { it == HomeSection.Money || it == HomeSection.Library ||
                module == ShadowModule.Health && active == 1 }.toSet()
            loadingCards = true
            try {
                loadHomeCards(app, owner, day, shown.toSet(), expanded) { cards.putAll(it) }
            } finally {
                loadingCards = false
            }
        }
    }
    val indicator = when (module) {
        ShadowModule.Investment -> Indicator.Portfolio
        ShadowModule.Daily -> Indicator.Week
        else -> null
    }
    val readings = if (top && indicator != null)
        overviewReadings(app, checked, day, resumed, retry, setOf(indicator), vm.overviewMemory) else null
    val summary = indicator?.let { readings?.values?.get(it) }
    val notes by produceState<Result<List<PersonalNote>>?>(null, module, top, resumed, retry) {
        if (module == ShadowModule.Library && top && resumed)
            value = withContext(Dispatchers.IO) { runCatching { PersonalLibraryStore(SecureStateStore(context)).notes() } }
    }
    val connected = state.assistantOnline
    val roles = if (connected) state.bot.roles.filterNot { it.archived } else emptyList()
    val functions = tab.keys.mapNotNull(launcher.features::get)
    var directoryOpen by rememberSaveable(module) { mutableStateOf(false) }
    if (directoryOpen) FeatureDirectorySheet(module, launcher) { directoryOpen = false }
    val needsAccount = shown.isNotEmpty() && checked != null && owner == null
    val connectInHero = top && needsAccount && module != ShadowModule.Library && checked?.result?.isSuccess == true
    val agenda = module == ShadowModule.Assistant && top && connected && roles.isNotEmpty() && "agenda" in state.bot.capabilities
    val works = module == ShadowModule.Assistant && top && connected && roles.isNotEmpty() && "workBrowse" in state.bot.capabilities
    val research = module == ShadowModule.Investment && "invest/settlement" in tab.keys && FoliantClient.configured
    val trades = module == ShadowModule.Investment && (top || active == 3) && FoliantClient.configured
    var pulled by remember { mutableStateOf(false) }
    val loading = loadingCards || checked?.revision != retry || readings?.refreshing == true ||
        (pending?.intValue ?: 0) > 0 || agenda && state.bot.agenda.loading
    LaunchedEffect(pulled, loading, resumed) {
        if (!resumed) pulled = false
        else if (pulled && !loading) {
            withFrameNanos { }
            if (pending?.intValue == 0) pulled = false
        }
    }
    ShadowRefresh(
        refreshing = pulled,
        refresh = { pulled = true; retry++; if (agenda) vm.refreshAgenda() }, label = "刷新当前数据",
        enabled = shown.isNotEmpty() || readings != null || agenda || works || research || trades,
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (top) {
                item("hero") {
                    val reading = when (module) {
                        ShadowModule.Money -> cards[HomeSection.Money]?.let { lifeReading(Indicator.Spending, it) }
                        ShadowModule.Health -> cards[HomeSection.Activity]?.let { lifeReading(Indicator.Steps, it) }
                        ShadowModule.Food -> cards[HomeSection.Meals]?.let { lifeReading(Indicator.Meals, it) }
                        ShadowModule.Travel -> cards[HomeSection.Travel]?.let {
                            Reading(it.metrics.getOrNull(1)?.second.orEmpty(), note = it.metrics.firstOrNull()?.let { v -> v.first + " " + v.second }
                                ?: it.summary, cachedAt = it.cachedAt, failed = it.error)
                        }
                        ShadowModule.Capture -> cards[HomeSection.Capture]?.let {
                            Reading(note = it.summary, cachedAt = it.cachedAt, failed = it.error)
                        }
                        ShadowModule.Library -> notes?.fold({ Reading(it.size.toString(), "篇", "保存在本机") },
                            { Reading(note = "本机资料读取失败", failed = true) })
                        ShadowModule.Assistant -> if (connected) Reading(roles.size.toString(), "位", "可用伙伴")
                            else Reading(note = "连接助手后查看伙伴与事项")
                        else -> summary
                    }
                    val label = when (module) {
                        ShadowModule.Money -> "今日净支出"
                        ShadowModule.Health -> "今日步数"
                        ShadowModule.Food -> if (reading?.unit == "千卡") "今日摄入" else "今日餐食"
                        ShadowModule.Investment -> reading?.label ?: "投资资产"
                        ShadowModule.Travel -> "在途旅程"
                        ShadowModule.Library -> "本机笔记"
                        ShadowModule.Daily -> "本周已办"
                        ShadowModule.Capture -> "今日采集"
                        ShadowModule.Assistant -> "我的伙伴"
                    }
                    val placeholder = when {
                        connectInHero -> module.subtitle
                        needsAccount -> "账号暂不可用"
                        else -> "正在读取…"
                    }
                    if (reading?.assets != null) PortfolioSummary(reading.assets) { launcher.open("invest/$it") }
                    else ModuleHero(module, accent,
                        label = if (connectInHero) module.title + "概览" else label,
                        reading = reading ?: Reading(note = placeholder),
                        title = if (connectInHero) "连接生活账号" else launcher.features.getValue(layout.primary).shortTitle,
                        open = { launcher.open(if (connectInHero) "today" else layout.primary) },
                        openGoal = { launcher.open(if (module == ShadowModule.Health) "insights/activity" else "review/Weekly") },
                        retry = { retry++ })
                }
                item("shortcuts") {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("快捷入口", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            DirectoryButton({ directoryOpen = true }, module)
                        }
                        ShortcutGrid(launcher.shortcuts(layout.shortcuts, compact = true))
                    }
                }
            }
            if (!top) item("features") {
                ModuleActions(tab.title, functions, launcher) { DirectoryButton({ directoryOpen = true }, module) }
            }
            if (needsAccount && !connectInHero) item("account") {
                ShadowCard(padding = 14.dp) {
                    if (checked?.result?.isFailure == true) JournalError("暂时无法读取生活账号。") { retry++ }
                    else ShadowRow(Mark.Life, "连接生活账号", "查看${module.title}记录", open = { launcher.open("today") })
                }
            }
            if (module == ShadowModule.Library && top && !notes?.getOrNull().isNullOrEmpty()) item("notes") {
                ShadowCard(padding = 16.dp) {
                    Text("最近笔记", style = MaterialTheme.typography.titleMedium)
                    for (note in notes?.getOrNull().orEmpty().take(3)) {
                        ShadowRow(Mark.Quick, note.title, open = { vm.openLocalNote(note.id) })
                    }
                }
            }
            if (agenda)
                item("agenda") { AgendaPreview(state, vm) { launcher.open("agenda") } }
            if (research)
                item("research") { FoliantResearchPreview(retry) { launcher.open("invest/$it") } }
            if (works)
                item("works") {
                    ShadowCard {
                        Text("助手事项", style = MaterialTheme.typography.titleMedium)
                        AssistantOverview("", vm, state, revision = retry)
                    }
                }
            if (trades) item("trades") {
                ShadowCard {
                    Text("最近成交", style = MaterialTheme.typography.titleMedium)
                    InvestmentOverview("", vm, revision = retry, origin = state.destination)
                }
            }
            if (app != null && owner != null) {
                if (module == ShadowModule.Daily && top && resumed) item("upcoming") {
                    LifeUpcoming(app, owner, day, launch, preview = { launcher.open("upcoming") }, refreshEpoch = retry)
                }
                if (module == ShadowModule.Food && top) item("meals") {
                    ModuleMeals(app, owner, day, resumed, retry, { retry++ }, record = { type ->
                        launch(LifeMealItemsActivity.intent(context, owner.accountId, owner.subjectId, owner.generation, day)
                            .putExtra("initialType", type))
                    }) { meal ->
                        launch(LifeWorkspaceActivity.mealIntent(context, day, meal.id, owner))
                    }
                }
                // Meal count and energy are already in the hero, with individual meals directly below.
                for (section in shown) {
                    if (top && section == HomeSection.Meals) continue
                    item(section.name) {
                        HomeDomainCard(HomeTile(section, true), cards[section], open = { record ->
                            if (record == null) launcher.open(domainLinks.getValue(section))
                            else if (record.domain == "library" && record.kind == "library_item")
                                launch(LifeReferenceActivity.forAccount(context, record.id, owner.accountId, owner.subjectId))
                            else launch(LifeDayDetailActivity.intent(context, owner, record))
                        }, retry = { retry++ })
                    }
                }
            }
            if (top) item("features") { ModuleActions(module.title + "功能", functions, launcher) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ModuleHero(module: ShadowModule, accent: Color, label: String, reading: Reading, title: String,
    open: () -> Unit, openGoal: () -> Unit, retry: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(heroSurface, MaterialTheme.shapes.extraLarge).padding(20.dp)) {
        val picture = if (LocalDensity.current.fontScale > 1.4f) 0.dp else (maxWidth * .39f).coerceAtMost(170.dp)
        val progress = reading.goalProgress
        val ring = progress != null && picture >= 96.dp
        if (ring) {
            val ink = reading.health?.tone?.inkFor(true) ?: accent
            val action = if (module == ShadowModule.Health) "查看运动详情" else "查看本周日程"
            val percentage = (progress * 100).roundToInt()
            Box(Modifier.size(picture).align(Alignment.CenterEnd).clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = action, onClick = openGoal).padding(4.dp),
                contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxSize(),
                    color = ink, trackColor = Color(0xFF393B44), strokeWidth = 9.dp, gapSize = 0.dp)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$percentage%", style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                        color = ink, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(14.sp, 22.sp),
                        maxLines = 1, modifier = Modifier.widthIn(max = picture - 38.dp))
                    if (LocalDensity.current.fontScale <= 1.15f) {
                        Text(if (module == ShadowModule.Health) "步数目标" else "已完成",
                            color = darkCaption, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        } else if (picture > 0.dp && progress == null) {
            ShadowPrint(module.ordinal, accent, Modifier.size(picture).align(Alignment.CenterEnd))
        }
        Column(Modifier.fillMaxWidth().padding(end = if (progress == null || ring) picture else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, color = if (reading.value.isEmpty()) darkText else darkCaption,
                style = if (reading.value.isEmpty()) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium)
            if (reading.value.isNotEmpty()) {
                val value = reading.displayValue()
                Text(buildAnnotatedString {
                    if (reading.unit.isNotBlank() && value.endsWith(" " + reading.unit)) {
                        append(reading.value)
                        withStyle(SpanStyle(fontSize = 16.sp, letterSpacing = 0.sp)) { append(" " + reading.unit) }
                    } else append(value)
                }, color = reading.health?.tone?.inkFor(true) ?: darkText, style = MaterialTheme.typography.displaySmall,
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(18.sp, 38.sp),
                    maxLines = if (value.length > 14) 2 else 1)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                reading.health?.let { HealthStatusTag(it) }
                if (reading.note.isNotEmpty()) Text(reading.note, Modifier.padding(vertical = 2.dp),
                    color = darkCaption, style = MaterialTheme.typography.bodySmall)
            }
            if (reading.cachedAt != null) Text("离线缓存", color = Color(0xFFFFCC44), style = MaterialTheme.typography.labelMedium)
            if (!ring && progress != null) {
                ShadowGoalBar(progress, reading.health?.tone?.inkFor(true) ?: accent, Modifier.padding(end = 16.dp),
                    track = Color(0xFF393B44))
            }
            Button(onClick = open, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black)) {
                Text(title, fontWeight = FontWeight.Bold)
            }
            if (reading.failed) TextButton(onClick = retry) { Text("重新读取", color = Color.White) }
        }
    }
}

@Composable private fun ModuleActions(title: String, functions: List<ModuleFeature>, launcher: ModuleLauncher,
    action: (@Composable () -> Unit)? = null) {
    ShadowCard(padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            action?.invoke()
        }
        Column {
            functions.forEachIndexed { index, feature ->
                if (index > 0) ShadowRowDivider()
                FeatureRow(launcher, feature)
            }
        }
    }
}

@Composable private fun ModuleMeals(app: ShadowApp, owner: ProductSession, day: LocalDate, resumed: Boolean,
    revision: Int, retry: () -> Unit, record: (String) -> Unit, open: (JournalMeal) -> Unit) {
    val pending = LocalModuleRequests.current
    val result by key(owner, day) {
        produceState<Result<LifeBrowseSnapshot<List<JournalMeal>>>?>(null, resumed, revision) {
            if (resumed) value = try { Result.success(pending.trackModuleRead { AndroidLifeJournalStore(app).meals(owner, day) }) }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { Result.failure(e) }
        }
    }
    ShadowCard(padding = 16.dp) {
        Text("今日餐食", style = MaterialTheme.typography.titleMedium)
        val meals = result?.getOrNull()
        when {
            result == null -> DataCaption("正在读取…")
            meals == null -> JournalError("餐食读取失败", retry)
            else -> {
                LifeOfflineLabel(meals.cachedAt)
                key(owner, day) {
                    MealIntakeOverview(meals.value, record.takeIf { meals.cachedAt == null }, open)
                }
            }
        }
    }
}
