package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable internal fun GrowthScreen(state: ScreenState, vm: BotViewModel) {
    val growth = state.bot.growth
    val page = growth.page?.takeIf { it.entryId == state.bot.selected }
    // The initial tab follows available material. Selections are scoped to the current persona.
    var readingChoice by rememberSaveable(state.bot.selected) { mutableStateOf<Boolean?>(null) }
    var lastPersona by rememberSaveable(state.bot.selected) { mutableStateOf<String?>(null) }
    LaunchedEffect(page?.personaId) {
        if (page != null && lastPersona != page.personaId) {
            if (lastPersona != null) readingChoice = null
            lastPersona = page.personaId
        }
    }
    val reading = readingChoice ?: (page != null && page.habits.isEmpty() && page.views.isNotEmpty())
    val habitsList = key(state.bot.selected, lastPersona) { rememberLazyListState() }
    val readingList = key(state.bot.selected, lastPersona) { rememberLazyListState() }
    val list = if (reading) readingList else habitsList
    var expanded by remember(page) { mutableStateOf<Set<Int>>(emptySet()) }
    val canRead = "growth" in state.bot.capabilities && !state.bot.needsLogin && !state.connecting
    val growthItems: LazyListScope.() -> Unit = {
        if ("growth" !in state.bot.capabilities) item { Text("当前服务尚未开放成长手记。") }
        else {
            growth.error?.let { error -> item {
                Text(error, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = vm::reloadGrowth, enabled = canRead && !growth.loading) { Text("重试") }
            } }
            if (page == null && growth.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (page == null && growth.error == null && state.bot.syncIssue != null) item { Text("连接暂时不可用，恢复后会重新读取手记。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (page == null && growth.error == null && !growth.loading && state.bot.syncIssue == null) item {
                ShadowEmptyState(Mark.Assistant, if (canRead) "暂未读取到成长手记。" else "连接伙伴后查看成长手记。")
                if (canRead) TextButton(onClick = vm::reloadGrowth) { Text("重新读取") }
            }
            if (page != null) {
                if (!reading) {
                    if (page.habits.isEmpty()) item { ShadowEmptyState(Mark.Assistant, "还没有可沿用的相处习惯。") }
                    val habits = page.habits.withIndex().groupBy { it.value.scope }.entries.sortedBy {
                        when (it.key) { "day" -> 0; "persistent" -> 2; else -> 1 }
                    }
                    for ((scope, group) in habits) {
                        item { Text(when (scope) { "day" -> "今天适用"; "persistent" -> "持续沿用"; else -> "当前适用" },
                            style = MaterialTheme.typography.titleMedium, color = Mark.Assistant.ink) }
                        items(group.size, key = { "habit:${group[it].index}" }) { offset ->
                            val (index, habit) = group[offset]
                            ShadowCard(padding = 16.dp) {
                                Text(habit.text, style = MaterialTheme.typography.bodyLarge)
                                if (habit.quote.isNotBlank()) EvidenceExcerpt("你当时说", habit.quote)
                                AssistantAction("带回聊天补充", { vm.discussGrowth(page, "habit", index) })
                            }
                        }
                    }
                } else {
                    if (page.views.isEmpty()) item { ShadowEmptyState(Mark.Library, "暂时没有可回查材料的阅读看法。") }
                    itemsIndexed(page.views, key = { index, _ -> "view:$index" }) { index, view ->
                        ShadowCard(Modifier.shadowExpansion(), padding = 16.dp) {
                            Text(if (view.maturity == "established") "有多份材料支持" else "初步看法",
                                style = MaterialTheme.typography.labelMedium, color = Mark.Library.ink)
                            Text(view.topic, style = MaterialTheme.typography.titleLarge)
                            SelectionContainer { MarkdownText(view.text, style = MaterialTheme.typography.bodyMedium) }
                            if (view.previousText.isNotBlank()) {
                                var previous by rememberSaveable { mutableStateOf(false) }
                                TextButton(onClick = { previous = !previous }) { Text(if (previous) "收起此前看法" else "查看此前看法") }
                                if (previous) SelectionContainer { MarkdownText(view.previousText, style = MaterialTheme.typography.bodyMedium) }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TextButton(onClick = { expanded = if (index in expanded) expanded - index else expanded + index }) {
                                Text(if (index in expanded) "收起阅读依据" else "查看阅读依据")
                            }
                            if (index in expanded) EvidenceExcerpt(view.sourceTitle.ifBlank { "阅读材料" }, view.evidenceQuote.ifBlank { "暂无可显示的摘录。" })
                            AssistantAction("带回聊天讨论", { vm.discussGrowth(page, "view", index) })
                        }
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (page != null) Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 12.dp, end = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BotAvatar(page.personaName, page.personaId)
                Text("${page.personaName}的手记", style = MaterialTheme.typography.headlineSmall)
            }
            Spacer(Modifier.height(12.dp))
            ShadowChipRow {
                ShadowFilterChip(!reading, { readingChoice = false }, compact = true,
                    label = { Text("相处习惯 ${page.habits.size}", style = MaterialTheme.typography.labelMedium) })
                ShadowFilterChip(reading, { readingChoice = true }, compact = true,
                    label = { Text("阅读看法 ${page.views.size}", style = MaterialTheme.typography.labelMedium) })
            }
        }
        ShadowRefresh(growth.loading, vm::reloadGrowth, "刷新成长手记", Modifier.weight(1f).fillMaxWidth(), enabled = canRead) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp), content = growthItems)
        }
    }
}
