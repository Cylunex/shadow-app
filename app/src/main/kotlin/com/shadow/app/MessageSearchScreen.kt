package com.shadow.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal fun highlightedMessage(text: String, query: String, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(text)
    if (query.isNotBlank()) {
        var start = 0
        // Literal matching, bounded even for a one-letter search in a long message.
        repeat(500) {
            val index = text.indexOf(query, startIndex = start, ignoreCase = true)
            if (index < 0) return@buildAnnotatedString
            addStyle(style, index, index + query.length)
            start = index + query.length
        }
    }
}

@Composable internal fun SearchMessageText(text: String, query: String, selectable: Boolean = true, maxLines: Int = Int.MAX_VALUE) {
    val style = SpanStyle(background = ShadowTone.Gold.accent, color = ShadowTone.Gold.onAccent,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    val annotated = remember(text, query, style) { highlightedMessage(text, query, style) }
    val content: @Composable () -> Unit = {
        Text(annotated, style = MaterialTheme.typography.bodyLarge, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
    if (selectable) SelectionContainer(content = content) else content()
}

@Composable internal fun MessageSearchScreen(state: ScreenState, vm: BotViewModel, listState: LazyListState = rememberLazyListState()) {
    if (state.directGateway && "messageHistory" !in state.bot.capabilities) {
        Box(Modifier.padding(20.dp)) { ShadowEmptyState(Mark.Assistant, "当前连接未开放历史消息搜索。") }
        return
    }
    var query by androidx.compose.runtime.saveable.rememberSaveable(state.bot.selected) { mutableStateOf(state.bot.searchQuery) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun search() { if (query.isNotBlank() && !state.bot.busy) { keyboard?.hide(); vm.searchMessages(query.trim()) } }
    Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ShadowSearchBar(query, { query = it.take(200) }, "搜索这个聊天的全部记录", autofocus = state.bot.searchQuery.isEmpty(), submitEnabled = query.isNotBlank() && !state.bot.busy, onSubmit = ::search,
            onClear = { query = ""; vm.clearMessageSearch() })
        if (query.isBlank() || query.trim() != state.bot.searchQuery) {
            val hint = if (query.isBlank()) "输入关键词，在当前聊天中查找消息。" else "点搜索或按键盘搜索键查找消息。"
            Box(Modifier.padding(top = 20.dp)) { ShadowEmptyState(Mark.Assistant, hint) }
            return@Column
        }
        if (state.bot.searchDone && state.bot.searchResults.isNotEmpty()) Text("已找到 ${state.bot.searchResults.size} 条${if (state.bot.searchCursor != null) "，可继续加载" else ""}",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!state.bot.searchDone && state.bot.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (state.bot.searchDone && state.bot.searchResults.isEmpty()) item { ShadowEmptyState(Mark.Assistant, "没有找到相关消息，试试其他关键词。") }
            items(state.bot.searchResults, key = { "${it.role}:${it.id}" }) { message ->
                val contextAvailable = "messageContext" in state.bot.capabilities
                val openContext = if (contextAvailable) Modifier.clickable(enabled = !state.bot.busy, role = Role.Button,
                    onClickLabel = "查看前后文") { keyboard?.hide(); vm.openMessageContext(message) } else Modifier
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth().then(openContext).padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${if (message.role == "user") "你" else message.personaName.ifBlank { "伙伴" }} · ${time(message.at)}",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val preview = remember(message.text, state.bot.searchQuery, contextAvailable) {
                                if (contextAvailable && (message.text.length > 80 || '\n' in message.text))
                                    com.shadow.app.life.searchExcerpt(message.text, state.bot.searchQuery)
                                else message.text
                            }
                            SearchMessageText(preview, state.bot.searchQuery, selectable = !contextAvailable, maxLines = if (contextAvailable) 4 else Int.MAX_VALUE)
                        }
                        if (contextAvailable) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.outline)
                    }
                    message.resourceRef?.let { ChatResourceCard(it, message.resourceTitle, vm::openResource) }
                    HorizontalDivider()
                }
            }
            if (state.bot.searchCursor != null) item {
                TextButton(onClick = { vm.searchMessages(state.bot.searchQuery, true) }, enabled = !state.bot.busy) { Text("更多结果") }
            }
        }
    }
}
