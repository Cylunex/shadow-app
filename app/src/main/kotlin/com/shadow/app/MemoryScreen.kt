package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp

@Composable internal fun MemoryScreen(state: ScreenState, vm: BotViewModel) {
    val browser = state.bot.memoryBrowser
    val detail = browser.detail
    val browsing = "memoryBrowse" in state.bot.capabilities
    val kinds = linkedMapOf("" to "全部类型", "episode" to "共同经历", "preference" to "偏好", "profile" to "个人资料", "thread" to "持续话题", "relationship" to "相处关系", "play" to "虚构情境")
    var query by remember(browser.query) { mutableStateOf(browser.query) }
    var kindMenu by remember { mutableStateOf(false) }
    var collapsed by remember(state.bot.selected, browser.query, browser.kind) { mutableStateOf(emptySet<String>()) }
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = remember(browser.query, browser.kind, browser.revision) { LazyListState() }
    val detailState = rememberLazyListState()
    var action by remember(detail?.item?.id) { mutableStateOf("") }
    var correction by remember(detail?.item?.id) { mutableStateOf(detail?.item?.text.orEmpty()) }
    Column(Modifier.fillMaxSize()) {
        if (detail == null && browsing) Column(Modifier.padding(horizontal = 20.dp)) {
            ShadowSearchBar(query, { query = it.take(200) }, "搜索全部有效记忆",
                onSubmit = { vm.searchMemories(query, browser.kind) }, onClear = { query = ""; vm.searchMemories("", browser.kind) })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box {
                    TextButton(onClick = { kindMenu = true }) {
                        Text(kinds[browser.kind]?.takeIf { browser.kind.isNotEmpty() }?.let { "类型 · $it" } ?: "全部类型")
                        Icon(Icons.Outlined.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = kindMenu, onDismissRequest = { kindMenu = false }) {
                        kinds.forEach { (kind, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { kindMenu = false; keyboard?.hide(); vm.searchMemories(query, kind) }) }
                    }
                }
                if (browser.kind.isNotEmpty()) TextButton(onClick = { keyboard?.hide(); vm.searchMemories(query, "") }) { Text("清除类型") }
            }
        }
        val memoryItems: LazyListScope.() -> Unit = {
        if (browser.loading && (detail != null || !browsing)) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        browser.error?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClick = vm::reloadMemories, enabled = !browser.loading) { Text("重新读取") } } }
        if (detail != null) {
            item {
                ShadowCard(Modifier.shadowExpansion(), padding = 16.dp) {
                    Text(kinds[detail.item.kind] ?: "记忆", style = MaterialTheme.typography.labelLarge, color = Mark.Assistant.ink)
                    SelectionContainer { Text(detail.item.text, style = MaterialTheme.typography.titleLarge) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("correct" to "更正", "quiet" to "少提", "forget" to "遗忘").forEach { (value, label) ->
                            ShadowFilterChip(action == value, { action = value }, label = { Text(label) })
                        }
                    }
                    if (action == "correct") ShadowTextField(correction, { correction = it.take(2000) }, label = { Text("改成什么") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                    if (action == "quiet") Text("保留这段记忆，减少主动提及；你明确问起时仍可回忆。", style = MaterialTheme.typography.bodySmall)
                    if (action == "forget") Text("停止使用这条记忆及相关来源和衍生内容，同一来源的其他记忆也可能受影响；已有业务记录不删除。", style = MaterialTheme.typography.bodySmall)
                    if (action.isNotEmpty()) Button(onClick = { vm.editMemory(detail.item, "memory.$action", correction) }, enabled = !state.bot.busy && (action != "correct" || correction.isNotBlank()),
                        colors = if (action == "forget") ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                            else ButtonDefaults.buttonColors()) {
                        Text(when (action) { "correct" -> "保存更正"; "quiet" -> "以后少提"; else -> "遗忘相关内容" })
                    }
                    TextButton(onClick = vm::closeMemory) { Text("收起详情") }
                }
            }
            item { Text("原始依据 · ${detail.sources.size}", style = MaterialTheme.typography.titleMedium) }
            if (detail.sources.isEmpty()) item { Text("这条记忆暂无可回查的来源。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(detail.sources, key = { it.id }) { source ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EvidenceExcerpt(source.at, source.text)
                    if (source.truncated) Text("来源较长，仅展示前 4000 字。", style = MaterialTheme.typography.labelSmall)
                }
            }
        } else {
            if (browser.loaded && !browser.loading && browser.error == null && browser.items.isEmpty()) item {
                ShadowEmptyState(Mark.Assistant, if (browser.query.isNotEmpty() || browser.kind.isNotEmpty())
                    "没有找到相关记忆，试试其他关键词或类型。" else "暂时没有可显示的记忆。")
            }
            val sections = if (browser.query.isNotBlank()) mapOf(null to browser.items) else browser.items.groupBy {
                kinds[it.kind] ?: "记忆"
            }
            for ((section, group) in sections) {
                if (section != null) {
                    val openGroup = section !in collapsed
                    item(key = "kind:$section") {
                        AssistantGroupHeading("$section · 已载入 ${group.size} 条", Mark.Assistant.ink, openGroup) {
                            collapsed = if (openGroup) collapsed + section else collapsed - section
                        }
                    }
                    if (!openGroup) continue
                }
                items(group, key = { "memory:${it.id}" }) { memory ->
                    val inspect = "memoryActions" in state.bot.capabilities
                    ShadowCard(padding = 16.dp, onClick = if (inspect) ({ vm.inspectMemory(memory.id) }) else null) {
                        if (section == null) Text(kinds[memory.kind] ?: "记忆", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SearchMessageText(memory.text, browser.query)
                        if (inspect) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("来源与修改", style = MaterialTheme.typography.labelMedium, color = Mark.Assistant.ink)
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp), tint = Mark.Assistant.ink)
                        }
                    }
                }
            }
            if (!browsing) item { Text("当前服务显示最近 100 条有效记忆；升级服务后可搜索和翻页。", style = MaterialTheme.typography.labelSmall) }
            else if (browser.loaded) item {
                if (browser.items.isNotEmpty() || browser.next != null) Text(
                    "已显示 ${browser.items.size} 条${if (browser.next == null) "，已全部加载" else ""}",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (browser.next != null && browser.items.size < 600) TextButton(onClick = vm::moreMemories, enabled = !browser.loading && browser.error == null) { Text("加载更多记忆") }
                if (browser.next != null && browser.items.size >= 600) Text("已达本次浏览上限，请用关键词或类型缩小范围。", style = MaterialTheme.typography.bodySmall)
            }
        }
        }
        val canRefresh = detail == null && browsing && !state.bot.needsLogin && !state.connecting && !state.bot.busy
        ShadowRefresh(detail == null && browsing && browser.loading, vm::reloadMemories, "刷新记忆",
            Modifier.weight(1f).fillMaxWidth(), enabled = canRefresh) {
            LazyColumn(Modifier.fillMaxSize(), state = if (detail == null) listState else detailState, contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp), content = memoryItems)
        }
    }
}
