package com.shadow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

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
    val day by produceState(LocalDate.now(), resumed) {
        while (resumed) {
            val now = ZonedDateTime.now()
            value = now.toLocalDate()
            delay(Duration.between(now, value.plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(1))
        }
    }
    val layout = moduleLayouts.getValue(module)
    val pages = rememberSaveableStateHolder()
    var active by rememberSaveable(module) { mutableIntStateOf(0) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp).heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.navigate(Destination.Ecosystem) }) { Icon(Icons.Outlined.Home, "返回概览") }
            Text(module.title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            if (module != ShadowModule.Assistant && LocalDensity.current.fontScale <= 1.35f) {
                IconButton(onClick = { vm.enterAssistant() }) { MarkIcon(Mark.Assistant, Modifier.size(24.dp).semantics { contentDescription = "打开助手" }) }
            }
            IconButton(onClick = search) { Icon(Icons.Outlined.Search, "搜索功能和记录") }
            Button(onClick = launcher.pick, shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.onSurface, contentColor = colors.surface)) {
                MarkIcon(Mark.More, Modifier.size(18.dp), LocalContentColor.current)
                Spacer(Modifier.width(6.dp))
                Text("模块")
            }
        }
        Box(Modifier.weight(1f)) {
            pages.SaveableStateProvider(active) {
                ModulePage(module, layout, active, launcher, state, vm, app, day, resumed)
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surface, windowInsets = WindowInsets(0)) {
            layout.tabs.forEachIndexed { i, tab ->
                NavigationBarItem(selected = active == i, onClick = { active = i },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = module.mark.accent,
                        selectedTextColor = module.mark.ink, unselectedTextColor = colors.onSurfaceVariant),
                    icon = { MarkIcon(tab.mark, Modifier.size(22.dp), if (i == active) module.mark.onAccent else colors.onSurfaceVariant) },
                    label = { Text(tab.title) })
            }
        }
    }
}

@Composable private fun ModulePage(module: ShadowModule, layout: ModuleLayout, active: Int,
    launcher: ModuleLauncher, state: ScreenState, vm: BotViewModel, app: ShadowApp?, day: LocalDate, resumed: Boolean) {
    val context = LocalContext.current
    val launch = rememberLifeIntentLauncher(vm, state)
    val shown = sections(module, active)
    val top = active == 0
    val tab = layout.tabs[active]
    var retry by remember { mutableIntStateOf(0) }
    val checked by activeOverviewOwner(app, resumed, retry)
    val owner = checked?.result?.getOrNull()
    val cards = remember(day, owner, shown, retry) { mutableStateMapOf<HomeSection, HomeCard>() }
    LaunchedEffect(app, owner, resumed, day, retry, active, checked?.revision) {
        if (app != null && owner != null && resumed && checked?.revision == retry && shown.isNotEmpty()) {
            val expanded = shown.filter { it == HomeSection.Money || it == HomeSection.Library ||
                module == ShadowModule.Health && active == 1 }.toSet()
            loadHomeCards(app, owner, day, shown.toSet(), expanded) { cards.putAll(it) }
        }
    }
    val indicator = when (module) {
        ShadowModule.Investment -> Indicator.Portfolio
        ShadowModule.Daily -> Indicator.Week
        else -> null
    }
    val summary = if (top && indicator != null)
        overviewReadings(app, checked, day, resumed, retry, setOf(indicator)).values[indicator] else null
    val notes by produceState<Result<List<PersonalNote>>?>(null, module, top, resumed, retry) {
        if (module == ShadowModule.Library && top && resumed)
            value = withContext(Dispatchers.IO) { runCatching { PersonalLibraryStore(SecureStateStore(context)).notes() } }
    }
    val connected = state.bot.connected && !state.bot.offline && !state.bot.needsLogin && !state.connecting && state.bot.syncIssue == null
    val roles = if (connected) state.bot.roles.filterNot { it.archived } else emptyList()
    val functions = tab.keys.mapNotNull(launcher.features::get)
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
                val missing = if (checked != null && owner == null && shown.isNotEmpty()) "连接生活账号后查看" else "正在读取…"
                ModuleHero(module, label, reading ?: Reading(note = missing), launcher.features.getValue(layout.primary).shortTitle,
                    open = { launcher.open(layout.primary) }, retry = { retry++ })
            }
            item("shortcuts") {
                ShortcutGrid(launcher.shortcuts(layout.shortcuts, compact = true))
            }
        }
        if (!top) item("features") { ModuleActions(tab.title, functions, launcher) }
        if (shown.isNotEmpty() && checked != null && owner == null) item("account") {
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
        if (module == ShadowModule.Assistant && top && connected && roles.isNotEmpty() && "workBrowse" in state.bot.capabilities)
            item("works") {
                ShadowCard {
                    Text("助手事项", style = MaterialTheme.typography.titleMedium)
                    AssistantOverview("", vm, roles.map { it.id }, state)
                }
            }
        if (module == ShadowModule.Investment && (top || active == 3) && FoliantClient.configured) item("trades") {
            ShadowCard {
                Text("最近成交", style = MaterialTheme.typography.titleMedium)
                InvestmentOverview("", vm, refresh = false, revision = retry, module = module)
            }
        }
        if (app != null && owner != null) {
            if (module == ShadowModule.Food && top) item("meals") {
                ModuleMeals(app, owner, day, resumed, retry, { retry++ }) { meal ->
                    launch(LifeWorkspaceActivity.mealIntent(context, day, meal.id, owner))
                }
            }
            for (section in shown) item(section.name) {
                HomeDomainCard(HomeTile(section, true), cards[section], open = { record ->
                    if (record == null) launcher.open(domainLinks.getValue(section))
                    else if (record.domain == "library" && record.kind == "library_item")
                        launch(LifeReferenceActivity.forAccount(context, record.id, owner.accountId, owner.subjectId))
                    else launch(LifeDayDetailActivity.intent(context, owner, record))
                }, retry = { retry++ })
            }
        }
        if (top) item("features") { ModuleActions(module.title + "功能", functions, launcher) }
    }
}

@Composable private fun ModuleHero(module: ShadowModule, label: String, reading: Reading, title: String,
    open: () -> Unit, retry: () -> Unit) {
    val accent = shadowAccent(module.ordinal)
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color.Black, MaterialTheme.shapes.extraLarge).padding(20.dp)) {
        val picture = if (LocalDensity.current.fontScale > 1.4f) 0.dp else (maxWidth * .39f).coerceAtMost(170.dp)
        if (picture > 0.dp) ShadowPrint(module.ordinal, Modifier.size(picture).align(Alignment.CenterEnd))
        Column(Modifier.fillMaxWidth().padding(end = picture), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, color = Color.White, style = MaterialTheme.typography.titleSmall)
            if (reading.value.isNotEmpty()) {
                val value = listOf(reading.value, reading.unit).filter(String::isNotBlank).joinToString(" ")
                val size = when { value.length > 11 -> 21; value.length > 7 -> 26; else -> 34 }
                Text(value, color = reading.health?.tone?.inkFor(true) ?: Color.White, fontWeight = FontWeight.Bold,
                    fontSize = size.sp, lineHeight = (size + 5).sp)
            }
            reading.health?.let { HealthStatusTag(it) }
            if (reading.note.isNotEmpty()) Text(reading.note, color = Color(0xFFE6E6E6), style = MaterialTheme.typography.bodySmall)
            if (reading.cachedAt != null) Text("离线缓存", color = Color(0xFFFFCC44), style = MaterialTheme.typography.labelMedium)
            reading.goalProgress?.let { progress ->
                LinearProgressIndicator(progress = { progress }, color = reading.health?.tone?.inkFor(true) ?: accent,
                    trackColor = Color(0xFF393939), modifier = Modifier.fillMaxWidth().padding(end = 16.dp))
            }
            Button(onClick = open, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black)) {
                Text(title, fontWeight = FontWeight.Bold)
            }
            if (reading.failed) TextButton(onClick = retry) { Text("重新读取", color = Color.White) }
        }
    }
}

@Composable private fun ModuleActions(title: String, functions: List<ModuleFeature>, launcher: ModuleLauncher) {
    ShadowCard(padding = 16.dp) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Column {
            functions.forEachIndexed { index, feature ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FeatureRow(launcher, feature)
            }
        }
    }
}

@Composable private fun ModuleMeals(app: ShadowApp, owner: ProductSession, day: LocalDate, resumed: Boolean,
    revision: Int, retry: () -> Unit, open: (JournalMeal) -> Unit) {
    val result by key(owner, day) {
        produceState<Result<LifeBrowseSnapshot<List<JournalMeal>>>?>(null, resumed, revision) {
            if (resumed) value = try { Result.success(AndroidLifeJournalStore(app).meals(owner, day)) }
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
                if (meals.value.isEmpty()) DataCaption("今天还没有记录餐食")
                for (meal in meals.value) ShadowRow(Mark.Meal, mealLabels[meal.mealType] ?: "餐食",
                    meal.foods.take(4).joinToString("、") { it.name }, mealEnergy(meal.foods)?.first.orEmpty(),
                    open = { open(meal) })
            }
        }
    }
}
