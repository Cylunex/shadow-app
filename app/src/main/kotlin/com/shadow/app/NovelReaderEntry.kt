package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.bot.NovelContents
import com.shadow.bot.NovelText
import com.shadow.bot.ProjectDirectory
import com.shadow.bot.ResourceRef
import com.shadow.bot.provides

@Composable internal fun NovelReaderEntry(state: ScreenState, vm: BotViewModel, ref: ResourceRef) {
    val directory = state.bot.projectDirectory ?: return
    if ("novelReader" !in state.bot.capabilities || !directory.nativeResources || ref.kind != "novel.book" ||
        directory.projects.none { it.provides(ref) }) return
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val online = state.bot.connected && !state.connecting && !state.bot.needsLogin && !state.bot.offline && state.bot.syncIssue == null
    key(directory.connectionId, directory.generation, directory.epoch, ref.id) {
        var open by rememberSaveable { mutableStateOf(false) }
        FilledTonalButton(onClick = { open = true }, enabled = online) { Text("阅读章节") }
        if (open) NovelReaderDialog(directory, online && lifecycle.isAtLeast(Lifecycle.State.STARTED), { open = false },
            { version, offset -> vm.novelContents(directory, ref, version, offset) },
            { version, chapter, part, hash -> vm.novelText(directory, ref, version, chapter, part, hash) })
    }
}

@Composable internal fun NovelReaderDialog(directory: ProjectDirectory, readable: Boolean, close: () -> Unit,
    contents: suspend (String?, Int) -> NovelContents,
    body: suspend (String, String, Int, String?) -> NovelText) {
    var version by rememberSaveable { mutableStateOf<String?>(null) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var chapter by rememberSaveable { mutableStateOf<String?>(null) }
    var part by rememberSaveable { mutableIntStateOf(0) }
    var hash by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val directoryScroll = key(offset) { rememberLazyListState() }
    fun select(id: String?) { chapter = id; part = 0; hash = null }
    fun back() { if (chapter == null) close() else select(null) }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::back) { Text(if (chapter == null) "返回书籍" else "返回目录") }
                }
                if (!readable) { Text("连接恢复后可继续阅读。"); return@Column }
                val selected = chapter
                val edition = version
                if (selected == null || edition == null) {
                    val read = readDomainData(directory, listOf(version, offset), revision, true) { contents(version, offset) }
                    Text("章节目录", style = MaterialTheme.typography.headlineSmall)
                    val page = read.value
                    if (page == null) { ReaderStatus(read) { revision++ }; return@Column }
                    if (page.items.isEmpty()) Text("当前版本暂无章节。", Modifier.padding(vertical = 16.dp))
                    LazyColumn(Modifier.weight(1f), state = directoryScroll) {
                        items(page.items, key = { it.id }) { item ->
                            TextButton(onClick = { version = page.version; select(item.id) }, enabled = item.readable,
                                modifier = Modifier.fillMaxWidth()) {
                                Text(item.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                if (!item.readable) Text("卷名")
                            }
                            HorizontalDivider()
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = offset > 0, onClick = { version = page.version; offset = (offset - 40).coerceAtLeast(0) }) { Text("上一页目录") }
                        Text("共 ${page.total} 项")
                        TextButton(enabled = page.next != null, onClick = { version = page.version; offset = requireNotNull(page.next) }) { Text("下一页目录") }
                    }
                } else {
                    val read = readDomainData(directory, listOf(edition, selected, part, hash), revision, true) {
                        body(edition, selected, part, hash)
                    }
                    val page = read.value
                    if (page == null) {
                        ReaderStatus(read) { if (read.status == 409) { part = 0; hash = null }; revision++ }
                        return@Column
                    }
                    val scroll = key(selected, part) { rememberLazyListState() }
                    LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text(page.title, style = MaterialTheme.typography.headlineSmall) }
                        item { SelectionContainer { Text(page.text.ifEmpty { "本章暂无正文。" }, fontSize = 19.sp, lineHeight = 32.sp) } }
                    }
                    if (page.parts > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = part > 0, onClick = { hash = page.hash; part-- }) { Text("上页正文") }
                        Text("${part + 1} / ${page.parts}")
                        TextButton(enabled = part + 1 < page.parts, onClick = { hash = page.hash; part++ }) { Text("下页正文") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = page.previous != null, onClick = { select(page.previous) }) { Text("上一章") }
                        TextButton(enabled = page.next != null, onClick = { select(page.next) }) { Text("下一章") }
                    }
                }
            }
        }
    }
}

@Composable private fun ReaderStatus(read: DomainRead<*>, retry: () -> Unit) {
    if (read.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else {
        Text(if (read.status == 413) "本章超过 4 MiB 阅读上限。" else read.error, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = retry) { Text("重新读取") }
    }
}
