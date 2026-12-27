package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.life.DataCaption
import com.shadow.bot.*
import kotlinx.coroutines.delay
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun agendaWorks(works: List<Work>, entryId: String) = works.filter { it.entryId == entryId }
    .sortedBy { when {
        !it.isOngoing() -> 2
        it.paused -> 1
        else -> 0
    } }.take(3)

private val calendarDate = DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)
private val AgendaKind.label get() = if (this == AgendaKind.Reminder) "提醒" else "定时跟进"
private val AgendaKind.mark get() = if (this == AgendaKind.Reminder) Mark.Calendar else Mark.CheckList

private val AgendaItem.occurrence get() = "$kind:$id:$nextAt"
private val AgendaPage.countLabel get() = if (hasMore) "20+ 项" else "${items.size} 项"

// Round up like the Losna workbench. A due event can still be visible while the service refreshes.
internal fun agendaDueLabel(remainingMs: Long): String {
    if (remainingMs <= 0) return "已到时间"
    if (remainingMs <= 60_000) return "1 分钟内"
    val minutes = (remainingMs - 1) / 60_000 + 1
    val hours = minutes / 60
    return when {
        hours == 0L -> "$minutes 分钟后"
        minutes % 60 == 0L -> "$hours 小时后"
        else -> "$hours 小时 ${minutes % 60} 分钟后"
    }
}

@Composable private fun nextAgendaLabel(nextAt: Long): String {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val label by produceState(agendaDueLabel(nextAt - System.currentTimeMillis()), nextAt, resumed) {
        while (resumed) {
            val remaining = nextAt - System.currentTimeMillis()
            value = agendaDueLabel(remaining)
            if (remaining <= 0) break
            delay((remaining - 1) % 60_000 + 1)
        }
    }
    return label
}

@Composable private fun agendaFor(entry: String, state: ScreenState, vm: BotViewModel): AgendaState {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val connected = !state.connecting && state.bot.canReadAgenda(entry)
    val visible = connected && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(vm, vm.overviewSessionKey, entry, state.bot.selected, visible) {
        if (visible) vm.watchAgenda(entry)
    }
    if (!connected) return AgendaState(error = "连接恢复后会重新读取今日安排。")
    val data = state.bot.agenda
    if (data.entryId != entry || data.page?.let { it.entryId != entry || it.date != AgendaPage.day(System.currentTimeMillis()) } == true)
        return AgendaState(loading = true)
    return data
}

@Composable private fun AgendaNotice(data: AgendaState, refresh: () -> Unit) {
    when {
        data.error != null -> {
            Text(data.error.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (data.entryId != null) TextButton(onClick = refresh) { Text("重新读取") }
        }
        data.page == null -> DataCaption("正在读取安排…")
        data.page?.items.isNullOrEmpty() -> DataCaption("今天没有待办提醒或定时跟进。")
    }
}

@Composable internal fun AgendaPreview(state: ScreenState, vm: BotViewModel, open: () -> Unit) {
    val roles = state.bot.roles.filterNot { it.archived }
    if (roles.isEmpty() || "agenda" !in state.bot.capabilities) return
    var chosen by rememberSaveable(vm.overviewSessionKey) { mutableStateOf(roles.first().id) }
    val role = roles.find { it.id == chosen } ?: roles.first()
    val data = agendaFor(role.id, state, vm)
    val page = data.page
    val more: () -> Unit = if (roles.size == 1) open else ({ vm.openAssistantTool(role.id, "agenda") })
    ShadowCard(padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("今日安排", style = MaterialTheme.typography.titleLarge)
                val who = if (roles.size == 1) "${role.name} · " else ""
                val total = if (page != null && page.items.size > 2) " · 共 ${page.countLabel}" else ""
                DataCaption("${who}北京时间$total")
            }
            TextButton(onClick = more) { Text("查看全部") }
        }
        if (roles.size > 1) ShadowChipRow(edgeColor = MaterialTheme.colorScheme.surface) {
            roles.forEach { contact ->
                ShadowFilterChip(contact.id == role.id, { chosen = contact.id }, compact = true,
                    label = { Text(contact.name, style = MaterialTheme.typography.labelMedium) })
            }
        }
        AgendaNotice(data, vm::refreshAgenda)
        page?.items?.take(2)?.forEachIndexed { index, item ->
            AgendaLine(item, next = index == 0, open = more)
        }
    }
}

@Composable internal fun AgendaScreen(state: ScreenState, vm: BotViewModel) {
    val bot = state.bot
    val role = bot.roles.find { it.id == bot.selected }
    if (role == null || "agenda" !in bot.capabilities) {
        Box(Modifier.padding(20.dp)) {
            ShadowEmptyState(Mark.Calendar, if (role == null) "连接伙伴后查看今日安排。" else "当前伙伴服务尚未开放今日安排。")
        }
        return
    }
    val data = agendaFor(role.id, state, vm)
    val page = data.page
    val enabled = bot.canReadAgenda(role.id) && !state.connecting
    val works = if (enabled && (!state.directGateway || "work" in bot.capabilities))
        agendaWorks(bot.works, role.id) else emptyList()
    val first = page?.items?.firstOrNull()?.occurrence
    var expanded by rememberSaveable(role.id, first) { mutableStateOf(first) }
    ShadowRefresh(data.loading && page != null, vm::refreshAgenda, "刷新今日安排", Modifier.fillMaxSize(), enabled = enabled) {
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 20.dp)) {
                    BotAvatar(role.name, role.id, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text((page?.date ?: AgendaPage.day(System.currentTimeMillis())).format(calendarDate),
                            style = MaterialTheme.typography.titleLarge)
                        DataCaption("${role.name} · 北京时间")
                    }
                    if (page != null && page.items.isNotEmpty()) {
                        Text(page.countLabel, color = Mark.Assistant.ink, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            if (page == null || page.items.isEmpty()) {
                item { ShadowCard(Modifier.padding(bottom = 12.dp)) { AgendaNotice(data, vm::refreshAgenda) } }
            } else {
                item { DeviceCalendar(page, enabled && !data.loading && data.error == null) }
                if (page.hasMore) item {
                    Box(Modifier.padding(bottom = 12.dp)) { DataCaption("仅显示接下来的 20 项安排") }
                }
                itemsIndexed(page.items, key = { _, item -> item.occurrence }) { index, item ->
                    val manage = item.kind == AgendaKind.Commitment && "commitmentDetails" in bot.capabilities
                    val discuss = !state.directGateway || "chat" in bot.capabilities
                    val selected = item.occurrence == expanded
                    AgendaEntry(item, next = index == 0, last = index == page.items.lastIndex,
                        expanded = selected, toggle = { expanded = if (selected) null else item.occurrence },
                        discuss = discuss, manage = manage) { followUp ->
                        vm.openAgendaItem(page, item, followUp)
                    }
                }
            }
            if (works.isNotEmpty()) item {
                ShadowCard(padding = 16.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("工作动态", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = { vm.navigate(Destination.Progress) }) { Text("查看全部事项") }
                    }
                    works.forEachIndexed { index, work ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val label = work.statusLabel()
                        val compact = label.length <= 4 && LocalDensity.current.fontScale <= 1.3f
                        ShadowRow(Mark.Assistant, work.goal, titleMaxLines = 2,
                            leading = { if (compact) WorkStatusPill(label) else MarkTile(Mark.Assistant) },
                            note = if (compact) "" else label,
                            open = if ("workDetails" in bot.capabilities) ({ vm.openWork(work.id) }) else null)
                    }
                }
            }
        }
    }
}

@Composable private fun AgendaLine(item: AgendaItem, next: Boolean, expanded: Boolean? = null, open: (() -> Unit)?) {
    val mark = item.kind.mark
    val note = if (next) "${item.kind.label} · ${nextAgendaLabel(item.nextAt)}" else item.kind.label
    ShadowRow(mark, item.title, note = note, titleMaxLines = if (expanded == true) Int.MAX_VALUE else 2,
        expanded = expanded, open = open, leading = {
            val timeStyle = if (next && expanded != null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge
            val state = if (expanded != null && open != null) Modifier.semantics {
                stateDescription = if (expanded) "已展开" else "已收起"
            } else Modifier
            Text(item.time, state.widthIn(min = if (expanded != null) 60.dp else 48.dp),
                style = timeStyle.copy(fontFeatureSettings = "tnum"), color = mark.ink)
        })
}

@Composable private fun AgendaEntry(item: AgendaItem, next: Boolean, last: Boolean, expanded: Boolean,
    toggle: () -> Unit, discuss: Boolean, manage: Boolean, action: (followUp: Boolean) -> Unit) {
    val ink = item.kind.mark.ink
    val line = MaterialTheme.colorScheme.outlineVariant
    val rail = if (next && last) Modifier else Modifier.drawBehind {
        val inset = 7.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
        val y = 38.dp.toPx()
        val point = Offset(x, y)
        if (!next) drawLine(line, Offset(x, 0f), Offset(x, y - inset), 2.dp.toPx())
        if (!last) drawLine(line, Offset(x, y + inset), Offset(x, size.height), 2.dp.toPx())
        drawCircle(ink, 3.dp.toPx(), point)
        if (next) drawCircle(ink, 6.dp.toPx(), point, style = Stroke(1.5.dp.toPx()))
    }.padding(start = 24.dp)
    val actionable = discuss || manage
    ShadowCard(rail.padding(bottom = 10.dp).shadowExpansion(), padding = 14.dp,
        color = if (next && shadowDark) darkRaised else MaterialTheme.colorScheme.surface) {
        AgendaLine(item, next, expanded = expanded || !actionable, open = if (actionable) toggle else null)
        if (expanded && actionable) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (manage) AssistantAction("查看持续事项", { action(true) }, primary = true)
                if (discuss) AssistantAction("带到对话", { action(false) }, primary = !manage)
            }
        }
    }
}
