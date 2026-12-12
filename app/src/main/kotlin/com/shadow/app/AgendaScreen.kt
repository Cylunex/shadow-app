package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.life.DataCaption
import com.shadow.bot.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private val calendarDate = DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)
private val AgendaKind.label get() = if (this == AgendaKind.Reminder) "提醒" else "定时跟进"
private val AgendaKind.mark get() = if (this == AgendaKind.Reminder) Mark.Calendar else Mark.CheckList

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
                DataCaption(if (roles.size == 1) "${role.name} · 北京时间" else "北京时间")
            }
            TextButton(onClick = more) { Text("查看全部") }
        }
        if (roles.size > 1) ShadowChipRow {
            roles.forEach { contact ->
                ShadowFilterChip(contact.id == role.id, { chosen = contact.id }, compact = true,
                    label = { Text(contact.name, style = MaterialTheme.typography.labelMedium) })
            }
        }
        AgendaNotice(data, vm::refreshAgenda)
        page?.items?.take(2)?.forEach { item ->
            ShadowRow(item.kind.mark, item.title, note = item.kind.label, titleMaxLines = 2,
                leading = { Text(item.time, color = item.kind.mark.ink,
                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum")) }, open = more)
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
        bot.works.filter { it.entryId == role.id }.take(3) else emptyList()
    ShadowRefresh(data.loading && page != null, vm::refreshAgenda, "刷新今日安排", Modifier.fillMaxSize(), enabled = enabled) {
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
                    BotAvatar(role.name, role.id, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text((page?.date ?: AgendaPage.day(System.currentTimeMillis())).format(calendarDate),
                            style = MaterialTheme.typography.titleLarge)
                        DataCaption("${role.name} · 北京时间")
                    }
                    if (page != null && page.items.isNotEmpty()) {
                        val count = if (page.hasMore) "20+" else page.items.size.toString()
                        Text("$count 项", color = Mark.Assistant.ink, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            if (page == null || page.items.isEmpty()) {
                item { ShadowCard { AgendaNotice(data, vm::refreshAgenda) } }
            } else {
                if (page.hasMore) item { DataCaption("仅显示接下来的 20 项安排") }
                items(page.items, key = { "${it.kind}:${it.id}" }) { item ->
                    val manage = item.kind == AgendaKind.Commitment && "commitmentDetails" in bot.capabilities
                    val discuss = !state.directGateway || "chat" in bot.capabilities
                    AgendaEntry(item, item == page.items.first(), discuss, manage) { followUp ->
                        vm.openAgendaItem(page, item, followUp)
                    }
                }
            }
            if (works.isNotEmpty()) item {
                ShadowCard(padding = 16.dp) {
                    Text("工作动态", style = MaterialTheme.typography.titleLarge)
                    works.forEachIndexed { index, work ->
                        if (index > 0) ShadowRowDivider()
                        ShadowRow(Mark.Assistant, work.goal, titleMaxLines = 2,
                            note = if (work.paused) "已暂停" else workState(work.state),
                            open = if ("workDetails" in bot.capabilities) ({ vm.openWork(work.id) }) else null)
                    }
                }
            }
        }
    }
}

@Composable private fun AgendaEntry(item: AgendaItem, next: Boolean, discuss: Boolean, manage: Boolean,
    action: (followUp: Boolean) -> Unit) {
    var expanded by rememberSaveable(item.kind, item.id) { mutableStateOf(next) }
    val mark = item.kind.mark
    val colors = MaterialTheme.colorScheme
    ShadowCard(Modifier.shadowExpansion(), padding = 16.dp,
        color = if (next && shadowDark) darkRaised else colors.surface) {
        ShadowRow(mark, item.title, titleMaxLines = if (expanded) Int.MAX_VALUE else 2, expanded = expanded,
            leading = {
                Column(Modifier.widthIn(min = 60.dp)) {
                    Text(item.time, style = (if (next) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge)
                        .copy(fontFeatureSettings = "tnum"), color = mark.ink, fontWeight = FontWeight.SemiBold)
                    Text(item.kind.label, style = MaterialTheme.typography.labelMedium, color = mark.ink)
                }
            }, open = { expanded = !expanded })
        if (expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (manage) AssistantAction("查看持续事项", { action(true) }, primary = true)
                if (discuss) AssistantAction("带到对话", { action(false) })
            }
        }
    }
}
