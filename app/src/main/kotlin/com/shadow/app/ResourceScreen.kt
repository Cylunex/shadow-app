package com.shadow.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.bot.ResourceField
import com.shadow.bot.ResourcePage
import com.shadow.bot.ResourcePoint
import com.shadow.bot.ResourceRef
import com.shadow.bot.provides
import androidx.compose.ui.platform.LocalContext
import com.shadow.app.life.LifeWorkspaceActivity
import com.shadow.app.life.cardScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import com.shadow.app.life.rememberLifeIntentLauncher
import com.shadow.life.ProductSession
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.text.NumberFormat

@Composable internal fun ResourceScreen(state: ScreenState, vm: BotViewModel, ref: ResourceRef, onBack: () -> Unit, invalidateList: () -> Unit = {}) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val directory = state.bot.projectDirectory
    val allowed = directory?.nativeResources == true && directory.projects.any { it.provides(ref) } && ref.supportsLifeCard(state.bot.capabilities)
    val online = state.bot.connected && !state.connecting && !state.bot.needsLogin && !state.bot.offline && state.bot.syncIssue == null
    val readable = allowed && online && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    var revision by remember(ref) { mutableIntStateOf(0) }
    val result = readDomainData(directory, ref, revision, readable) { vm.readResource(requireNotNull(directory), ref) }
    LaunchedEffect(result.status) { if (result.status in setOf(401, 403, 404)) invalidateList() }
    val page = result.value
    val context = LocalContext.current
    val jobs = rememberCoroutineScope()
    var opening by remember(directory, ref) { mutableStateOf(false) }
    var openError by remember(directory, ref) { mutableStateOf<String?>(null) }
    val route = state.destination as? Destination.Resource
    val direct = ref.lifeSourceScope != null && route?.origin in setOf(Destination.Chat, Destination.Search, Destination.MessageContext)
    var attempted by rememberSaveable(ref.kind, ref.id, ref.parentId, ref.lifeSourceScope, directory?.connectionId) { mutableStateOf(false) }
    val launchLife = rememberLifeIntentLauncher(vm, state, direct)
    if (page != null && readable) {
        val supportsLife = ref.projectId == "life" && "lifeSource" in state.bot.capabilities &&
            ref.supportsLifeCard(state.bot.capabilities)
        val openLife: () -> Unit = {
            if (!opening) jobs.launch {
                opening = true
                openError = null
                try {
                    val origin = requireNotNull(directory)
                    val owner = vm.matchedLifeOwner(origin)
                    val scope = requireNotNull(owner.cardScope())
                    check(ref.lifeSourceScope == null || ref.lifeSourceScope == scope)
                    val verified = if (page.ref.lifeSourceScope == scope) page
                        else vm.readResource(origin, ref.copy(lifeSourceScope = scope))
                    if (vm.state.value.destination == state.destination && lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
                        launchLife(verified.workspaceIntent(context, owner))
                    }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { openError = "无法在当前生活账号打开原记录，请检查登录账号与数据来源后重试。" }
                finally { opening = false }
            }
        }
        LaunchedEffect(direct, supportsLife) {
            if (direct && supportsLife && !attempted) { attempted = true; openLife() }
        }
        ResourcePageContent(page, canShare = !state.directGateway || "chat" in state.bot.capabilities,
            onShare = { if (vm.state.value.bot.projectDirectory == directory && !vm.state.value.connecting) vm.shareResource(ref, page.title) },
            reader = if (ref.kind == "novel.book" && "novelReader" in state.bot.capabilities) ({ NovelReaderEntry(state, vm, ref) }) else null,
            onOpenLife = openLife.takeIf { supportsLife },
            openingLife = opening, openError = openError, onBack = onBack,
            onRefresh = { revision++ }, onCollect = { summary ->
                if (vm.state.value.bot.projectDirectory == directory && !vm.state.value.connecting) vm.collectReference(summary)
            })
    } else Column {
        ResourceHeader(ref.label, onBack)
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                !online -> Text(if (state.bot.needsLogin) "登录已过期，重新连接后可读取原记录。" else "连接恢复后会重新读取原记录。")
                !allowed -> Text("当前连接未提供这项记录。")
                result.error != null -> Text(result.error, color = MaterialTheme.colorScheme.error)
                else -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (!online || !allowed || result.error != null) TextButton(onClick = { if (readable) revision++ else vm.refresh() }) { Text("重新读取") }
        }
    }
}

internal fun ResourcePage.workspaceIntent(context: Context, owner: ProductSession): Intent {
    require(ref.lifeSourceScope != null && ref.lifeSourceScope == owner.cardScope())
    if (ref.isWeightTrend) return LifeWorkspaceActivity.weightIntent(context, owner, ref.weightThrough)
    if (ref.kind == "life.library_item")
        return com.shadow.app.life.LifeReferenceActivity.forAccount(context, ref.id, owner.accountId, owner.subjectId)
    if (ref.isLifeRecordCard) {
        val kind = ref.kind.removePrefix("life.")
        val target = com.shadow.app.life.dayRecordForCard(kind, ref.id, ref.parentId)
        return com.shadow.app.life.LifeDayDetailActivity.intent(context, owner, target)
    }
    require(ref.kind == "life.meal")
    val date = LocalDate.parse(fields.single { it.label == "日期" }.value)
    return LifeWorkspaceActivity.mealIntent(context, date, ref.id, owner)
}

private fun ResourceRef.projectName() = when (projectId) {
    "life" -> "Life"
    "novel" -> "Novel"
    "mdc" -> "MDC"
    else -> "Foliant"
}

internal fun ResourcePage.librarySummary(): String = buildList {
    add(title)
    add("来源  ${ref.projectName()} · ${ref.label}摘要")
    add("记录编号  ${ref.id}")
    if (subtitle.isNotBlank()) add(subtitle)
    if (fields.size > 3) add("字段摘要（前 3 项，共 ${fields.size} 项）")
    fields.take(3).forEach { add("${it.label}  ${it.value}") }
    if (foods.isNotEmpty()) {
        add(if (foods.size > 3) "食物摘要（前 3 份，共 ${foods.size} 份）" else "食物摘要")
        foods.take(3).forEach { add(listOf(it.name, it.detail).filter(String::isNotBlank).joinToString("  ")) }
    }
    points.lastOrNull()?.let { add("最近测量  ${it.date} · ${it.weightText()} kg（共 ${points.size} 个测量日）") }
}.joinToString("\n")

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ResourceHeader(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(title = { Text(title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
        actions = actions, windowInsets = WindowInsets(0),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ResourcePageContent(page: ResourcePage, canShare: Boolean, onShare: () -> Unit,
    onRefresh: () -> Unit, onCollect: (String) -> Unit, onOpenLife: (() -> Unit)? = null,
    openingLife: Boolean = false, openError: String? = null, reader: (@Composable () -> Unit)? = null, onBack: () -> Unit) {
    val project = page.ref.projectName()
    var actions by remember(page.ref) { mutableStateOf(false) }
    val mark = when (page.ref.projectId) {
        "foliant" -> Mark.Investment
        "life" -> if (page.ref.kind == "life.money_entry" || page.ref.kind == "life.purchase") Mark.Money else if (page.ref.isWeightTrend) Mark.Health else Mark.Life
        else -> Mark.Library
    }
    val amount = page.fields.firstOrNull { it.label in setOf("成交金额", "金额", "实际支付", "总额") }
    Column(Modifier.fillMaxSize()) {
        ResourceHeader(page.ref.label, onBack) {
            Box {
                IconButton(onClick = { actions = true }) { Icon(Icons.Outlined.MoreVert, "更多操作") }
                DropdownMenu(actions, { actions = false }) {
                    DropdownMenuItem(text = { Text("收藏摘要") }, onClick = { actions = false; onCollect(page.librarySummary()) })
                    DropdownMenuItem(text = { Text("重新读取") }, onClick = { actions = false; onRefresh() })
                }
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { ShadowCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MarkTile(mark, 28.dp)
                    Text("$project · ${page.ref.label}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SelectionContainer { Text(page.title, style = MaterialTheme.typography.headlineMedium) }
                if (page.subtitle.isNotBlank()) Text(page.subtitle, style = MaterialTheme.typography.bodyMedium)
                amount?.let {
                    val currency = page.fields.firstOrNull { field -> field.label == "币种" }?.value
                        ?: "CNY".takeIf { page.ref.kind == "foliant.trade" }
                    RecordAmount(it.label, it.value, mark, currency)
                }
            } }
            if (reader != null || onOpenLife != null) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    reader?.invoke()
                    if (onOpenLife != null) FilledTonalButton(onClick = onOpenLife, enabled = !openingLife) {
                        Text(when { page.ref.isWeightTrend -> "打开生活体重趋势"; page.ref.kind == "life.meal" -> "打开生活里的这餐"; else -> "打开生活记录" })
                    }
                }
            }
            if (openError != null) item { Text(openError, color = MaterialTheme.colorScheme.error) }
            if (page.ref.isWeightTrend) item {
                if (page.points.isEmpty()) Text("近 30 天暂无体重测量。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else WeightTrendChart(page.points)
            }
            val sections = page.fields.filterNot { it === amount }.groupBy { classifyCardField(page.ref.kind, it.label) }
            for ((section, fields) in sections) {
                if (sections.size > 1) item { Text(section, style = MaterialTheme.typography.titleMedium) }
                if (section == "来源与备注") {
                    items(fields) { EvidenceExcerpt(it.label, it.value) }
                } else {
                    item { CardFacts(fields) }
                }
            }
            if (page.foods.isNotEmpty()) {
                item { Text("食物明细 · ${page.foods.size}", style = MaterialTheme.typography.titleMedium) }
                items(page.foods) { food ->
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SelectionContainer { Text(food.name, style = MaterialTheme.typography.titleMedium) }
                            if (food.detail.isNotBlank()) SelectionContainer {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    food.detail.split(" · ").forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                                }
                            }
                        }
                    }
                }
            }
            if (page.points.isNotEmpty()) item {
                ShadowCard {
                    Text("每日测量", style = MaterialTheme.typography.titleMedium)
                    page.points.asReversed().forEachIndexed { index, point ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(shortDay(point.date.toString()).orEmpty(), Modifier.weight(1f))
                            Text("${point.weightText()} kg", style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"))
                        }
                    }
                }
            }
        }
        if (canShare) AskAssistantBar(onClick = onShare)
    }
}

private fun classifyCardField(kind: String, label: String): String = when {
    kind == "foliant.trade" && label in setOf("方向", "数量", "成交金额", "成交价") -> "成交量价"
    kind == "foliant.trade" && label in setOf("佣金", "税费") -> "交易费用"
    else -> when (label) {
        "金额", "币种", "费用", "收支类型", "已分摊到账", "应退", "待退差额", "方向", "成交金额", "成交价", "佣金", "税费" -> "收支与金额"
        "单位", "数量", "份数", "测量值", "参考范围", "指标", "结果", "最新体重", "记录天数",
        "睡眠（分钟）", "时长（分钟）", "持续分钟", "步数", "距离（公里）" -> "测量与结果"
        "日期", "交易日期", "起床日期", "开始日期", "结束日期", "截止日期", "检查日期", "到访日期", "寄回日期",
        "开始时间", "结束时间", "计划时间", "到访时间", "成交时间", "开始", "结束", "时区", "保修到期", "退货截止" -> "时间"
        "原文", "简介", "备注", "说明", "用餐备注", "显示范围", "核对", "采样范围", "关联记录", "关联记录（续）" -> "来源与备注"
        else -> "记录信息"
    }
}

@Composable private fun CardFacts(fields: List<ResourceField>) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val measure = androidx.compose.ui.text.rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelMedium
    val valueStyle = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columnWidth = with(density) { ((maxWidth - 6.dp) / 2 - 20.dp).roundToPx() }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (pair in fields.chunked(2)) {
                val fits = pair.all { field ->
                    !field.value.contains('\n') && measure.measure(field.label, labelStyle, maxLines = 1).size.width <= columnWidth &&
                        measure.measure(field.value, valueStyle, maxLines = 1).size.width <= columnWidth
                }
                val groups = if (fits) listOf(pair) else pair.map(::listOf)
                for (group in groups) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (field in group) {
                            Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(field.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    SelectionContainer { Text(field.value, style = valueStyle) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun ResourcePoint.weightText(): String = NumberFormat.getNumberInstance().apply {
    maximumFractionDigits = 2
    isGroupingUsed = false
}.format(value)

@Composable internal fun WeightTrendChart(points: List<ResourcePoint>) {
    val first = points.first()
    val last = points.last()
    val minPoint = points.minBy { it.value }
    val maxPoint = points.maxBy { it.value }
    val days = (last.date.toEpochDay() - first.date.toEpochDay()).toDouble()
    val measure = Mark.Health.ink
    val center = MaterialTheme.colorScheme.surface
    val grid = MaterialTheme.colorScheme.outlineVariant
    val description = "体重趋势，${points.size} 天有测量，最低 ${minPoint.weightText()} kg，最高 ${maxPoint.weightText()} kg"
    ShadowCard {
        Text("体重（kg）", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.height(144.dp), verticalArrangement = if (minPoint.value != maxPoint.value) Arrangement.SpaceBetween else Arrangement.Center) {
                Text(maxPoint.weightText(), style = MaterialTheme.typography.labelSmall)
                if (minPoint.value != maxPoint.value) Text(minPoint.weightText(), style = MaterialTheme.typography.labelSmall)
            }
            Canvas(Modifier.weight(1f).height(144.dp).semantics { contentDescription = description }.padding(5.dp)) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                for (y in listOf(0f, size.height / 2, size.height)) drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                val positions = points.map { point ->
                    val x = if (days == 0.0) 0.5 else (point.date.toEpochDay() - first.date.toEpochDay()) / days
                    val y = if (maxPoint.value == minPoint.value) 0.5 else (maxPoint.value - point.value) / (maxPoint.value - minPoint.value)
                    Offset(x.toFloat() * size.width, y.toFloat() * size.height)
                }
                val line = Path().apply {
                    moveTo(positions.first().x, positions.first().y)
                    positions.drop(1).forEach { lineTo(it.x, it.y) }
                }
                val area = Path().apply {
                    addPath(line)
                    lineTo(positions.last().x, size.height)
                    lineTo(positions.first().x, size.height)
                    close()
                }
                drawPath(area, Brush.verticalGradient(listOf(measure.copy(alpha = .15f), measure.copy(alpha = 0f))))
                drawPath(line, measure, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                positions.forEach { drawCircle(measure, 2.5.dp.toPx(), it) }
                drawCircle(measure, 4.5.dp.toPx(), positions.last())
                drawCircle(center, 2.5.dp.toPx(), positions.last())
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(first.date.toString(), style = MaterialTheme.typography.labelSmall)
            if (first != last) Text(last.date.toString(), style = MaterialTheme.typography.labelSmall)
        }
    }
}
