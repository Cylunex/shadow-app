package com.shadow.app

import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Add
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable internal fun PersonalLibraryScreen(
    onDiscuss: (String) -> Unit,
    incomingText: String? = null,
    onIncomingHandled: (String) -> Unit = {},
    onBack: (() -> Unit)? = null,
    initialNoteId: String? = null,
    initialQuery: String = "", initialSites: Boolean = false,
) {
    PersonalLibraryContent(viewModel(), onDiscuss, incomingText, onIncomingHandled, onBack, initialNoteId, initialQuery, initialSites)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PersonalLibraryContent(vm: PersonalLibraryViewModel, onDiscuss: (String) -> Unit,
    incomingText: String?, onIncomingHandled: (String) -> Unit, onBack: (() -> Unit)? = null,
    initialNoteId: String? = null, initialQuery: String = "", initialSites: Boolean = false) {
    LaunchedEffect(vm) { vm.load() }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { vm.flushDraft() }
    val handled by rememberUpdatedState(onIncomingHandled)
    val draft = vm.editor
    LaunchedEffect(incomingText, vm.ready, draft?.note?.id) {
        if (incomingText != null) vm.receive(incomingText) { handled(incomingText) }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importFile) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let(vm::exportFile) }
    var query by androidx.compose.runtime.saveable.rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var menu by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<PersonalNote?>(null) }
    var excerpt by remember { mutableStateOf<String?>(null) }
    var editorMenu by remember(draft?.note?.id) { mutableStateOf(false) }

    var sites by androidx.compose.runtime.saveable.rememberSaveable(initialSites) { mutableStateOf(initialSites) }
    var readingId by androidx.compose.runtime.saveable.rememberSaveable(initialNoteId) { mutableStateOf(initialNoteId) }
    val shelfList = rememberLazyListState()
    val reading = remember(vm.notes, readingId) { readingId?.let { id -> vm.notes.find { it.id == id } } }
    val showSites = sites && draft == null && incomingText == null
    val showReader = reading != null && draft == null && incomingText == null
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(vm.notice) {
        vm.notice?.let { snackbars.showSnackbar(it, withDismissAction = true, duration = SnackbarDuration.Short) }
    }
    fun discuss(note: PersonalNote) {
        val text = note.asText()
        if (text.length <= 4000) onDiscuss(text) else excerpt = text
    }
    var confirmDiscard by remember(draft?.note?.id) { mutableStateOf(false) }
    fun leaveEditor() {
        if (vm.busy || draft == null) return
        val dirty = draft.original?.let { it != draft.note }
            ?: (draft.note.title.isNotBlank() || draft.note.body.isNotBlank())
        if (dirty) confirmDiscard = true else vm.discard()
    }
    val goBack: (() -> Unit)? = when {
        draft != null -> ::leaveEditor
        showSites -> if (initialSites && onBack != null) onBack else ({
            sites = false
            vm.load()
        })
        showReader -> if (readingId == initialNoteId && onBack != null) onBack else ({ readingId = null })
        else -> onBack
    }
    BackHandler(draft != null || showSites || showReader) { goBack?.invoke() }
    if (draft != null && confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("放弃这次编辑？") },
        text = { Text("这次编辑中的内容将被清除。") },
        confirmButton = {
            TextButton(onClick = { confirmDiscard = false; vm.discard() }) {
                Text("放弃编辑", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
    )

    val toRemove = remove
    if (toRemove != null) AlertDialog(onDismissRequest = { remove = null }, title = { Text("移除笔记？") },
        text = { Text("“${toRemove.title}”将从本机资料库移除。") },
        confirmButton = { TextButton(onClick = { vm.remove(toRemove); remove = null }) { Text("移除", color = MaterialTheme.colorScheme.error) } },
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

    val scroll = key(showSites, showReader, draft != null) { TopAppBarDefaults.pinnedScrollBehavior() }
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ShadowTopAppBar(scrollBehavior = scroll, title = { Text(when {
                draft != null -> if (draft.original == null) "新建笔记" else "编辑笔记"
                showSites -> "我的站点"
                showReader -> "笔记"
                else -> "我的资料"
            }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (goBack != null) IconButton(onClick = goBack, enabled = draft == null || !vm.busy) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回")
                    }
                }, actions = {
                    if (draft != null) {
                        Box {
                            IconButton(onClick = { editorMenu = true }, enabled = !vm.busy) { Icon(Icons.Outlined.MoreVert, "笔记操作") }
                            DropdownMenu(editorMenu, { editorMenu = false }) {
                                DropdownMenuItem(text = { Text("放弃编辑") }, enabled = !vm.busy, onClick = {
                                    editorMenu = false
                                    leaveEditor()
                                })
                            }
                        }
                        TextButton(onClick = { vm.save(draft) },
                            enabled = vm.ready && !vm.busy && draft.note.body.isNotBlank()) { Text("保存") }
                    } else if (vm.ready && !showSites && !showReader) {
                        IconButton(onClick = { vm.edit(LibraryEditor.new()) }, enabled = !vm.busy) {
                            Icon(Icons.Outlined.Add, "新建笔记")
                        }
                        Box {
                            IconButton(onClick = { menu = true }, enabled = !vm.busy) { Icon(Icons.Outlined.MoreVert, "资料文件") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text("导入 JSON 文件") }, onClick = {
                                    menu = false
                                    importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                                })
                                DropdownMenuItem(text = { Text("导出明文 JSON") }, enabled = vm.notes.isNotEmpty(), onClick = {
                                    menu = false
                                    exporter.launch("shadow-personal-library.json")
                                })
                            }
                        }
                    }
                })
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (showSites) PersonalSites(vm.store, vm::showNotice)
            else if (!vm.ready) {
                if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                else TextButton(onClick = vm::load, modifier = Modifier.padding(horizontal = 14.dp)) { Text("重新读取资料") }
            } else if (draft != null) {
                if (incomingText != null && (draft.original != null || draft.note.body != incomingText)) {
                    Text(if (incomingText.isEmpty()) "完成当前编辑后可以继续记新笔记。" else "还有一段待收录的文字，完成当前编辑后即可继续。",
                        Modifier.padding(horizontal = 20.dp))
                }
                PersonalNoteEditor(draft, vm.busy, vm::edit)
            } else if (showReader) {
                PersonalNoteReader(reading, vm.busy, { vm.edit(LibraryEditor(reading, reading)) },
                    { discuss(reading) }, vm::showNotice)
            } else {
                if (incomingText != null && vm.notice != null && !vm.busy) {
                    TextButton(onClick = { vm.receive(incomingText) { handled(incomingText) } }) { Text("重新接收文字") }
                }
                val notes = vm.notes
                val term = query.trim()
                val results = if (term.isEmpty()) notes else key(notes, term) {
                    produceState<List<PersonalNote>?>(null) {
                        value = withContext(Dispatchers.Default) {
                            notes.filter { note ->
                                ensureActive()
                                note.matches(term)
                            }
                        }
                    }.value
                }
                LazyColumn(state = shelfList, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val links = remember(vm.notes) { vm.notes.count { personalSiteAddress(it.body) != null } }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ShadowFilterChip(true, {}, label = { Text("全部资料 ${vm.notes.size}") })
                                ShadowFilterChip(false, { sites = true }, label = { Text("我的站点 $links") })
                            }
                            if (vm.notes.isNotEmpty()) ShadowSearchBar(query, { query = it }, "搜索标题或正文")
                        }
                    }
                    if (results == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    else if (results.isEmpty()) item {
                        ShadowEmptyState(Mark.Library, if (vm.notes.isEmpty())
                            "在这里记下想法、收藏片段，或导入已有笔记。资料会加密保存在本机。" else "没有找到匹配的笔记。")
                    }
                    items(results.orEmpty(), key = { it.id }) { note ->
                        PersonalNoteCard(note, vm.busy, onRead = { readingId = note.id }, onEdit = { vm.edit(LibraryEditor(note, note)) }, onDiscuss = { discuss(note) }, onRemove = { remove = note }, onNotice = vm::showNotice)
                    }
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
                    DropdownMenuItem(text = { Text("移除笔记", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onRemove() })
                }
            }
        }
    }
}

@Composable private fun PersonalNoteReader(note: PersonalNote, busy: Boolean, edit: () -> Unit,
    discuss: () -> Unit, notice: (String) -> Unit) {
    val context = LocalContext.current
    val address = remember(note.body) { personalSiteAddress(note.body) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(address?.host ?: "本机笔记", color = Mark.Library.ink, style = MaterialTheme.typography.labelLarge)
            SelectionContainer { Text(note.title, style = MaterialTheme.typography.headlineMedium) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SelectionContainer { MarkdownText(note.body) }
            if (address != null) Button({ openPersonalSite(context, address, notice) }) { Text("打开网站") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistantAction("编辑笔记", edit, enabled = !busy)
            AssistantAction("加入助手草稿", discuss, enabled = !busy)
        }
    }
}

@Composable private fun PersonalNoteEditor(draft: LibraryEditor, busy: Boolean, onChange: (LibraryEditor) -> Unit) {
    val note = draft.note
    val bodyFocus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val titleStyle = MaterialTheme.typography.headlineMedium.copy(color = colors.onBackground, fontWeight = FontWeight.SemiBold)
    val bodyStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onBackground)
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        BasicTextField(state = rememberBoundTextField(note.title) { onChange(draft.copy(note = note.copy(title = it))) },
            inputTransformation = InputTransformation.maxLengthReject(PersonalLibraryFile.maxTitle),
            enabled = !busy, lineLimits = TextFieldLineLimits.SingleLine, textStyle = titleStyle, cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            onKeyboardAction = { bodyFocus.requestFocus() },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "标题" }, decorator = { input ->
                Box {
                    if (note.title.isEmpty()) Text("标题（选填）", style = titleStyle, color = colors.onSurfaceVariant)
                    input()
                }
            })
        HorizontalDivider(thickness = .5.dp, color = colors.outlineVariant)
        BasicTextField(state = rememberBoundTextField(note.body) { onChange(draft.copy(note = note.copy(body = it))) },
            inputTransformation = InputTransformation.maxLengthReject(PersonalLibraryFile.maxBody),
            enabled = !busy, textStyle = bodyStyle, cursorBrush = SolidColor(colors.primary),
            modifier = Modifier.fillMaxWidth().weight(1f).focusRequester(bodyFocus).semantics { contentDescription = "正文" }, decorator = { input ->
                Box {
                    if (note.body.isEmpty()) Text("正文", style = bodyStyle, color = colors.onSurfaceVariant)
                    input()
                }
            })
        Text("${note.body.length} / ${PersonalLibraryFile.maxBody}", Modifier.align(Alignment.End),
            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
    }
}
