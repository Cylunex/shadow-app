package com.shadow.app

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.life.*
import com.shadow.bot.EcosystemProject
import com.shadow.bot.ProjectDirectory
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

private data class Shortcut(val title: String, val mark: Mark, val open: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun OverviewHome(
    state: ScreenState, vm: BotViewModel, directory: ProjectDirectory?,
    life: EcosystemProject?, foliant: EcosystemProject?, unavailable: String,
) {
    val context = LocalContext.current
    val app = context.applicationContext as? ShadowApp
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val day by produceState(LocalDate.now(), resumed) {
        while (resumed) {
            val now = ZonedDateTime.now()
            value = now.toLocalDate()
            delay(Duration.between(now, value.plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(1))
        }
    }
    var retry by remember { mutableIntStateOf(0) }
    var recentRefresh by remember { mutableIntStateOf(0) }
    var pullPending by remember { mutableStateOf(false) }
    val ownerResult by activeOverviewOwner(app, resumed, retry)
    val overview = overviewReadings(app, ownerResult, day, resumed, retry)
    val readings = overview.values
    val owner = ownerResult?.result?.getOrNull()
    val launch = rememberLifeIntentLauncher(vm, state)
    val workspace = rememberLifeLauncher(vm, state)
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val prefs = remember(context) { context.getSharedPreferences("shadow_overview_layout", Context.MODE_PRIVATE) }
    var order by remember(prefs) { mutableStateOf(indicatorOrder(prefs.getString("order", null))) }
    val availableIndicators = if (owner == null) order.filter { it == Indicator.Portfolio } else order
    val hero = availableIndicators.first()
    fun openLife(route: (ProductSession) -> Intent) {
        if (owner == null) workspace(LifeWorkspacePage.Today) else launch(route(owner))
    }
    fun investments() {
        if (FoliantClient.configured || foliant == null) vm.navigate(Destination.Investments)
        else vm.navigate(Destination.Project(foliant.id))
    }
    val money = Shortcut("消费", Mark.Money) { openLife { LifeFinanceActivity.intent(context, it) } }
    val health = Shortcut("健康", Mark.Health) { openLife { LifeHealthInsightsActivity.intent(context, it, "activity", day) } }
    val portfolio = Shortcut("投资", Mark.Investment, ::investments)
    val quickActions = listOf(
        Shortcut("记收支", Mark.Money) { openLife { LifeMoneyEntryActivity.intent(context, it, day) } },
        Shortcut("记一餐", Mark.Meal) { openLife { LifeMealItemsActivity.intent(context, it.accountId, it.subjectId, it.generation, day) } },
        Shortcut("记体重", Mark.Health) { openLife { LifeDailyEntryActivity.weightIntent(context, it, day) } },
        Shortcut("记笔记", Mark.Library, vm::newLocalNote),
    )
    fun openCard(kind: Indicator) = when (kind) {
        Indicator.Steps -> health.open()
        Indicator.Spending -> openLife { LifeCollectionsActivity.ledgerIntent(context, it, LedgerFilter(java.time.YearMonth.from(day), day = day)) }
        Indicator.Portfolio -> investments()
    }
    val all = listOf(money, health, portfolio,
        Shortcut("生活首页", Mark.Life) { workspace(LifeWorkspacePage.Today) },
        Shortcut("饮食", Mark.Meal) { workspace(LifeWorkspacePage.Meals) },
        Shortcut("训练", Mark.Health) { openLife { LifeTrainingActivity.intent(context, it, date = day) } },
        Shortcut("出行", Mark.Travel) { openLife { LifeTravelActivity.intent(context, it) } },
        Shortcut("快记", Mark.Quick) { sheet = "quick" },
        Shortcut("资料库", Mark.Library) { vm.navigate(Destination.Library) },
        Shortcut("体重趋势", Mark.Health) { workspace(LifeWorkspacePage.Weight) },
        Shortcut("生活功能目录", Mark.More) { openLife { LifeFeatureDirectoryActivity.intent(context, it, day) } })
    val largeType = LocalDensity.current.fontScale > 1.3f
    val secondary = availableIndicators.filterNot { it == hero }
    val showLifeRecords = owner != null || life?.preview != null
    val showInvestmentRecords = FoliantClient.configured || foliant?.preview != null
    val overviewItems: LazyListScope.() -> Unit = {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("今日概览", style = MaterialTheme.typography.headlineLarge)
                    DataCaption(day.format(DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)))
                }
                IconButton(onClick = { vm.navigate(Destination.OverviewSearch) }) { Icon(Icons.Outlined.Search, "搜索记录或事项") }
                IconButton(onClick = { sheet = "quick" }) {
                    Icon(Icons.Outlined.Add, "快速新增", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (ownerResult != null && owner == null) item(key = "life-connection") {
            if (ownerResult?.result?.isFailure == true) JournalError("暂时无法读取生活账号。") { retry++ }
            else ShadowCard(padding = 14.dp) {
                ShadowRow(Mark.Life, "连接生活账号", "查看饮食、健康和日常收支", open = { workspace(LifeWorkspacePage.Today) })
            }
        }
        item(key = "lead") { IndicatorCard(hero, readings[hero], true, { retry++ }) { openCard(hero) } }
        item(key = "services") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("常用", style = MaterialTheme.typography.titleLarge)
                ShortcutGrid(listOf(money, health, portfolio, Shortcut("全部", Mark.More) { sheet = "services" }))
            }
        }
        if (!state.connecting && (state.bot.offline || ownerResult != null && owner == null)) item(key = "local-tools") {
            ShadowCard(padding = 14.dp) {
                DataCaption("本机可用")
                ShadowRow(Mark.Library, "本地笔记与资料库", "断网也能查看和编辑", titleMaxLines = 2,
                    open = { vm.navigate(Destination.Library) })
            }
        }
        if (app != null && owner != null) item(key = "scale") {
            InlineScaleCard(app, DeviceOwner(owner.accountId, owner.generation, owner.subjectId))
        }
        if (owner != null) item(key = "cards") { SectionTitle("我的卡片", "编辑") { sheet = "cards" } }
        secondary.chunked(2).forEach { pair ->
            item(key = pair.joinToString { it.name }) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (pair.size == 2 && maxWidth >= 320.dp && !largeType) {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { kind ->
                                IndicatorTile(kind, readings[kind], Modifier.weight(1f).fillMaxHeight(), { retry++ }) { openCard(kind) }
                            }
                        }
                    } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { kind -> IndicatorCard(kind, readings[kind], false, { retry++ }) { openCard(kind) } }
                    }
                }
            }
        }
        if (showLifeRecords || showInvestmentRecords) item(key = "recent") {
            ShadowCard {
                Text("最近记录", style = MaterialTheme.typography.titleLarge)
                if (showLifeRecords) {
                    DataCaption("生活")
                    LocalLifeOverview("", vm, state, day, refresh = false, revision = recentRefresh) {
                        if (life?.preview != null) RecentProjectRecord(directory, life, vm, recentRefresh)
                    }
                }
                if (showInvestmentRecords) {
                    if (showLifeRecords) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DataCaption("投资")
                    if (FoliantClient.configured) InvestmentOverview("", vm, refresh = false, revision = recentRefresh)
                    else if (foliant?.preview != null) {
                        ShadowRow(Mark.Investment, foliant.preview.orEmpty(), "来自助手连接", open = ::investments)
                        RecentProjectRecord(directory, foliant, vm, recentRefresh)
                    }
                }
            }
        }
    }
    val refreshing = resumed && pullPending && overview.refreshing
    LaunchedEffect(pullPending, overview.refreshing) {
        if (!overview.refreshing) pullPending = false
    }
    ShadowRefresh(refreshing, {
        vm.refresh()
        vm.invalidateRecentRecords()
        pullPending = true
        recentRefresh++
        retry++
    }, "刷新最近记录", Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = overviewItems)
    }
    if (sheet != null) ModalBottomSheet(sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), onDismissRequest = { sheet = null }, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (sheet == "quick") {
                SectionTitle("快速新增", "关闭") { sheet = null }
                ShortcutGrid(quickActions.map { action -> action.copy(open = { sheet = null; action.open() }) })
            } else if (sheet == "services") {
                Text("全部入口", style = MaterialTheme.typography.headlineMedium)
                ShortcutGrid(all.map { entry -> entry.copy(open = { sheet = null; entry.open() }) })
                if (life != null) ShadowRow(Mark.Life, "项目记录与对话", "Life", open = { sheet = null; vm.navigate(Destination.Project(life.id)) })
                if (!FoliantClient.configured && foliant == null) DataCaption(if (directory == null) unavailable else "当前连接未开放投资记录。")
            } else {
                SectionTitle("卡片顺序", "完成") { sheet = null }
                DataCaption("排序首项显示在页首。")
                order.forEachIndexed { index, kind ->
                    if (index > 0) ShadowRowDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { ShadowRow(kind.mark, kind.label) }
                        fun move(to: Int) {
                            order = order.toMutableList().apply { add(to, removeAt(index)) }
                            prefs.edit { putString("order", order.joinToString(",") { it.name }) }
                        }
                        IconButton(onClick = { move(index - 1) }, enabled = index > 0) {
                            Icon(Icons.Outlined.KeyboardArrowUp, "上移" + kind.label)
                        }
                        IconButton(onClick = { move(index + 1) }, enabled = index < order.lastIndex) {
                            Icon(Icons.Outlined.KeyboardArrowDown, "下移" + kind.label)
                        }
                    }
                }
                if (owner != null) {
                    HorizontalDivider()
                    ShadowRow(Mark.Life, "生活首页布局", "管理生活页面的内容与顺序", open = {
                        sheet = null
                        launch(LifeWorkspaceActivity.homeLayoutIntent(context, owner))
                    })
                }
            }
        }
    }
}

@Composable private fun ShortcutGrid(entries: List<Shortcut>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 295.dp && LocalDensity.current.fontScale > 1.3f) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            entries.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { entry ->
                        Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = entry.open).padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MarkTile(entry.mark, 50.dp)
                            Text(entry.title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable private fun SectionTitle(title: String, action: String, open: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = open) { Text(action) }
    }
}

private fun Reading.displayValue() = when {
    value.isEmpty() -> ""
    unit == "CNY" || unit == "元" -> yuanText(value)
    else -> listOf(value, unit).filter(String::isNotBlank).joinToString(" ")
}

private fun Reading.tileNote(kind: Indicator): String =
    if (kind == Indicator.Portfolio && value.isBlank() && !failed) {
        "${note.ifBlank { "暂无估值" }} · 打开投资"
    } else note

@Composable private fun IndicatorTile(kind: Indicator, reading: Reading?, modifier: Modifier, retry: () -> Unit, open: () -> Unit) {
    ShadowCard(modifier, onClick = open, padding = 0.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MarkIcon(kind.mark, Modifier.size(17.dp))
                Text(reading?.label ?: kind.label, style = MaterialTheme.typography.labelLarge)
            }
            if (reading == null) ReadingSkeleton() else {
                if (reading.value.isNotBlank()) Text(reading.displayValue(), color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum", letterSpacing = (-.6).sp),
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(15.sp, 24.sp), maxLines = 1)
                val note = reading.tileNote(kind)
                if (note.isNotBlank()) DataCaption(note)
                if (reading.failed) TextButton(onClick = retry) { Text("重试") }
                LifeOfflineLabel(reading.cachedAt)
            }
        }
    }
}

@Composable internal fun IndicatorCard(kind: Indicator, reading: Reading?, lead: Boolean, retry: () -> Unit, open: () -> Unit) {
    val ink = kind.mark.ink
    val colors = MaterialTheme.colorScheme
    if (!lead) {
        ShadowCard(onClick = open, padding = 14.dp) {
            ShadowRow(kind.mark, reading?.label ?: kind.label, reading?.tileNote(kind).orEmpty(), reading?.displayValue().orEmpty())
            if (reading == null) ReadingSkeleton()
            if (reading?.failed == true) TextButton(onClick = retry) { Text("重试") }
            LifeOfflineLabel(reading?.cachedAt)
        }
        return
    }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    ShadowCard(onClick = {
        if (kind == Indicator.Steps && reading?.goalProgress != null) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
        }
        open()
    }, padding = 0.dp, highlight = kind.mark.takeUnless { reading?.value.isNullOrBlank() }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MarkIcon(kind.mark, Modifier.size(18.dp))
                    Text(reading?.label ?: kind.label, style = MaterialTheme.typography.labelLarge, color = ink)
                }
                if (reading == null) ReadingSkeleton()
                else if (reading.value.isNotBlank()) {
                    AnimatedContent(reading.displayValue(), transitionSpec = {
                        (slideInVertically(tween(150)) { it / 4 } + fadeIn(tween(150))) togetherWith
                            (slideOutVertically(tween(150)) { -it / 4 } + fadeOut(tween(150)))
                    }, label = "概览读数") { display ->
                        val amount = display.substringBefore(' ')
                        Text(buildAnnotatedString {
                            append(amountWithFraction(amount))
                            if (' ' in display) withStyle(SpanStyle(fontSize = 14.sp, color = colors.onSurfaceVariant)) {
                                append(" " + display.substringAfter(' '))
                            }
                        }, color = colors.onSurface, style = MaterialTheme.typography.displaySmall,
                            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(17.sp, 38.sp),
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
                if (!reading?.note.isNullOrBlank()) DataCaption(reading!!.note)
                if (reading != null && reading.value.isEmpty() && !reading.failed) Text(when (kind) {
                    Indicator.Portfolio -> "打开投资"
                    else -> "打开生活"
                }, style = MaterialTheme.typography.labelLarge, color = ink)
                if (reading?.failed == true) TextButton(onClick = retry) { Text("重试") }
                LifeOfflineLabel(reading?.cachedAt)
            }
            val progress = reading?.goalProgress
            if (progress != null) Box(contentAlignment = Alignment.Center) {
                val animated by androidx.compose.animation.core.animateFloatAsState(progress, tween(240), label = "目标进度")
                val progressInk = if (progress >= 1f) colors.tertiary else ink
                CircularProgressIndicator(progress = { animated }, modifier = Modifier.size(with(LocalDensity.current) { 58.sp.toDp() }.coerceIn(68.dp, 104.dp)),
                    color = progressInk, trackColor = kind.mark.wash, strokeWidth = 7.dp, strokeCap = StrokeCap.Round)
                Text("${(progress * 100).roundToInt()}%", color = progressInk, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
            } else Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = ink)
        }
    }
}

@Composable internal fun ReadingSkeleton() {
    val transition = rememberInfiniteTransition(label = "读取占位")
    val opacity by transition.animateFloat(.62f, 1f,
        infiniteRepeatable(tween(950), RepeatMode.Reverse), label = "占位透明度")
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "正在读取" }.padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.fillMaxWidth(.48f).height(15.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = opacity), CircleShape))
        Spacer(Modifier.fillMaxWidth(.31f).height(9.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = opacity), CircleShape))
    }
}
