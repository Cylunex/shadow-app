package com.shadow.app

import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import android.content.ClipData
import android.os.Build
import android.widget.Toast
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import com.shadow.bot.BotRole
import com.shadow.bot.Message
import com.shadow.bot.Attachment
import com.shadow.bot.ResourceRef
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable internal fun Contacts(state: ScreenState, vm: BotViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val life = com.shadow.app.life.rememberLifeLauncher(vm, state)
    LaunchedEffect(vm) { vm.refreshAssistantOnOpen() }
    var query by rememberSaveable { mutableStateOf("") }
    var activeOnly by rememberSaveable { mutableStateOf(false) }
    var archived by rememberSaveable { mutableStateOf(false) }
    val term = query.trim()
    val roles = remember(state.bot.roles, archived, activeOnly, term) {
        state.bot.roles.filter {
            it.archived == archived && (!activeOnly || it.activeWorks > 0) &&
                (term.isEmpty() || it.name.contains(term, true) || it.preview.contains(term, true))
        }.sortedByDescending { it.lastMessageAt }
    }
    val pendingCounts = remember(state.bot.pending) { state.bot.pending.groupingBy { it.entryId }.eachCount() }
    val priority = remember(roles, pendingCounts, state.drafts, state.resourceDrafts, state.attachmentDrafts) {
        roles.groupBy { role ->
            when {
                role.id in pendingCounts -> "待确认"
                !state.drafts[role.id].isNullOrBlank() || state.resourceDrafts[role.id] != null || !state.attachmentDrafts[role.id].isNullOrEmpty() -> "草稿"
                else -> "最近对话"
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (state.hasShare) Surface(color = Mark.Assistant.wash) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(when {
                    state.sharedResource != null -> "选择伙伴，将卡片加入草稿"
                    state.sharedUris.isEmpty() -> "选择伙伴，再选择材料用途"
                    else -> "选择伙伴，添加 ${state.sharedUris.size} 个附件"
                }, style = MaterialTheme.typography.bodyMedium)
                state.sharedResource?.let { Text(it.title.ifBlank { it.ref.label }, style = MaterialTheme.typography.bodySmall) }
                state.sharedText?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (state.systemShare && state.sharedText != null && state.sharedUris.isNotEmpty()) Text("仅保存文字后，附件仍可发给伙伴。", style = MaterialTheme.typography.bodySmall)
                Row {
                    if (state.systemShare && state.sharedText != null ) {
                        val mixed = state.sharedUris.isNotEmpty()
                        TextButton(enabled = !state.connecting, onClick = { vm.collectSharedText(mixed) }) { Text(if (mixed) "仅保存文字" else "存入我的资料") }
                    }
                    TextButton(onClick = vm::dismissShare) { Text("取消") }
                }
            }
        }
        if (state.bot.roles.isEmpty() && !state.bot.connected && state.baseUrl.isBlank()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("连接你的助手", style = MaterialTheme.typography.headlineSmall)
                when {
                    state.connecting -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    shadowAccountConfigured && context.shadowAccount() == null -> {
                        Text("登录 Shadow 后即可打开助手。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { life(com.shadow.app.life.LifeWorkspacePage.Today) }) { Text("登录 Shadow") }
                    }
                    shadowAccountConfigured -> {
                        Text(state.notice ?: "正在准备助手连接。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = vm::connectShadowAssistant) { Text("重试连接") }
                    }
                    else -> Button(onClick = { vm.navigate(Destination.Settings) }) { Text("设置连接") }
                }
            }
            return@Column
        }
        ShadowSearchBar(query, { query = it }, "搜索伙伴或最近消息", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ContactFilter(!activeOnly && !archived, "全部 ${state.bot.roles.count { !it.archived }}") { activeOnly = false; archived = false }
            if ("contactArchive" in state.bot.capabilities) ContactFilter(archived, "已归档") { archived = !archived; activeOnly = false }
            ContactFilter(activeOnly, "进行中 ${state.bot.roles.count { !it.archived && it.activeWorks > 0 }}") { activeOnly = true; archived = false }
        }
        if (state.bot.syncIssue != null) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("连接暂时中断", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = vm::refresh, enabled = !state.bot.busy) { Text("重试") }
        }
        val contactItems: LazyListScope.() -> Unit = {
            if (roles.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(when {
                        query.isNotBlank() -> "没有找到相关伙伴"
                        archived -> "暂时没有归档的伙伴"
                        activeOnly -> "暂时没有进行中的事项"
                        state.bot.busy -> "正在连接你的伙伴…"
                        else -> "从一位伙伴开始"
                    }, style = MaterialTheme.typography.titleMedium)
                    Text(when {
                        query.isNotBlank() -> "试试伙伴名字或最近消息中的关键词。"
                        archived -> "归档后，可以在这里找到伙伴并恢复聊天。"
                        activeOnly -> "在聊天里交代一件事，进展会出现在这里。"
                        else -> "聊一聊，也一起把事情做好。"
                    }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (query.isNotBlank() || activeOnly || archived) TextButton(onClick = { query = ""; activeOnly = false; archived = false }) { Text("查看全部伙伴") }
                    else if ("createRole" in state.bot.capabilities) Button(onClick = { vm.navigate(Destination.CreateRole) }) { Text("添加伙伴") }
                }
            }
            for (label in listOf("待确认", "草稿", "最近对话")) {
                val group = priority[label] ?: continue
                if (priority.size > 1) item(key = "section:$label") {
                    Text(label, Modifier.padding(start = 20.dp, top = 14.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(group, key = { _, role -> "contact:${role.id}" }) { index, role ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 86.dp, end = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    val draft = state.drafts[role.id].orEmpty().ifBlank {
                        state.resourceDrafts[role.id]?.let { "卡片 · ${it.title.ifBlank { it.ref.label }}" }.orEmpty()
                    }
                    val replacement = state.resourceDrafts[role.id]?.takeIf { state.sharedResource != null && it.ref != state.sharedResource.ref }
                    ContactRow(role, pendingCounts[role.id] ?: 0, draft, state.attachmentDrafts[role.id].orEmpty().size,
                        replacement?.let { it.title.ifBlank { it.ref.label } }) { vm.open(role) }
                }
            }
        }
        ShadowRefresh(state.bot.busy, vm::refresh, "刷新会话", Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp), content = contactItems)
        }
    }
}

@Composable private fun ContactFilter(selected: Boolean, label: String, onClick: () -> Unit) {
    ShadowFilterChip(selected, onClick, label = { Text(label) })
}

@Composable private fun ContactRow(role: BotRole, pending: Int, draft: String, attachmentCount: Int, replacingCard: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BotAvatar(role.name, role.id, 52.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(role.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(contactTime(role.lastMessageAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(when {
                replacingCard != null -> "将替换草稿卡片 · $replacingCard"
                pending > 0 -> "$pending 条操作待确认"
                draft.isNotBlank() -> "草稿 · $draft"
                attachmentCount > 0 -> "草稿 · $attachmentCount 个附件"
                else -> role.preview.ifBlank { "开始一段对话" }
            }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                color = if (draft.isNotBlank() || pending > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            if (role.activeWorks > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val pulse = rememberInfiniteTransition(label = "进行中")
                val opacity = pulse.animateFloat(.72f, 1f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "圆点亮度")
                Spacer(Modifier.size(5.dp).graphicsLayer { alpha = opacity.value }.background(Mark.Health.ink, CircleShape))
                Text("${role.activeWorks} 项进行中", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// Once edited or duplicated the inserted span belongs to the user.
internal fun removeSuggestion(text: String, hint: String): String? {
    if (hint.isEmpty()) return null
    val start = text.indexOf(hint)
    if (start < 0 || text.indexOf(hint, start + 1) >= 0) return null
    return text.removeRange(start, start + hint.length)
}

internal fun ScreenState.canRedraft(entry: String, message: Message): Boolean {
    if (!message.canRedraft || message.role != "user" || message.projectId != null ||
        message.attachments.isNotEmpty() || message.resourceRef != null || message.text.isBlank() ||
        message.text.length > 4000 || message.text.trimStart().let { it.startsWith("/") || it.startsWith("确认发送") }) return false
    return destination == Destination.Chat && assistantOnline && bot.selected == entry &&
        (!directGateway || "chat" in bot.capabilities) && drafts[entry].isNullOrEmpty() &&
        attachmentDrafts[entry].isNullOrEmpty() && resourceDrafts[entry] == null &&
        bot.pending.none { it.entryId == entry }
}

@Composable internal fun Chat(state: ScreenState, vm: BotViewModel, scroll: LazyListState) {
    val bot = state.bot
    val role = bot.roles.find { it.id == bot.selected }
    val text = state.drafts[bot.selected].orEmpty()
    val pending = remember(bot.pending, bot.selected) { bot.pending.filter { it.entryId == bot.selected } }
    val awaiting = state.replyWait?.entryId?.let { it == bot.selected } == true &&
        bot.liveReply == null && pending.isEmpty() && !bot.offline && bot.syncIssue == null
    val messages = remember(bot.messages) { bot.messages.asReversed() }
    var aside by remember(bot.asideScope, bot.selected, bot.offline, bot.needsLogin) { mutableStateOf<com.shadow.bot.Message?>(null) }
    val scopeId = bot.asideScope
    val entry = bot.selected
    aside?.let { parent ->
        if (scopeId != null && entry != null && parent in messages) {
            ReadOnlyAside({ query -> vm.aside(scopeId, entry, parent, query) }) { aside = null }
        } else LaunchedEffect(parent) { aside = null }
    }
    val scope = rememberCoroutineScope()
    val latestThreshold = with(LocalDensity.current) { 120.dp.roundToPx() }
    var followingLatest by remember(scroll, latestThreshold) {
        mutableStateOf(scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset < latestThreshold)
    }
    val showJump by remember(scroll, latestThreshold) {
        derivedStateOf { scroll.firstVisibleItemIndex > 1 || scroll.firstVisibleItemScrollOffset > latestThreshold }
    }
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val latest = messages.firstOrNull()
    var inserted by remember(bot.selected, latest?.id) { mutableStateOf<String?>(null) }
    val visible by remember(scroll, latest?.id, latest?.role) {
        derivedStateOf {
            latest != null && !scroll.isScrollInProgress && scroll.layoutInfo.visibleItemsInfo.any {
                it.key == "${latest.role}:${latest.id}"
            }
        }
    }
    LaunchedEffect(lifecycle, visible, followingLatest, bot.selected, latest?.id, bot.offline, state.destination) {
        val entry = bot.selected ?: return@LaunchedEffect
        if (lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED && state.destination == Destination.Chat &&
            visible && followingLatest && latest != null && !bot.offline) vm.markVisible(entry, latest.id)
    }
    // Reverse layout anchors existing message keys while newer messages arrive. Only a user's
    // scroll changes follow mode; a snapshot changing the list size cannot pull them out of history.
    LaunchedEffect(scroll, latestThreshold) {
        snapshotFlow { scroll.isScrollInProgress to (scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset < latestThreshold) }
            .distinctUntilChanged().collect { (scrolling, nearLatest) -> if (scrolling) followingLatest = nearLatest }
    }
    LaunchedEffect(bot.messages.lastOrNull()?.id, pending.lastOrNull()?.id, bot.liveReply?.id, bot.liveReply?.text?.length, awaiting) {
        if (followingLatest && !scroll.isScrollInProgress && (messages.isNotEmpty() || pending.isNotEmpty() || bot.liveReply != null || awaiting)) scroll.scrollToItem(0)
    }
    Column(Modifier.fillMaxSize()) {
        if (bot.offline || bot.syncIssue != null) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (bot.offline) "离线副本 · 连接后核对最新内容" else "连接暂时中断", Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = vm::refresh, enabled = !bot.busy && !state.connecting) { Text("重试") }
        }
        if (state.assistantOnline && bot.pending.isNotEmpty()) {
            val others = bot.pending.size - pending.size
            TextButton(onClick = {
                if (others > 0) vm.navigate(Destination.Conversations)
                else scope.launch { scroll.scrollToItem(0) }
            }) {
                Text(if (others > 0) "共 ${bot.pending.size} 条操作待确认 · 查看伙伴"
                    else "本对话有 ${pending.size} 条操作待确认 · 查看")
            }
        }
        val activeWorks = remember(bot.works, bot.selected) {
            bot.works.filter { it.entryId == bot.selected && it.isOngoing() }
        }
        val ongoing = activeWorks.size
        val showProgress = ongoing > 0 && (!state.directGateway || "work" in bot.capabilities)
        if (bot.browserHandoffCount > 0 && !bot.offline && bot.syncIssue == null && !bot.needsLogin && "browserHandoff" in bot.capabilities) {
            TextButton(onClick = { vm.navigate(Destination.Browser) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text("${bot.browserHandoffCount} 个浏览器页面待接手")
            }
        }
        if (showProgress) Surface(onClick = { vm.navigate(Destination.Progress) },
            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MarkIcon(Mark.List, Modifier.size(20.dp), LocalContentColor.current)
                Text(remember(activeWorks) { activeWorkSummary(activeWorks) }, Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge)
                Text("查看", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty() && pending.isEmpty() && !awaiting && bot.liveReply == null) Column(Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                BotAvatar(role?.name ?: "S", role?.id.orEmpty(), 64.dp)
                Text(if (bot.busy) "正在读取对话…" else if (state.directGateway && "chat" !in bot.capabilities) "暂无对话记录" else "和${role?.name ?: "伙伴"}聊聊", style = MaterialTheme.typography.titleLarge)
                if (!state.directGateway || "chat" in bot.capabilities) Text("从一句问候，或一件想做的事开始。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            LazyColumn(Modifier.fillMaxSize(), state = scroll, reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (awaiting) item(key = "waiting-for-reply") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        if (state.replyWait.delayed) {
                            Text("暂未收到回复，可稍后查看。", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = vm::dismissReplyWait) { Text("关闭") }
                            TextButton(onClick = vm::refresh, enabled = !bot.busy) { Text("刷新") }
                        } else {
                            BusyMark(Mark.Assistant, 16.dp)
                            Text("等待伙伴回复…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                bot.liveReply?.let { live -> item(key = "live:${live.id}") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (live.text.isNotBlank()) MarkdownText(live.text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 27.sp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            BusyMark(Mark.Assistant, 16.dp)
                            Text(when (live.state) {
                                "queued" -> "正在准备…"
                                "thinking" -> "正在处理…"
                                "tool_running" -> "正在使用工具…"
                                else -> "正在生成…"
                            }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } }
                items(pending.asReversed(), key = { "pending:${it.id}" }) { command ->
                    Column(horizontalAlignment = Alignment.End, modifier = Modifier.fillMaxWidth()) {
                        MessageBubble(command.text, true, "${command.label} · 等待确认", command.attachments, vm,
                            resourceRef = command.resource?.ref, resourceTitle = command.resource?.title.orEmpty())
                        PendingCommandActions(command, state, vm)
                    }
                }
                itemsIndexed(messages, key = { _, message -> "${message.role}:${message.id}" }) { index, message ->
                    Column {
                        val older = messages.getOrNull(index + 1)
                        val day = dayLabel(message.at)
                        if (older == null || dayLabel(older.at) != day) Text(day,
                            Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp, bottom = 20.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        val sameMinute = older != null && older.at > 0 && message.at > 0 && older.at / 60_000 == message.at / 60_000
                        val author = message.personaName.takeUnless { message.role == "user" || sameMinute && older.role == message.role && older.personaName == it }
                        val caption = listOfNotNull(author?.takeIf(String::isNotBlank), if (sameMinute) null else messageTime(message.at).ifBlank { null }).joinToString(" · ")
                        if (message.role == "assistant" && message.id == state.speakingMessageId) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (state.speechPhase == SpeechPhase.Preparing) BusyMark(Mark.Assistant, 16.dp)
                                Text(if (state.speechPhase == SpeechPhase.Preparing) "正在准备语音…" else "正在朗读",
                                    color = Mark.Assistant.ink, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        MessageBubble(message.text, message.role == "user", caption, message.attachments, vm, message.id, state.deviceManaged && "companionVoice" in state.bot.capabilities,
                            message.resourceRef, message.resourceTitle, canQuote = !state.directGateway || "chat" in bot.capabilities,
                            redraft = if (entry != null && state.canRedraft(entry, message))
                                ({ vm.redraftMessage(entry, message) }) else null,
                            ask = if (scopeId != null && !bot.offline && !bot.needsLogin && message.role == "assistant" &&
                                message.tripConfirmation == null && message.text.isNotBlank()) ({ aside = message }) else null)
                        message.tripConfirmation?.let { preview ->
                            val active by produceState(false, preview) {
                                val remaining = preview.until - System.currentTimeMillis()
                                value = remaining > 0
                                if (value) { kotlinx.coroutines.delay(remaining); value = false }
                            }
                            if (active && message.role == "assistant" && !bot.offline && !bot.needsLogin &&
                                (!state.directGateway || "chat" in bot.capabilities)) {
                                Button(onClick = {
                                    if (preview.until > System.currentTimeMillis()) vm.send("确认发送 " + preview.code)
                                }, enabled = !state.connecting && !bot.busy && pending.isEmpty() && text.isEmpty() &&
                                    state.attachmentDrafts[bot.selected].isNullOrEmpty() && state.resourceDrafts[bot.selected] == null) {
                                    Text("确认发送这封邮件")
                                }
                            }
                        }
                        if (message.role == "assistant" && message.artifactId != null && "artifactText" in bot.capabilities &&
                            "workDetails" in bot.capabilities && !bot.offline && !bot.needsLogin) {
                            TextButton(onClick = { vm.openMessageArtifact(message) }, enabled = !bot.busy && !state.connecting) { Text("查看回复成果") }
                        }
                    }
                }
                if (bot.historyCursor != null && (!state.directGateway || "messageHistory" in bot.capabilities)) item(key = "history-loader") {
                    TextButton(onClick = vm::loadHistory, enabled = !bot.historyBusy && !bot.busy,
                        modifier = Modifier.fillMaxWidth()) { Text(if (bot.historyBusy) "正在读取…" else "查看更早消息") }
                }
            }
            androidx.compose.animation.AnimatedVisibility(showJump, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                FilledTonalButton(onClick = { scope.launch { scroll.animateScrollToItem(0); followingLatest = true } },
                    modifier = Modifier.padding(8.dp), elevation = ButtonDefaults.filledTonalButtonElevation(4.dp)) {
                    Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("回到最新")
                }
            }
        }
        if (state.speechPhase != SpeechPhase.Idle) TextButton(onClick = vm::stopSpeaking, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.speechPhase == SpeechPhase.Preparing) "正在准备语音 · 取消" else "停止朗读")
        }
        val attachments = state.attachmentDrafts[bot.selected].orEmpty()
        val resource = state.resourceDrafts[bot.selected]
        if (resource != null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("项目卡片 · ${resource.title.ifBlank { resource.ref.label }}", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = vm::removeResourceDraft) { Icon(Icons.Outlined.Close, "移除项目卡片") }
        }
        if (text.isBlank() && "readingInbox" in bot.capabilities && bot.selected !in state.materials.keys) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                listOf("最近读到", "待告知", "自动化预检").forEach { label ->
                    TextButton(onClick = { vm.draft(label) }) { Text(label) }
                }
            }
        }
        state.materials[bot.selected]?.let { item ->
            var expanded by remember(item) { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                Text(if (item.id == null) "外部选文" else if (item.role == "user") "引用我的消息" else "引用伙伴回复",
                    style = MaterialTheme.typography.labelLarge)
                Text(item.text, maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { expanded = !expanded })
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { vm.chooseMaterial("once") }) { Text(if (item.use == "once") "✓ 只问这次" else "只问这次") }
                    TextButton(onClick = { vm.chooseMaterial("task") }) { Text(if (item.use == "task") "✓ 作为任务资料" else "作为任务资料") }
                    TextButton(onClick = { vm.collectReference(item.text) }) { Text("收录到 Life") }
                    TextButton(onClick = { vm.chooseMaterial(null) }) { Text("移除") }
                }
                Text(if (item.use == "once") "仅在线问答，材料不进草稿或待发队列。模型可能复述或留存内容。" else
                    "随消息保存，可离线排队。材料不能授权操作。", style = MaterialTheme.typography.bodySmall)
            }
        }
        state.temporaryAnswer?.takeIf { it.first == bot.selected }?.let { reply ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                TextButton(onClick = { vm.dismissTemporary() }) { Text("关闭本次问答") }
                SelectionContainer { Text(reply.second) }
            }
        }
        if (attachments.isNotEmpty()) AttachmentDrafts(attachments, vm)
        if (showProgress && followingLatest && text.isEmpty() && attachments.isEmpty() && resource == null &&
            !bot.offline && !bot.needsLogin && !bot.busy && !state.connecting && bot.syncIssue == null &&
            !awaiting && bot.liveReply == null && pending.isEmpty() && (!state.directGateway || "chat" in bot.capabilities)) {
            ProgressSuggestion(ongoing, activeWorks.any { it.inputQuestion.isNotBlank() }) { inserted = it; vm.draft(it) }
        }
        inserted?.let { hint ->
            removeSuggestion(text, hint)?.let { remaining ->
                TextButton(onClick = { inserted = null; vm.draft(remaining) }) { Text("撤回建议") }
            }
        }
        if (state.directGateway && "chat" !in bot.capabilities) Text("当前网关未开放消息发送。", Modifier.padding(16.dp))
        else Composer(text, attachments, "attachments" in bot.capabilities, !state.connecting && !bot.busy && !bot.needsLogin && bot.selected != null,
            canPickResource = "nativeResources" in bot.capabilities, hasResource = resource != null, onPickResource = { vm.navigate(Destination.ResourcePicker) },
            onChange = { value ->
                if (inserted?.let { removeSuggestion(value, it) == null } == true) inserted = null
                vm.draft(value)
            }, onSend = { inserted = null; followingLatest = true; vm.send(text) }, onFiles = { vm.addAttachments(it) }, onDictate = vm::dictate, onVoiceStart = vm::beginDictation, onVoiceError = vm::shareError)
    }
}

@Composable internal fun ProgressSuggestion(count: Int, needsInput: Boolean, draft: (String) -> Unit) {
    val question = when {
        needsInput -> "现在有哪些事情需要我补充信息？"
        count == 1 -> "正在处理的那件事进展怎么样了？"
        else -> "正在处理的几件事分别进展怎么样了？"
    }
    SuggestionChip(onClick = { draft(question) }, label = { Text(question) },
        icon = { Icon(Icons.Outlined.Edit, "填入草稿", Modifier.size(16.dp)) },
        modifier = Modifier.padding(horizontal = 16.dp))
}

internal fun String.limitChatDraft(): String =
    if (length <= 4000) this else take(4000).dropLastWhile(Char::isHighSurrogate)

@Composable private fun Composer(text: String, attachments: List<AttachmentDraft>, canAttach: Boolean, enabled: Boolean,
    canPickResource: Boolean, hasResource: Boolean, onPickResource: () -> Unit, onChange: (String) -> Unit, onSend: () -> Unit,
    onFiles: (List<android.net.Uri>) -> Unit, onDictate: (String) -> Unit, onVoiceStart: () -> Unit, onVoiceError: (String) -> Unit) {
    var tooLong by remember { mutableStateOf(false) }
    LaunchedEffect(text) { if (text.isBlank()) tooLong = false }
    var attachmentMenu by remember { mutableStateOf(false) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(8), onFiles)
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), onFiles)
    val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(onDictate)
    }
    fun startVoice() {
        attachmentMenu = false
        onVoiceStart()
        try {
            dictate.launch(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "说完后可以编辑，再发送")
            })
        } catch (_: android.content.ActivityNotFoundException) {
            onVoiceError("手机尚未安装语音识别服务，可使用键盘的语音输入。")
        }
    }
    val hasMessage = text.isNotBlank() || attachments.isNotEmpty() || hasResource
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    val edge by animateColorAsState(if (focused && enabled) colors.primary else colors.outlineVariant, tween(150), label = "消息输入边缘")
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Surface(shape = RoundedCornerShape(26.dp), color = colors.surface, border = BorderStroke(1.dp, edge)) {
            Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.Bottom) {
                if (hasMessage || canPickResource || canAttach) Box {
                    IconButton(onClick = { attachmentMenu = true }, enabled = enabled, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Add, if (canPickResource) "添加附件或项目卡片" else "添加图片或文件")
                    }
                    DropdownMenu(attachmentMenu, { attachmentMenu = false }) {
                        if (hasMessage) DropdownMenuItem(text = { Text("语音输入") }, onClick = ::startVoice)
                        if (canPickResource) DropdownMenuItem(text = { Text(if (hasResource) "更换项目卡片" else "项目卡片") }, onClick = { attachmentMenu = false; onPickResource() })
                        if (canAttach) DropdownMenuItem(text = { Text("选择图片") }, enabled = attachments.size < 8, onClick = { attachmentMenu = false; photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                        if (canAttach) DropdownMenuItem(text = { Text("选择文件") }, enabled = attachments.size < 8, onClick = { attachmentMenu = false; files.launch(arrayOf("*/*")) })
                    }
                }
                BasicTextField(state = rememberBoundTextField(text) { value ->
                    val limited = value.limitChatDraft()
                    tooLong = limited.length < value.length
                    onChange(limited)
                },
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 11.dp)
                        .semantics { contentDescription = "消息输入框" }, lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6), interactionSource = interactions,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorator = { inner ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            if (text.isEmpty()) Text("说点什么…", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            inner()
                        }
                    })
                val action = if (hasMessage) Mark.Assistant else Mark.Microphone
                FilledIconButton(onClick = if (hasMessage) onSend else ::startVoice,
                    enabled = enabled && (!hasResource || canPickResource) && attachments.all { it.uploaded != null },
                    modifier = Modifier.size(48.dp).semantics { if (!hasMessage) contentDescription = "语音输入" },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = action.accent,
                        contentColor = action.onAccent, disabledContainerColor = Color.Transparent,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                    if (hasMessage) Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "发送消息", modifier = Modifier.size(21.dp))
                    else MarkIcon(Mark.Microphone, Modifier.size(21.dp), LocalContentColor.current)
                }
            }
        }
        if (tooLong || text.length >= 3600) Text(if (tooLong) "已保留前 4000 字，可以继续编辑。" else "${text.length} / 4000",
            Modifier.align(Alignment.End).padding(top = 4.dp, end = 12.dp), style = MaterialTheme.typography.labelSmall,
            color = if (tooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun ChatResourceCard(ref: ResourceRef, title: String, open: (ResourceRef) -> Unit) {
    Surface(onClick = { open(ref) }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface, border = shadowCardBorder()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MarkTile(when (ref.projectId) { "life" -> Mark.Life; "foliant" -> Mark.Investment; else -> Mark.Library })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val project = when (ref.projectId) { "life" -> "生活"; "foliant" -> "投资"; else -> "资料" }
                Text(project + if (title.isNotBlank() && title != ref.label) " · ${ref.label}" else "",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(title.ifBlank { ref.label }, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "查看详情", tint = MaterialTheme.colorScheme.outline)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun MessageBubble(text: String, own: Boolean, caption: String, attachments: List<Attachment>, vm: BotViewModel, messageId: String? = null, companionVoice: Boolean = false,
    resourceRef: ResourceRef? = null, resourceTitle: String = "", canQuote: Boolean = false, ask: (() -> Unit)? = null,
    redraft: (() -> Unit)? = null) {
    val clipboard = LocalClipboard.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var actions by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Column(Modifier.align(if (own) Alignment.TopEnd else Alignment.TopStart).widthIn(max = maxWidth * if (own) .86f else 1f),
            horizontalAlignment = if (own) Alignment.End else Alignment.Start) {
            resourceRef?.let {
                ChatResourceCard(it, resourceTitle, vm::openResource)
                if (text.isNotBlank() || attachments.isNotEmpty()) Spacer(Modifier.height(8.dp))
            }
            attachments.forEach { attachment ->
                AttachmentCard(attachment, vm) { vm.previewAttachment(attachment) }
                Spacer(Modifier.height(6.dp))
            }
            if (text.isNotBlank()) {
                val press = Modifier.pointerInput(text, haptic) {
                    detectTapGestures(onLongPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        actions = true
                    })
                }
                    .semantics { onLongClick("消息操作") { actions = true; true } }
                if (own) OutgoingMessageText(text, press)
                else MarkdownText(text, press.padding(horizontal = 4.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 27.sp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (caption.isNotBlank()) Text(caption, Modifier.weight(1f, fill = false).padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box {
                    if (!own || text.isBlank()) IconButton(onClick = { actions = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.MoreVert, "消息操作", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(actions, { actions = false }) {
                        if (ask != null) DropdownMenuItem(text = { Text("只读追问与依据") }, onClick = { actions = false; ask() })
                        if (redraft != null) DropdownMenuItem(text = { Text("重新编辑") }, onClick = { actions = false; redraft() })
                        if (canQuote && messageId != null && text.isNotBlank()) DropdownMenuItem(text = { Text("引用到草稿") },
                            onClick = { actions = false; vm.quoteMessage(messageId, own) })
                        if (!own && messageId != null && companionVoice) DropdownMenuItem(text = { Text("伙伴音色 · 播放或接续") }, onClick = { actions = false; vm.companionVoice(messageId) })
                        if (!own && companionVoice) DropdownMenuItem(text = { Text("停止各设备伙伴语音") }, onClick = { actions = false; vm.interruptCompanionVoice() })
                        if (!own && text.isNotBlank()) DropdownMenuItem(text = { Text("手机朗读") }, onClick = { actions = false; vm.speak(text, messageId) })
                        if (messageId != null && text.isNotBlank()) DropdownMenuItem(text = { Text("存入我的资料") }, onClick = { actions = false; vm.collectMessage(messageId, own) })
                        if (text.isNotBlank()) DropdownMenuItem(text = { Text("选择文字") }, onClick = { actions = false; selecting = true })
                        DropdownMenuItem(text = { Text("复制全文") }, onClick = {
                            val content = listOf(text, resourceRef?.let { resourceTitle.ifBlank { it.label } }.orEmpty(),
                                attachments.joinToString("\n") { it.name }).filter(String::isNotBlank).joinToString("\n")
                            actions = false
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("消息全文", content)))
                                if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "已复制全文", Toast.LENGTH_SHORT).show()
                            }
                        })
                    }
                }
            }
        }
    }
    if (selecting) ModalBottomSheet(onDismissRequest = { selecting = false }, sheetGesturesEnabled = false,
        sheetState = rememberExpandedSheetState(),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("选择文字", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { selecting = false }) { Text("完成") }
            }
            SelectionContainer {
                Text(text, Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable private fun OutgoingMessageText(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp),
        color = outgoingBubble,
        contentColor = outgoingText,
    ) {
        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp))
    }
}
