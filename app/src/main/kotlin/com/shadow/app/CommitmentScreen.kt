package com.shadow.app

import com.shadow.app.life.DataCaption

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.bot.*
import java.time.Instant
import java.time.ZoneId

private val Commitment.unbound get() = eventBinding == "unbound" && state !in setOf("completed", "cancelled")
private val Commitment.checkTime get() = nextCheckAt?.takeIf { it > 0 && !unbound }

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable internal fun CommitmentScreen(state: ScreenState, vm: BotViewModel) {
    val data = state.bot.commitments
    val page = data.page?.takeIf { it.entryId == state.bot.selected }
    val browse = "commitmentBrowse" in state.bot.capabilities
    var query by remember(state.bot.selected, data.query) { mutableStateOf(data.query) }
    var filter by remember(state.bot.selected, data.status) { mutableStateOf(data.status.ifBlank { "all" }) }
    var actionId by remember(state.bot.selected) { mutableStateOf<String?>(null) }
    var target by remember(state.bot.selected, state.agendaCommitmentId) { mutableStateOf(state.agendaCommitmentId.takeUnless { state.agendaOpened }) }
    LaunchedEffect(target, page) {
        val requested = target ?: return@LaunchedEffect
        if (page == null) return@LaunchedEffect
        if (page.items.any { it.id == requested }) {
            actionId = requested
            vm.consumeAgendaTarget(requested)
            target = null
        } else if (!page.hasMore) {
            vm.consumeAgendaTarget(requested)
            target = null
            vm.shareError("这条定时跟进已变化，请在持续事项中重新查找。")
        }
    }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val list = rememberLazyListState()
    LaunchedEffect(state.bot.selected, data.query, data.status) { list.scrollToItem(0) }
    val pending = state.bot.pending.filter { it.entryId == state.bot.selected && it.commitmentId != null }
    val supported = "commitmentDetails" in state.bot.capabilities
    val canRead = !state.bot.busy && !state.bot.needsLogin && !state.connecting
    val enabled = canRead && !data.loading
    val commitmentItems: LazyListScope.() -> Unit = {
        if (page == null && !data.loading) item { Text("新委托可在伙伴聊天里说明。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (!supported) item { Text("当前服务尚未开放手机持续事项管理，可在聊天中继续处理。") }
        else {
            data.error?.let { message -> item {
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = vm::reloadCommitments, enabled = enabled) { Text("重试") }
            } }
            if (browse) item {
                ShadowSearchBar(query, { if (it.length <= 200) query = it }, "搜索目标、结果和等待条件",
                    modifier = Modifier.padding(top = 8.dp),
                    onSubmit = { if (enabled) vm.searchCommitments(query, data.status) },
                    onClear = { query = ""; if (enabled) vm.searchCommitments("", data.status) })
            }
            stickyHeader("commitment-status") {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                    ShadowChipRow(Modifier.padding(vertical = 4.dp)) {
                        listOf("ongoing" to "跟进中", "ended" to "已结束", "all" to "全部").forEach { (value, label) ->
                            ShadowFilterChip(selected = filter == value, compact = true,
                                onClick = { filter = value; if (browse) { keyboard?.hide(); vm.searchCommitments(query.trim(), if (value == "all") "" else value) } },
                                label = { Text(label, style = MaterialTheme.typography.labelMedium) })
                        }
                    }
                    HorizontalDivider(thickness = .5.dp)
                }
            }
            if (page != null) {
                val rows = if (browse) page.items else page.items.filter { filter == "all" || (it.state in setOf("completed", "cancelled")) == (filter == "ended") }
                if (browse) item { Text("共 ${page.total} 项，已加载 ${page.items.size} 项", style = MaterialTheme.typography.bodySmall) }
                if (rows.isEmpty()) item { ShadowEmptyState(Mark.Assistant, "当前范围没有持续事项。") }
                val zone = ZoneId.systemDefault()
                val schedule = if (data.query.isNotBlank()) mapOf(null to rows) else rows.groupBy { order ->
                    if (order.state in setOf("completed", "cancelled")) "已结束"
                    else order.checkTime?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() } ?: "未约定检查时间"
                }.toSortedMap(compareBy<String> { when (it) { "未约定检查时间" -> 1; "已结束" -> 2; else -> 0 } }.thenBy { it })
                for ((date, group) in schedule) {
                    val scheduledDay = group.firstOrNull()?.checkTime?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
                        ?.takeIf { it.toString() == date }
                    if (date != null) item {
                        if (scheduledDay == null) Text("$date · 已载入 ${group.size} 项", style = MaterialTheme.typography.titleMedium)
                        else CheckDayHeading(scheduledDay, group.size)
                    }
                    val ordered = if (scheduledDay == null) group else group.sortedBy { it.nextCheckAt }
                    items(ordered, key = { it.id }) { item ->
                        ShadowCard(Modifier.shadowExpansion(), onClick = { actionId = item.id }, padding = 16.dp, onClickLabel = "查看事项操作") {
                            WorkStatusPill(if (item.unbound) "入口未绑定" else when (item.state) { "active" -> "跟进中"; "waiting" -> "等待条件"; "paused" -> "已暂停"; "completed" -> "已完成"; "cancelled" -> "已停止"; else -> item.state })
                            if (item.match.isNotBlank()) Text(item.match, color = MaterialTheme.colorScheme.primary)
                            Text(item.goal, style = MaterialTheme.typography.titleMedium)
                            if (item.unbound) DataCaption("收到事件前需先绑定来源，当前不会自动触发。")
                            else when (item.waitKind) {
                                "user_input" -> DataCaption("等待你的补充")
                                "external_event" -> DataCaption("等待外部进展")
                                "reconcile" -> DataCaption("等待结果核对")
                            }
                            if (item.waitReason.isNotBlank()) EvidenceExcerpt("等待原因", item.waitReason)
                            item.checks.lastOrNull()?.let { check ->
                                Text("最近检查 · " + time(check.at) + " · " + check.label(),
                                    color = if (check.status == "unavailable") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall)
                                if (check.status == "unavailable") Text(item.lastSuccessAt?.let { "上次成功 · " + time(it) } ?: "尚无成功记录",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            item.checkTime?.let {
                                val checkTime = if (scheduledDay == null) time(it) else Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
                                Text((if (item.state in setOf("completed", "cancelled")) "已记录检查时间" else "下次检查") + " · " + checkTime,
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                            if (item.result.isNotBlank()) Text(item.result)
                            if (item.resultTruncated) Text("结果仅显示前 1000 字，可打开关联工作查看。", style = MaterialTheme.typography.bodySmall)
                            DataCaption("查看事项操作")
                        }
                    }
                }
                if (browse) {
                    if (page.next != null && page.items.size < 600) item { TextButton(onClick = vm::moreCommitments, enabled = enabled) { Text("加载更多持续事项") } }
                    if (page.next != null && page.items.size >= 600) item { Text("已显示 600 项，请缩小搜索范围。") }
                } else if (page.hasMore) item {
                    Text("仅显示最近 100 项有效持续事项。更早的委托可在聊天中查找。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

            }
        }
        if (pending.isNotEmpty()) item { Text("等待确认的操作", style = MaterialTheme.typography.titleMedium) }
        items(pending, key = { "pending:${it.id}" }) { command ->
            Column {
                Text(command.label + command.text.takeIf(String::isNotBlank)?.let { "：$it" }.orEmpty())
                PendingCommandActions(command, state, vm, "重试原操作", "移除待发记录", enabled)
            }
        }
    }
    val item = page?.items?.firstOrNull { it.id == actionId }
    LaunchedEffect(item, data.loading) {
        if (item == null && !data.loading) actionId = null
    }
    LaunchedEffect(item?.id, item?.version) { if (item != null) vm.markCommitmentViewed(item) }
    if (item != null) ModalBottomSheet(onDismissRequest = { actionId = null },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("事项操作", style = MaterialTheme.typography.titleLarge)
            Text(when {
                item.unbound -> "事件入口未绑定，当前不会自动触发。"
                item.kind == "page_watch" -> "按约定跟踪页面，到期后需在聊天中重新委托。"
                item.completion == "user_judgment" -> "是否完成由你判断。"
                item.completion == "ongoing" -> "持续跟进，一次工作结束不代表目标完成。"
                else -> "完成状态以实际工作交付为准。"
            }, style = MaterialTheme.typography.bodySmall)
            if (item.checks.isNotEmpty()) {
                var expanded by remember(item.id) { mutableStateOf(false) }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起检查记录" else "查看最近 ${item.checks.size} 次检查")
                }
                if (expanded) item.checks.asReversed().forEach { check ->
                    Text(time(check.at) + " · " + check.label(), style = MaterialTheme.typography.bodySmall)
                }
            }
            val text = state.commitmentDrafts[item.id] ?: item.goal
            if (item.allowedActions.any(::commitmentNeedsText)) {
                ShadowTextField(value = text, onValueChange = { vm.commitmentDraft(item.id, it) }, label = { Text("当前完整目标与要求") },
                    supportingText = { Text("继续或更新时替换目标；最多 4000 字。") }, minLines = 2, maxLines = 6,
                    isError = text.length > 4000, modifier = Modifier.fillMaxWidth())
            }
            val actions = item.allowedActions.filter { it in commitmentActions }
            @Composable fun Action(action: String, modifier: Modifier) {
                val allowed = enabled && pending.none { it.commitmentId == item.id && !it.versionConflict } &&
                    (!commitmentNeedsText(action) || text.isNotBlank() && text.length <= 4000)
                val submit = { vm.submitCommitment(item, action) { if (actionId == item.id) actionId = null } }
                if (action == "commitment.cancel") {
                    key(item.id) { InlineConfirmation(commitmentActionLabel(action), "确认停止", allowed, submit) }
                } else AssistantAction(commitmentActionLabel(action), submit,
                    enabled = allowed, primary = action == "commitment.resume", modifier = modifier)
            }
            val followUp = listOf("commitment.pause", "commitment.resume").filter { it in actions }
            if (followUp.size == 2) {
                val fullLine = (56 * androidx.compose.ui.platform.LocalDensity.current.fontScale + 29).dp * 2 + 8.dp
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= fullLine) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        followUp.forEach { Action(it, Modifier.weight(1f)) }
                    } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        followUp.forEach { Action(it, Modifier.fillMaxWidth()) }
                    }
                }
            }
            actions.filterNot { followUp.size == 2 && it in followUp }.forEach { Action(it, Modifier.fillMaxWidth()) }
            if ("commitment.cancel" in item.allowedActions) Text("停止后不再跟进，已有结果和外部操作会保留。", style = MaterialTheme.typography.bodySmall)
            item.workId?.takeIf { "workDetails" in state.bot.capabilities }?.let { workId ->
                TextButton(onClick = { actionId = null; vm.openWork(workId) }) { Text("查看关联工作与成果") }
            }
        }
    }
    ShadowRefresh(supported && data.loading, vm::reloadCommitments, "刷新持续事项", Modifier.fillMaxSize(), enabled = supported && canRead) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = commitmentItems)
    }
}


@Composable private fun CheckDayHeading(day: LocalDate, count: Int) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = MaterialTheme.shapes.small, color = Mark.Assistant.wash, contentColor = Mark.Assistant.ink) {
            Text(day.dayOfMonth.toString(), Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"))
        }
        Column {
            Text(day.format(DateTimeFormatter.ofPattern("yyyy年M月 · EEEE", Locale.CHINA)), style = MaterialTheme.typography.titleMedium)
            Text("已载入 $count 项", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun WatchCheck.label() = when (status) {
    "unavailable" -> when (failure) {
        "timeout" -> "检查超时"
        "response" -> "页面响应异常"
        "verification" -> "依据无法核实"
        else -> "暂时无法访问来源"
    }
    "unchanged" -> "没有变化"
    "baseline" -> "已建立跟踪"
    "unconfirmed" -> "尚未确认"
    "matched" -> "已找到目标"
    "announced" -> "已公布"
    "cancelled" -> "行程取消"
    "changed" -> "行程变更"
    else -> "已检查"
}
