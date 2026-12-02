package com.shadow.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable internal fun PersonalLibraryScreen(
    onDiscuss: (String) -> Unit,
    incomingText: String? = null,
    onIncomingHandled: (String) -> Unit = {},
) {
    PersonalLibraryContent(viewModel(), onDiscuss, incomingText, onIncomingHandled)
}

@Composable internal fun PersonalLibraryContent(vm: PersonalLibraryViewModel, onDiscuss: (String) -> Unit,
    incomingText: String?, onIncomingHandled: (String) -> Unit) {
    LaunchedEffect(vm) { vm.load() }
    val handled by rememberUpdatedState(onIncomingHandled)
    val draft = vm.editor
    LaunchedEffect(incomingText, vm.ready, draft?.note?.id) {
        if (incomingText != null) vm.receive(incomingText) { handled(incomingText) }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importFile) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let(vm::exportFile) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<PersonalNote?>(null) }
    var excerpt by remember { mutableStateOf<String?>(null) }

    var sites by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var readingId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val reading = vm.notes.find { it.id == readingId }
    fun discuss(note: PersonalNote) {
        val text = note.asText()
        if (text.length <= 4000) onDiscuss(text) else excerpt = text
    }
    if (sites && draft == null && incomingText == null) {
        fun closeSites() {
            sites = false
            vm.load()
        }
        androidx.activity.compose.BackHandler { closeSites() }
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick = ::closeSites, modifier = Modifier.padding(start = 12.dp)) { Text("返回笔记") }
            vm.notice?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            PersonalSites(vm.store, vm::showNotice)
        }
        return
    }

    val toRemove = remove
    if (toRemove != null) AlertDialog(onDismissRequest = { remove = null }, title = { Text("移除笔记？") },
        text = { Text("“${toRemove.title}”将从本机资料库移除。") },
        confirmButton = { TextButton(onClick = { vm.remove(toRemove); remove = null }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    val selectedText = excerpt
    if (selectedText != null) AlertDialog(onDismissRequest = { excerpt = null }, title = { Text("选择带给助手的片段") },
        text = {
            ShadowTextField(selectedText, { excerpt = it }, label = { Text("草稿内容") },
                supportingText = { Text("${selectedText.length} / 4000") }, maxLines = 7)
        },
        confirmButton = { TextButton(onClick = { excerpt = null; onDiscuss(selectedText) },
            enabled = selectedText.isNotBlank() && selectedText.length <= 4000) { Text("加入草稿") } },
        dismissButton = { TextButton(onClick = { excerpt = null }) { Text("取消") } })

    Column(Modifier.fillMaxSize()) {
        vm.notice?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (!vm.ready) {
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else TextButton(onClick = vm::load, modifier = Modifier.padding(horizontal = 14.dp)) { Text("重新读取资料") }
        } else if (draft != null) {
            if (incomingText != null && (draft.original != null || draft.note.body != incomingText)) {
                Text("还有一段待收录的文字，完成当前编辑后即可继续。", Modifier.padding(horizontal = 20.dp))
            }
            PersonalNoteEditor(draft, vm.busy, vm::edit, vm::save, vm::discard)
        } else if (reading != null && incomingText == null) {
            androidx.activity.compose.BackHandler { readingId = null }
            PersonalNoteReader(reading, vm.busy, { readingId = null }, { vm.edit(LibraryEditor(reading, reading)) },
                { discuss(reading) }, vm::showNotice)
        } else {
            if (incomingText != null && vm.notice != null && !vm.busy) {
                TextButton(onClick = { vm.receive(incomingText) { handled(incomingText) } }) { Text("重新接收文字") }
            }
            val results = remember(vm.notes, query) { vm.notes.filter { it.matches(query) } }
            LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("资料架", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                        Button(onClick = { vm.edit(LibraryEditor.new()) }, enabled = !vm.busy) { Text("新建笔记") }
                        Box {
                            IconButton(onClick = { menu = true }, enabled = !vm.busy) { Icon(Icons.Outlined.MoreVert, "资料文件") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text("导入 JSON 文件") }, onClick = {
                                    menu = false; importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                                })
                                DropdownMenuItem(text = { Text("导出明文 JSON") }, enabled = vm.notes.isNotEmpty(), onClick = {
                                    menu = false; exporter.launch("shadow-personal-library.json")
                                })
                            }
                        }
                    }
                }
                item {
                    val links = remember(vm.notes) { vm.notes.count { personalSiteAddress(it.body) != null } }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShadowFilterChip(true, {}, label = { Text("全部资料 ${vm.notes.size}") })
                        ShadowFilterChip(false, { sites = true }, label = { Text("我的站点 $links") })
                    }
                    if (vm.notes.isNotEmpty()) ShadowSearchBar(query, { query = it }, "搜索标题或正文")
                }
                if (results.isEmpty()) item {
                    Text(if (vm.notes.isEmpty()) "在这里记下想法、收藏片段，或导入已有笔记。资料会加密保存在本机。"
                        else "没有找到匹配的笔记。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(results, key = { it.id }) { note ->
                    PersonalNoteCard(note, vm.busy, onRead = { readingId = note.id }, onEdit = { vm.edit(LibraryEditor(note, note)) }, onDiscuss = { discuss(note) }, onRemove = { remove = note }, onNotice = vm::showNotice)
                }
            }
        }
    }
}

@Composable private fun PersonalNoteCard(note: PersonalNote, busy: Boolean, onRead: () -> Unit, onEdit: () -> Unit, onDiscuss: () -> Unit, onRemove: () -> Unit, onNotice: (String) -> Unit) {
    val context = LocalContext.current
    val address = remember(note.body) { personalSiteAddress(note.body) }
    var menu by remember { mutableStateOf(false) }
    ShadowCard(onClick = onRead.takeUnless { busy }, padding = 16.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (address != null) Text(address.host, style = MaterialTheme.typography.labelLarge, color = Mark.Library.ink)
                Text(note.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val preview = if (address == null) note.body else address.rawPath.orEmpty().takeUnless { it == "/" }.orEmpty()
                if (preview.isNotBlank() && preview != note.title) Text(preview, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Box {
                IconButton(onClick = { menu = true }, enabled = !busy) { Icon(Icons.Outlined.MoreVert, "${note.title}的操作") }
                DropdownMenu(menu, { menu = false }) {
                    if (address != null) DropdownMenuItem(text = { Text("打开网站") }, onClick = {
                        menu = false; openPersonalSite(context, address, onNotice)
                    })
                    DropdownMenuItem(text = { Text("编辑笔记") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("加入助手草稿") }, onClick = { menu = false; onDiscuss() })
                    DropdownMenuItem(text = { Text("移除笔记") }, onClick = { menu = false; onRemove() })
                }
            }
        }
    }
}

@Composable private fun PersonalNoteReader(note: PersonalNote, busy: Boolean, back: () -> Unit, edit: () -> Unit,
    discuss: () -> Unit, notice: (String) -> Unit) {
    val context = LocalContext.current
    val address = remember(note.body) { personalSiteAddress(note.body) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TextButton(onClick = back) { Text("返回资料架") }
            Text(address?.host ?: "本机笔记", color = Mark.Library.ink, style = MaterialTheme.typography.labelLarge)
            SelectionContainer { Text(note.title, style = MaterialTheme.typography.headlineMedium) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SelectionContainer { Text(note.body, style = MaterialTheme.typography.bodyLarge) }
            if (address != null) Button({ openPersonalSite(context, address, notice) }) { Text("打开网站") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistantAction("编辑笔记", edit, enabled = !busy)
            AssistantAction("加入助手草稿", discuss, enabled = !busy)
        }
    }
}

@Composable private fun PersonalNoteEditor(draft: LibraryEditor, busy: Boolean, onChange: (LibraryEditor) -> Unit,
    onSave: (LibraryEditor) -> Unit, onDiscard: () -> Unit) {
    val note = draft.note
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (draft.original == null) "新建笔记" else "编辑笔记", style = MaterialTheme.typography.headlineSmall)
        ShadowTextField(note.title, { if (it.length <= PersonalLibraryFile.maxTitle) onChange(draft.copy(note = note.copy(title = it))) },
            enabled = !busy, label = { Text("标题") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ShadowTextField(note.body, { if (it.length <= PersonalLibraryFile.maxBody) onChange(draft.copy(note = note.copy(body = it))) },
            enabled = !busy, label = { Text("正文") }, minLines = 6, maxLines = 12, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("${note.body.length} / ${PersonalLibraryFile.maxBody}") })
        Button(onClick = { onSave(draft) }, enabled = !busy && note.title.isNotBlank() && note.body.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("保存笔记") }
        TextButton(onClick = onDiscard, enabled = !busy) { Text("放弃编辑") }
    }
}
