package com.shadow.app

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.automirrored.outlined.Send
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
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
    val ownerResult by activeOverviewOwner(app, resumed, retry)
    val sourceReadings = overviewReadings(app, ownerResult, day, resumed, retry)
    val assistants = state.bot.roles.filterNot { it.archived }
    val assistantReady = state.bot.connected && !state.bot.needsLogin && !state.bot.offline &&
        state.bot.syncIssue == null && !state.connecting
    val progress = if (assistantReady && "inbox" in state.bot.capabilities && assistants.isNotEmpty())
        Reading(assistants.sumOf { it.activeWorks }.toBigDecimal().investmentText(), "项", "Losna")
    else Reading(note = if (assistantReady) "打开助手查看事项" else "连接助手后可查看")
    val readings = sourceReadings + (Indicator.Workload to progress)
    val owner = ownerResult?.getOrNull()
    val launch = rememberLifeIntentLauncher(vm, state)
    val workspace = rememberLifeLauncher(vm, state)
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val prefs = remember(context) { context.getSharedPreferences("shadow_overview_layout", Context.MODE_PRIVATE) }
    var order by remember(prefs) { mutableStateOf(indicatorOrder(prefs.getString("order", null))) }
    val hero = order.firstOrNull { readings[it]?.value?.isNotEmpty() == true } ?: order.first()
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
    fun openCard(kind: Indicator) = when (kind) {
        Indicator.Steps -> health.open()
        Indicator.Spending -> money.open()
        Indicator.Portfolio -> investments()
        Indicator.Workload -> vm.enterAssistant()
    }
    val all = listOf(money, health, portfolio,
        Shortcut("生活首页", Mark.Life) { workspace(LifeWorkspacePage.Today) },
        Shortcut("饮食", Mark.Meal) { workspace(LifeWorkspacePage.Meals) },
        Shortcut("训练", Mark.Health) { openLife { LifeTrainingActivity.intent(context, it, date = day) } },
        Shortcut("出行", Mark.Travel) { openLife { LifeTravelActivity.intent(context, it) } },
        Shortcut("快记", Mark.Quick) { workspace(LifeWorkspacePage.QuickRecord) },
        Shortcut("体重趋势", Mark.Health) { workspace(LifeWorkspacePage.Weight) },
        Shortcut("生活功能目录", Mark.More) { openLife { LifeFeatureDirectoryActivity.intent(context, it, day) } })
    val largeType = LocalDensity.current.fontScale > 1.3f
    val secondary = order.filterNot { it == hero }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("今日概览", style = MaterialTheme.typography.headlineLarge)
                    DataCaption(day.format(DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)))
                }
                IconButton(onClick = { vm.navigate(Destination.OverviewSearch) }) { Icon(Icons.Outlined.Search, "搜索记录或事项") }
                IconButton(onClick = { vm.navigate(Destination.Profile) }, modifier = Modifier.semantics { contentDescription = "打开我的" }) {
                    Box {
                        BotAvatar(state.loginName ?: "我", state.loginName.orEmpty(), 36.dp)
                        if (state.bot.needsLogin || state.bot.offline || state.bot.syncIssue != null)
                            Spacer(Modifier.align(Alignment.BottomEnd).size(11.dp).background(Mark.Quick.ink, CircleShape)
                                .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                                .semantics { stateDescription = if (state.bot.needsLogin) "需要重新连接" else "连接中断" })
                    }
                }
            }
        }
        item(key = "lead") { IndicatorCard(hero, readings[hero], true, { retry++ }) { openCard(hero) } }
        item(key = "scale") {
            OverviewScaleCard(app, ownerResult, retry = { retry++ }, connect = { workspace(LifeWorkspacePage.Today) })
        }
        item(key = "services") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("常用", style = MaterialTheme.typography.titleLarge)
                ShortcutGrid(listOf(money, health, portfolio, Shortcut("全部", Mark.More) { sheet = "services" }))
            }
        }
        item(key = "assistant") { LosnaTheme { HomeAssistant(state, vm) } }
        item(key = "cards") { SectionTitle("我的卡片", "编辑") { sheet = "cards" } }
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
        item(key = "recent") {
            ShadowCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("最近记录", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { recentRefresh++ }) { Icon(Icons.Outlined.Refresh, "刷新最近记录") }
                }
                key(recentRefresh) {
                    DataCaption("生活")
                    LocalLifeOverview("", vm, state, day, refresh = false) {
                        if (life?.preview != null) RecentProjectRecord(directory, life, vm)
                        else DataCaption("连接生活账号后可查看记录")
                    }
                    if (FoliantClient.configured) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        DataCaption("投资")
                        InvestmentOverview("", vm, refresh = false)
                    }
                }
            }
        }
        if (!FoliantClient.configured && foliant?.preview != null) item(key = "gateway-trades") {
            ShadowCard { ShadowRow(Mark.Investment, foliant.preview.orEmpty(), "来自助手连接", open = ::investments)
                RecentProjectRecord(directory, foliant, vm) }
        }
    }
    if (sheet != null) ModalBottomSheet(sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), onDismissRequest = { sheet = null }, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (sheet == "services") {
                Text("全部入口", style = MaterialTheme.typography.headlineMedium)
                ShortcutGrid(all.map { entry -> entry.copy(open = { sheet = null; entry.open() }) })
                if (life != null) ShadowRow(Mark.Life, "项目记录与对话", "Life", open = { sheet = null; vm.navigate(Destination.Project(life.id)) })
                if (!FoliantClient.configured && foliant == null) DataCaption(if (directory == null) unavailable else "当前连接未开放投资记录。")
            } else {
                SectionTitle("卡片顺序", "完成") { sheet = null }
                DataCaption("有读数的卡片按此顺序优先展示在页首。")
                order.forEachIndexed { index, kind ->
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
            }
        }
    }
}

@Composable private fun OverviewScaleCard(
    app: ShadowApp?, account: Result<ProductSession?>?, retry: () -> Unit, connect: () -> Unit,
) {
    val owner = account?.getOrNull()
    when {
        account == null -> ScaleCardRow("正在读取生活账号…")
        account.isFailure -> ScaleCardRow("生活账号暂时无法读取", "重试", retry)
        owner == null || app == null -> ScaleCardRow("连接生活账号后称重", "连接", connect)
        else -> InlineScaleCard(app, DeviceOwner(owner.accountId, owner.generation, owner.subjectId))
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
    unit == "CNY" || unit == "元" -> "¥" + value
    else -> listOf(value, unit).filter(String::isNotBlank).joinToString(" ")
}

@Composable private fun IndicatorTile(kind: Indicator, reading: Reading?, modifier: Modifier, retry: () -> Unit, open: () -> Unit) {
    ShadowCard(modifier, onClick = open, padding = 0.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MarkIcon(kind.mark, Modifier.size(17.dp))
                Text(kind.label, style = MaterialTheme.typography.labelLarge)
            }
            if (reading == null) ReadingSkeleton() else {
                Text(reading.displayValue().ifBlank { "—" }, color = if (reading.value.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum", letterSpacing = (-.6).sp),
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(15.sp, 24.sp), maxLines = 1)
                if (reading.note.isNotBlank()) DataCaption(reading.note)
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
            ShadowRow(kind.mark, kind.label, reading?.note.orEmpty(), reading?.displayValue().orEmpty())
            if (reading == null) ReadingSkeleton()
            if (reading?.failed == true) TextButton(onClick = retry) { Text("重试") }
            LifeOfflineLabel(reading?.cachedAt)
        }
        return
    }
    Surface(onClick = open, shape = MaterialTheme.shapes.extraLarge, color = colors.surface,
        border = cardEdge()) {
        Row(Modifier.fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MarkIcon(kind.mark, Modifier.size(18.dp))
                    Text(kind.label, style = MaterialTheme.typography.labelLarge, color = ink)
                }
                if (reading == null) ReadingSkeleton()
                else if (reading.value.isNotBlank()) {
                    val display = reading.displayValue()
                    Text(buildAnnotatedString {
                        append(display.substringBefore(' '))
                        if (' ' in display) withStyle(SpanStyle(fontSize = 14.sp, color = colors.onSurfaceVariant)) {
                            append(" " + display.substringAfter(' '))
                        }
                    }, color = colors.onSurface, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 38.sp,
                        lineHeight = 44.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.6).sp, fontFeatureSettings = "tnum"))
                }
                if (!reading?.note.isNullOrBlank()) DataCaption(reading!!.note)
                if (reading != null && reading.value.isEmpty() && !reading.failed) Text(when (kind) {
                    Indicator.Portfolio -> "打开投资"
                    Indicator.Workload -> "打开助手"
                    else -> "打开生活"
                }, style = MaterialTheme.typography.labelLarge, color = ink)
                if (reading?.failed == true) TextButton(onClick = retry) { Text("重试") }
                LifeOfflineLabel(reading?.cachedAt)
            }
            val progress = reading?.goalProgress
            if (progress != null) Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(with(LocalDensity.current) { 58.sp.toDp() }.coerceIn(68.dp, 104.dp)),
                    color = ink, trackColor = kind.mark.wash, strokeWidth = 7.dp, strokeCap = StrokeCap.Round)
                Text("${(progress * 100).roundToInt()}%", color = ink, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
            } else Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = ink)
        }
    }
}

@Composable internal fun ReadingSkeleton() {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "正在读取" }.padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.fillMaxWidth(.48f).height(15.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape))
        Spacer(Modifier.fillMaxWidth(.31f).height(9.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape))
    }
}

@Composable private fun HomeAssistant(state: ScreenState, vm: BotViewModel) {
    val bot = state.bot
    val ready = bot.connected && !bot.needsLogin && !state.connecting && !bot.offline && bot.syncIssue == null
    val roles = bot.roles.filterNot { it.archived }
    val latest = roles.filter { it.preview.isNotBlank() }.maxByOrNull { it.lastMessageAt }
    val canAsk = ready && roles.isNotEmpty() && (!state.directGateway || "chat" in bot.capabilities)
    ShadowCard(padding = 12.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { vm.enterAssistant() }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MarkTile(Mark.Assistant, 36.dp)
                Column(Modifier.weight(1f)) {
                    Text("Losna", style = MaterialTheme.typography.titleMedium)
                    if (canAsk) DataCaption("提问或交代事项")
                    else if (!ready) DataCaption("查看助手会话")
                }
                if (canAsk) {
                    Box(Modifier.size(32.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    }
                } else Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
            if (ready && roles.isNotEmpty()) {
                if ("workBrowse" in bot.capabilities) AssistantOverview("", vm, roles.map { it.id }, state, compact = true)
                else if (latest != null) AssistantActivityRow(latest.preview, latest.name, open = { vm.open(latest) })
                else DataCaption("进行中的事项 · " + roles.sumOf { it.activeWorks })
            }
            if (canAsk) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("核对今天开支" to Mark.Money, "看看本周持仓" to Mark.Investment).forEach { (prompt, mark) ->
                    SuggestionChip(onClick = { vm.enterAssistant(prompt) }, shape = CircleShape, border = null,
                        label = { Text(prompt, style = MaterialTheme.typography.labelMedium) },
                        icon = { MarkIcon(mark, Modifier.size(14.dp)) },
                        colors = SuggestionChipDefaults.suggestionChipColors(containerColor = mark.wash, labelColor = mark.ink))
                }
            }
        }
    }
}
