package com.shadow.app.life

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

@Composable
internal fun LifeLibraryPage(
    host: ComponentActivity, owner: ProductSession, id: String, article: LifeArticle, editor: LifeLibraryEditor,
    openOriginal: (String) -> Unit, refresh: () -> Unit,
) {
    val ownerKey = libraryOwnerKey(owner, id)
    var ready by remember(ownerKey) { mutableStateOf(false) }
    var capabilities by remember(ownerKey) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(ownerKey) {
        editor.bind(ownerKey)
        ready = true
        try {
            capabilities = readLifeApi(host.application as ShadowApp, owner, "/api/capabilities") { stream ->
                val data = stream.readLifeJson()
                check(data.getString("subject_id") == owner.subjectId)
                val list = data.getJSONArray("capabilities")
                (0 until list.length()).map { list.getJSONObject(it).getString("name") }.toSet()
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { capabilities = emptySet() }
    }
    if (!ready) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val parts = remember(article.text) { libraryParts(article.text.orEmpty()) }
    val list = rememberLazyListState()
    val uiScope = rememberCoroutineScope()
    val request = editor.commandId
    val draft = editor.draft
    val canNote = LibraryAction.Note.capability in capabilities
    val canMark = LibraryAction.Position.capability in capabilities
    val review = { editor.reset(); refresh() }
    if (request != null) {
        var receipt by remember(request) { mutableStateOf<JournalSubmission?>(null) }
        var checked by remember(request) { mutableStateOf(false) }
        var readError by remember(request) { mutableStateOf(false) }
        LaunchedEffect(request, ownerKey) {
            editor.observe(owner, request).catch { readError = true }.collect { receipt = it; checked = true }
        }
        val value = receipt
        Column(Modifier.safeDrawingPadding().fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("生活资料", style = MaterialTheme.typography.labelLarge)
            when {
                value != null -> {
                    Text(value.message, style = MaterialTheme.typography.titleLarge)
                    if (value.status == JournalStatus.COMMITTED || value.conflict || value.canCorrect)
                        Button(onClick = review) { Text("重新读取资料") }
                    else OutlinedButton(onClick = { editor.retry(owner, request) }, enabled = !editor.busy) { Text("按原请求重试") }
                }
                readError -> Text("暂时无法读取本账号的同步记录。")
                !checked || editor.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> {
                    Text("本机没有这次请求的记录。")
                    OutlinedButton(onClick = review) { Text("重新打开资料") }
                }
            }
            editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = host::finish) { Text("返回") }
        }
        return
    }
    if (draft != null) {
        BackHandler { editor.reset() }
        if (draft.revision != article.revision) {
            Column(Modifier.safeDrawingPadding().padding(20.dp)) {
                Text("这条资料已更新到修订 ${article.revision}。")
                TextButton(onClick = review) { Text("查看当前内容") }
            }
        } else {
            LibraryWriteForm(draft, editor::change, editor::reset, {
                editor.submit(owner, id, article, capabilities, draft)
            }, editor.error, draft.action.capability in capabilities)
        }
        return
    }
    LazyColumn(Modifier.safeDrawingPadding().fillMaxSize(), state = list, contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(key = "heading") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = host::finish) { Text("返回") }
                Text("生活资料 · 修订 ${article.revision}", style = MaterialTheme.typography.labelLarge)
                Text(article.title, style = MaterialTheme.typography.headlineMedium)
                LifeRecordDiscussion(host, owner, ResourceRef("life.library_item", id))
                article.url?.let { SelectionContainer { Text(it) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (LibraryAction.Revise.capability in capabilities && article.tags != null) OutlinedButton(onClick = {
                        editor.change(LibraryEdit(LibraryAction.Revise, article.revision, title = article.title,
                            text = article.text.orEmpty(), url = article.url.orEmpty()))
                    }) { Text("修订资料") }
                    if (canNote) TextButton(onClick = { editor.change(LibraryEdit(LibraryAction.Note, article.revision)) }) { Text("写笔记") }
                }
                article.reading?.let { position ->
                    Text("已读 ${position.percent}% · 修订 ${position.revision}", style = MaterialTheme.typography.bodySmall)
                    if (position.revision == article.revision && parts.isNotEmpty()) {
                        val offset = position.offset ?: (article.text.orEmpty().length * position.progress).toInt()
                        val index = parts.indexOfLast { it.offset <= offset }.coerceAtLeast(0)
                        TextButton(onClick = { uiScope.launch { list.scrollToItem(index + 1) } }) { Text("继续阅读") }
                    }
                }
                if (canMark && parts.isEmpty()) TextButton(onClick = {
                    editor.submit(owner, id, article, capabilities, LibraryEdit(LibraryAction.Position, article.revision))
                }) { Text("标为读完") }
                editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        itemsIndexed(parts, key = { _, part -> "text-${part.offset}" }) { index, part ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SelectionContainer { Text(part.text) }
                val end = part.offset + part.text.length
                Row {
                    if (canNote) TextButton(onClick = {
                        editor.change(LibraryEdit(LibraryAction.Note, article.revision, part.offset, end))
                    }) { Text("为这段写笔记") }
                    if (canMark) TextButton(onClick = {
                        editor.submit(owner, id, article, capabilities, LibraryEdit(LibraryAction.Position, article.revision, part.offset, end))
                    }) { Text(if (index == parts.lastIndex) "标为读完" else "记到这里") }
                }
            }
        }
        items(article.originals, key = { "asset-${it.id}" }) { asset ->
            OutlinedButton(onClick = { openOriginal(asset.id) }) {
                Text("查看原件 · ${asset.mime} · ${(asset.bytes + 1023) / 1024} KB")
            }
        }
        if (article.notes.isNotEmpty()) item { Text("阅读笔记", style = MaterialTheme.typography.titleMedium) }
        items(article.notes, key = { "note-${it.id}" }) { note ->
            Column {
                note.revision?.let { Text("修订 $it", style = MaterialTheme.typography.labelMedium) }
                SelectionContainer { Text(note.text) }
            }
        }
    }
}

@Composable
private fun LibraryWriteForm(
    draft: LibraryEdit, change: (LibraryEdit) -> Unit, back: () -> Unit,
    save: () -> Unit, error: String?, enabled: Boolean,
) {
    LazyColumn(Modifier.safeDrawingPadding().fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TextButton(onClick = back) { Text("返回资料") } }
        item { Text(draft.action.title, style = MaterialTheme.typography.headlineMedium) }
        item { Text("修订 ${draft.revision}", style = MaterialTheme.typography.labelMedium) }
        if (draft.action == LibraryAction.Revise) {
            item { OutlinedTextField(draft.title, { change(draft.copy(title = it)) }, Modifier.fillMaxWidth(), label = { Text("标题") }, singleLine = true) }
            item { OutlinedTextField(draft.text, { change(draft.copy(text = it)) }, Modifier.fillMaxWidth(), label = { Text("正文") }, minLines = 4, maxLines = 12) }
            item { OutlinedTextField(draft.url, { change(draft.copy(url = it)) }, Modifier.fillMaxWidth(), label = { Text("链接") }, singleLine = true) }
        }
        item { OutlinedTextField(draft.note, { change(draft.copy(note = it)) }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 8,
            label = { Text(if (draft.action == LibraryAction.Revise) "修订说明（选填）" else "笔记内容") }) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        item { Button(onClick = save, enabled = enabled) { Text("保存") } }
    }
}
