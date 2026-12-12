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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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

internal data class Shortcut(val title: String, val mark: Mark, val open: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun OverviewHome(
    state: ScreenState, vm: BotViewModel, directory: ProjectDirectory?,
    life: EcosystemProject?, foliant: EcosystemProject?, startSearch: () -> Unit, launcher: ModuleLauncher,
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
    val owner = ownerResult?.result?.getOrNull()
    val launch = rememberLifeIntentLauncher(vm, state)
    val workspace = rememberLifeLauncher(vm, state)
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val prefs = remember(context) { context.getSharedPreferences("shadow_overview_layout", Context.MODE_PRIVATE) }
    var order by remember(prefs) {
        mutableStateOf(indicatorOrder(prefs.getString("visible", null), prefs.getString("order", null)))
    }
    val availableIndicators = if (owner == null) order.filter { it == Indicator.Portfolio } else order
    val overview = overviewReadings(app, ownerResult, day, resumed, retry, availableIndicators.toSet())
    val readings = overview.values
    fun openLife(route: (ProductSession) -> Intent) {
        if (owner == null) workspace(LifeWorkspacePage.Today) else launch(route(owner))
    }
    fun investments() {
        if (FoliantClient.configured || foliant == null) vm.navigate(Destination.Investments)
        else vm.navigate(Destination.Project(foliant.id))
    }
    val shortcuts = launcher.shortcuts(launcher.pins)
    val quickActions = launcher.shortcuts(quickKeys)
    fun openCard(kind: Indicator) = when (kind) {
        Indicator.Scale -> openLife { DeviceSettingsActivity.measurementIntent(context, it, startScan = false) }
        Indicator.Steps -> openLife { LifeHealthInsightsActivity.intent(context, it, "activity", day) }
        Indicator.Spending -> openLife { LifeCollectionsActivity.ledgerIntent(context, it, LedgerFilter(java.time.YearMonth.from(day), day = day)) }
        Indicator.Portfolio -> investments()
        Indicator.Meals -> workspace(LifeWorkspacePage.Meals)
        Indicator.Sleep -> openLife { LifeHealthInsightsActivity.intent(context, it, "sleep", day) }
        Indicator.Week -> openLife { LifeReviewActivity.intent(context, it, LifeReviewSection.Weekly, date = day) }
    }
    val largeType = LocalDensity.current.fontScale > 1.3f
    val showLifeRecords = owner != null || life?.preview != null
    val showInvestmentRecords = FoliantClient.configured || foliant?.preview != null
    val overviewItems: LazyListScope.() -> Unit = {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("今日概览", style = MaterialTheme.typography.headlineLarge)
                    DataCaption(day.format(DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)))
                }
                IconButton(onClick = startSearch) { Icon(Icons.Outlined.Search, "搜索记录或事项") }
                Button(onClick = launcher.pick, shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface,
                        contentColor = MaterialTheme.colorScheme.surface)) {
                    MarkIcon(Mark.More, Modifier.size(18.dp), LocalContentColor.current)
                    Spacer(Modifier.width(6.dp))
                    Text("模块")
                }
            }
        }
        if (ownerResult != null && owner == null) item(key = "life-connection") {
            if (ownerResult?.result?.isFailure == true) JournalError("暂时无法读取生活账号。") { retry++ }
            else ShadowCard(padding = 14.dp) {
                ShadowRow(Mark.Life, "连接生活账号", "查看饮食、健康和日常收支", open = { workspace(LifeWorkspacePage.Today) })
            }
        }
        for (row in indicatorRows(availableIndicators)) {
            item(key = row.joinToString("-") { it.name }) {
                if (row.singleOrNull() == Indicator.Scale) {
                    if (app != null && owner != null) InlineScaleCard(app,
                        DeviceOwner(owner.accountId, owner.generation, owner.subjectId), featured = true)
                } else BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (row.size == 2 && maxWidth >= 280.dp && !largeType) {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { kind ->
                                IndicatorTile(kind, readings[kind], Modifier.weight(1f).fillMaxHeight(), { retry++ }) { openCard(kind) }
                            }
                        }
                    } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { kind ->
                            IndicatorTile(kind, readings[kind], Modifier, { retry++ }, wide = true) { openCard(kind) }
                        }
                    }
                }
            }
        }
        if (!state.connecting && (state.bot.offline || ownerResult != null && owner == null)) item(key = "local-tools") {
            ShadowCard(padding = 14.dp) {
                DataCaption("本机可用")
                ShadowRow(Mark.Library, "本地笔记与资料库", "断网也能查看和编辑", titleMaxLines = 2,
                    open = { vm.navigate(Destination.Library) })
            }
        }
        item(key = "services") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("快捷操作", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { sheet = "quick" }) {
                        Icon(Icons.Outlined.Add, "快速新增", Modifier.size(18.dp))
                        Text("快记")
                    }
                    TextButton(onClick = { sheet = "cards" }) { Text("编辑首页") }
                }
                if (shortcuts.isEmpty()) OutlinedButton(onClick = startSearch) { Text("查找并固定常用功能") }
                else ShortcutGrid(shortcuts)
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
            } else {
                SectionTitle("首页卡片", "完成") { sheet = null }
                fun update(next: List<Indicator>) {
                    order = next
                    prefs.edit { putString("visible", next.joinToString(",") { it.name }) }
                }
                order.forEachIndexed { index, kind ->
                    if (index > 0) ShadowRowDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MarkIcon(kind.mark, Modifier.size(20.dp))
                        Text(kind.label, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
                        fun move(to: Int) = update(order.toMutableList().apply { add(to, removeAt(index)) })
                        IconButton(onClick = { move(index - 1) }, enabled = index > 0) {
                            Icon(Icons.Outlined.KeyboardArrowUp, "上移" + kind.label)
                        }
                        IconButton(onClick = { move(index + 1) }, enabled = index < order.lastIndex) {
                            Icon(Icons.Outlined.KeyboardArrowDown, "下移" + kind.label)
                        }
                        IconButton(onClick = { update(order - kind) }) {
                            Icon(Icons.Outlined.Close, "隐藏" + kind.label)
                        }
                    }
                }
                val hidden = Indicator.entries - order.toSet()
                if (hidden.isNotEmpty()) {
                    Text("更多卡片", style = MaterialTheme.typography.titleMedium)
                    hidden.forEach { kind ->
                        Row(Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button,
                            onClickLabel = "添加" + kind.label, onClick = { update(order + kind) }).heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            MarkIcon(kind.mark, Modifier.size(20.dp))
                            Text(kind.label, Modifier.weight(1f).padding(start = 10.dp))
                            Icon(Icons.Outlined.Add, "添加" + kind.label, Modifier.padding(horizontal = 12.dp),
                                tint = MaterialTheme.colorScheme.primary)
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

@Composable internal fun ShortcutGrid(entries: List<Shortcut>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = when {
            LocalDensity.current.fontScale > 1.5f || maxWidth < 260.dp -> 2
            LocalDensity.current.fontScale > 1.2f -> 3
            else -> 4
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            entries.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { entry ->
                        Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = entry.open).padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(46.dp).background(entry.mark.accent, MaterialTheme.shapes.medium),
                                contentAlignment = Alignment.Center) {
                                MarkIcon(entry.mark, Modifier.size(24.dp), entry.mark.onAccent)
                            }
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

@Composable private fun IndicatorTile(
    kind: Indicator, reading: Reading?, modifier: Modifier, retry: () -> Unit, wide: Boolean = false, open: () -> Unit,
) {
    val ink = reading?.health?.ink ?: kind.mark.ink
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    ShadowCard(modifier, padding = 0.dp, onClick = {
        if (kind == Indicator.Steps && reading?.goalProgress != null) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
        }
        open()
    }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MarkIcon(kind.mark, Modifier.size(18.dp), ink)
                Text(reading?.label ?: kind.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (wide) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (reading == null) ReadingSkeleton() else {
                if (reading.value.isNotBlank()) {
                    AnimatedContent(reading.displayValue(), transitionSpec = {
                        (slideInVertically(tween(150)) { it / 4 } + fadeIn(tween(150))) togetherWith
                            (slideOutVertically(tween(150)) { -it / 4 } + fadeOut(tween(150)))
                    }, label = "概览读数") { display ->
                        Text(buildAnnotatedString {
                            if (reading.unit.isNotBlank() && display.endsWith(" " + reading.unit)) {
                                append(display.removeSuffix(" " + reading.unit))
                                withStyle(SpanStyle(fontSize = 14.sp)) { append(" " + reading.unit) }
                            } else append(display)
                        }, color = ink, style = MaterialTheme.typography.headlineMedium.copy(
                            fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold, letterSpacing = (-.6).sp),
                            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(15.sp, 27.sp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                reading.goalProgress?.let { progress ->
                    val animated by androidx.compose.animation.core.animateFloatAsState(progress, tween(240), label = "目标进度")
                    LinearProgressIndicator(progress = { animated }, modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = reading.health?.accent ?: kind.mark.accent, trackColor = kind.mark.wash)
                }
                if (reading.health != null || reading.goalProgress != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        reading.health?.let {
                            Text(it.label, Modifier.weight(1f), color = ink, style = MaterialTheme.typography.labelMedium)
                        }
                        reading.goalProgress?.let {
                            Text("${(it * 100).roundToInt()}%", color = ink, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                val note = reading.tileNote(kind)
                if (note.isNotBlank()) DataCaption(note)
                if (reading.failed) TextButton(onClick = retry) { Text("重试") }
                LifeOfflineLabel(reading.cachedAt)
            }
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
