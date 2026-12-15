package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.bot.MessageContextPage
import com.shadow.bot.ResourceRef
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun MessageContextScreen(state: ScreenState, vm: BotViewModel, onBack: () -> Unit, list: LazyListState) {
    val page = state.bot.messageContext
    if (page == null) {
        Column {
            ContextTopBar(onBack)
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.bot.contextBusy) { BusyMark(Mark.Assistant, 28.dp); Text("正在定位消息…") }
                else Text(state.bot.contextError ?: "历史内容已更新，请返回搜索后重新定位。")
            }
        }
        return
    }
    MessageContextView(page, state.bot.searchQuery, state.bot.contextBusy, state.bot.offline || state.bot.syncIssue != null,
        vm::moreMessageContext, vm::resetMessageContext, vm::openResource, onBack, list, vm::previewAttachment,
        onChat = { vm.navigate(Destination.Chat) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ContextTopBar(onBack: (() -> Unit)?, scroll: TopAppBarScrollBehavior? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    ShadowTopAppBar(title = { Text("消息前后文") }, navigationIcon = {
        if (onBack != null) IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回搜索")
        }
    }, actions = actions, scrollBehavior = scroll)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun MessageContextView(page: MessageContextPage, query: String, busy: Boolean, offline: Boolean,
    onMore: (Boolean) -> Unit, onReset: () -> Unit, onResource: (ResourceRef) -> Unit, onBack: (() -> Unit)? = null,
    retainedList: LazyListState? = null, onAttachment: ((com.shadow.bot.Attachment) -> Unit)? = null,
    onChat: (() -> Unit)? = null) {
    val list = retainedList ?: rememberLazyListState()
    val scope = rememberCoroutineScope()
    val anchorIndex = page.items.indexOfFirst { it.id == page.anchor.id && it.role == page.anchor.role }
    // The initial jump is keyed by identity, not by page size or background refresh.
    if (retainedList == null) LaunchedEffect(page.entryId, page.anchor) { if (anchorIndex >= 0) list.scrollToItem(anchorIndex + 1) }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)) {
        ContextTopBar(onBack, scroll) {
            if (onChat != null) TextButton(onClick = onChat) { Text("打开对话") }
            IconButton(onClick = { scope.launch { list.animateScrollToItem(anchorIndex + 1) } }, enabled = anchorIndex >= 0) {
                Box(Modifier.fillMaxSize().semantics { contentDescription = "定位消息" }, contentAlignment = Alignment.Center) {
                    MarkIcon(Mark.Travel, tint = LocalContentColor.current)
                }
            }
            ShadowRefreshButton("重新读取消息", enabled = !busy && !offline, onClick = onReset)
        }
        if (offline) Text("当前未连接，恢复后会核对历史内容。", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.labelSmall)
        Box(Modifier.fillMaxWidth().height(2.dp)) { if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "older") {
                if (page.before != null && page.items.size < 600) TextButton(onClick = { onMore(true) }, enabled = !busy && !offline) { Text("更早的消息") }
                else if (page.before == null) Text("已到聊天开头", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(page.items, key = { _, message -> "${message.role}:${message.id}" }) { index, message ->
                val anchor = message.id == page.anchor.id && message.role == page.anchor.role
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val day = dayLabel(message.at)
                    if (index == 0 || dayLabel(page.items[index - 1].at) != day) Text(day, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ShadowCard(padding = 12.dp, highlight = Mark.Assistant.takeIf { anchor }) {
                            Text("${if (message.role == "user") "你" else message.personaName.ifBlank { "伙伴" }} · ${time(message.at)}${if (anchor) " · 定位消息" else ""}", style = MaterialTheme.typography.labelSmall)
                            if (message.text.isNotBlank()) SearchMessageText(message.text, query)
                            message.resourceRef?.let { ChatResourceCard(it, message.resourceTitle, onResource) }
                            message.attachments.forEach { attachment ->
                                if (onAttachment != null) AttachmentCard(attachment) { onAttachment(attachment) }
                                else Text("附件 · ${attachment.name}", style = MaterialTheme.typography.bodySmall)
                            }
                    }
                }
            }
            item(key = "newer") {
                if (page.after != null && page.items.size < 600) TextButton(onClick = { onMore(false) }, enabled = !busy && !offline) { Text("后面的消息") }
                else if (page.after == null) Text("已到本次读取的末尾", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (page.items.size >= 600) Text("本次已展示 600 条，可重新读取定位消息，或返回搜索其他内容。", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
