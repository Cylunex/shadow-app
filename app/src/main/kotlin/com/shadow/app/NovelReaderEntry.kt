package com.shadow.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.bot.NovelContents
import com.shadow.bot.NovelText
import com.shadow.bot.ProjectDirectory
import com.shadow.bot.ResourceRef
import com.shadow.bot.provides
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class NovelPageRequest(val edition: String, val chapter: String, val part: Int, val hash: String?)
private data class NovelPage(val request: NovelPageRequest, val body: NovelText, val blocks: List<IntRange>)
internal data class NovelReadingPosition(val version: String, val chapter: String, val part: Int, val hash: String,
    val directoryOffset: Int, val block: Int, val scrollOffset: Int) {
    fun json() = JSONObject().put("version", version).put("chapter", chapter).put("part", part).put("hash", hash)
        .put("directoryOffset", directoryOffset).put("block", block).put("scrollOffset", scrollOffset)

    companion object {
        fun read(row: JSONObject) = NovelReadingPosition(row.getString("version"), row.getString("chapter"), row.getInt("part"),
            row.getString("hash"), row.getInt("directoryOffset"), row.getInt("block"), row.getInt("scrollOffset")).also {
            require(it.version.isNotBlank() && it.chapter.isNotBlank() && it.hash.matches(Regex("[a-f0-9]{64}")) &&
                it.part >= 0 && it.directoryOffset >= 0 && it.block >= 0 && it.scrollOffset >= 0)
        }
    }
}

// Bound layout work even when a chapter contains a single line or millions of tiny paragraphs.
internal suspend fun novelTextBlocks(text: String): List<IntRange> {
    val task = currentCoroutineContext()
    return buildList {
        var start = 0
        while (start < text.length) {
            task.ensureActive()
            var end = minOf(text.length, start + 900)
            if (end < text.length) {
                val newline = (end - 1 downTo start + 600).firstOrNull { text[it] == '\n' }
                if (newline != null) end = newline + 1
                else if ((text[end - 1] == '\r' && text[end] == '\n') ||
                    (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end]))) end--
            }
            add(start until end)
            start = end
        }
    }
}

@Composable internal fun NovelReaderEntry(state: ScreenState, vm: BotViewModel, ref: ResourceRef, title: String) {
    val directory = state.bot.projectDirectory ?: return
    if ("novelReader" !in state.bot.capabilities || !directory.nativeResources || ref.kind != "novel.book" ||
        directory.projects.none { it.provides(ref) }) return
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val online = state.bot.connected && !state.connecting && !state.bot.needsLogin && !state.bot.offline && state.bot.syncIssue == null
    key(directory.connectionId, directory.generation, directory.epoch, ref.id) {
        var open by rememberSaveable { mutableStateOf(false) }
        FilledTonalButton(onClick = { open = true }, enabled = online) { Text("阅读章节") }
        if (open) {
            var ready by remember { mutableStateOf(false) }
            var position by remember { mutableStateOf<NovelReadingPosition?>(null) }
            LaunchedEffect(Unit) {
                position = vm.novelPosition(directory, ref)
                ready = true
            }
            if (ready) NovelReaderDialog(directory, online && lifecycle.isAtLeast(Lifecycle.State.STARTED), { open = false },
                { version, offset -> vm.novelContents(directory, ref, version, offset) },
                { version, chapter, part, hash -> vm.novelText(directory, ref, version, chapter, part, hash) },
                bookTitle = title, initialPosition = position, savePosition = { vm.saveNovelPosition(directory, ref, it) },
                forgetPosition = { vm.forgetNovelPosition(directory, ref, it) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun NovelReaderDialog(directory: ProjectDirectory, readable: Boolean, close: () -> Unit,
    contents: suspend (String?, Int) -> NovelContents,
    body: suspend (String, String, Int, String?) -> NovelText,
    bookTitle: String = "",
    initialPosition: NovelReadingPosition? = null,
    savePosition: (NovelReadingPosition) -> Unit = {},
    forgetPosition: (String) -> Unit = {},
) {
    var version by rememberSaveable { mutableStateOf(initialPosition?.version) }
    var offset by rememberSaveable { mutableIntStateOf(initialPosition?.directoryOffset ?: 0) }
    var chapter by rememberSaveable { mutableStateOf(initialPosition?.chapter) }
    var part by rememberSaveable { mutableIntStateOf(initialPosition?.part ?: 0) }
    var hash by rememberSaveable { mutableStateOf(initialPosition?.hash) }
    var revision by remember { mutableIntStateOf(0) }
    val directoryScroll = key(offset) { rememberLazyListState() }
    fun select(id: String?) {
        chapter = id
        part = 0
        hash = null
    }
    val selected = chapter
    val edition = version
    val catalogOffset = offset
    val inDirectory = selected == null || edition == null
    val index = if (inDirectory && readable) {
        readDomainData(directory, listOf(edition, catalogOffset), revision, true) { contents(edition, catalogOffset) }
    } else null
    val request = if (selected != null && edition != null) NovelPageRequest(edition, selected, part, hash) else null
    var returnPage by remember(directory, readable) { mutableStateOf<NovelPage?>(null) }
    val chapterRead = if (request != null && readable) {
        readDomainData(directory, request, revision, true) {
            val retained = returnPage
            if (retained?.request == request) {
                returnPage = null
                retained
            } else {
                val text = body(request.edition, request.chapter, request.part, request.hash)
                NovelPage(request, text, withContext(Dispatchers.Default) { novelTextBlocks(text.text) })
            }
        }
    } else null
    val loaded = chapterRead?.value
    val readablePage = readable && !inDirectory && chapterRead?.status !in setOf(401, 403, 404, 409, 410)
    var previousPage by remember(directory.connectionId, directory.generation, directory.epoch) { mutableStateOf<NovelPage?>(null) }
    SideEffect {
        if (!readablePage) previousPage = null
        else if (loaded != null) previousPage = loaded
    }
    val page = if (readablePage) loaded ?: previousPage else null
    val stay: (() -> Unit)? = page?.takeIf { it.request != request && chapterRead?.error != null }?.let { current ->
        {
            returnPage = current
            chapter = current.request.chapter
            part = current.request.part
            hash = current.request.hash
        }
    }
    val current = page?.body
    val canTurn = readablePage && loaded != null && chapterRead.error == null && !chapterRead.loading
    val scrollRequest = page?.request ?: request
    var restorePosition by remember { mutableStateOf(initialPosition != null) }
    val invalidEdition = edition?.takeIf { (index?.status ?: chapterRead?.status) in setOf(404, 409, 410) }
    val forget by rememberUpdatedState(forgetPosition)
    LaunchedEffect(invalidEdition) { invalidEdition?.let(forget) }
    fun resetEdition() {
        invalidEdition?.let(forget)
        version = null
        offset = 0
        restorePosition = false
        select(null)
    }
    fun retry() {
        if (invalidEdition != null) resetEdition()
        revision++
    }
    fun back() {
        if (chapter == null) close()
        else if (invalidEdition != null) resetEdition()
        else select(null)
    }
    val savedLocation = initialPosition?.takeIf { restorePosition && it.chapter == scrollRequest?.chapter && it.part == scrollRequest.part }
    val bodyScroll = key(scrollRequest?.chapter, scrollRequest?.part) {
        rememberLazyListState(savedLocation?.block ?: 0, savedLocation?.scrollOffset ?: 0)
    }
    if (loaded != null && loaded.request == request) {
        val latestSave by rememberUpdatedState(savePosition)
        fun recordPosition() {
            if (bodyScroll.layoutInfo.totalItemsCount == 0) return
            latestSave(NovelReadingPosition(loaded.request.edition, loaded.request.chapter, loaded.body.part, loaded.body.hash, offset,
                bodyScroll.firstVisibleItemIndex, bodyScroll.firstVisibleItemScrollOffset))
        }
        LaunchedEffect(loaded) {
            snapshotFlow { Triple(bodyScroll.isScrollInProgress, bodyScroll.layoutInfo.totalItemsCount,
                bodyScroll.firstVisibleItemIndex to bodyScroll.firstVisibleItemScrollOffset) }.collect { (moving, count, _) ->
                if (!moving && count > 0) {
                    restorePosition = false
                    recordPosition()
                }
            }
        }
        DisposableEffect(loaded) { onDispose { recordPosition() } }
    }
    val scroll = key(inDirectory) { TopAppBarDefaults.pinnedScrollBehavior() }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        val lightBars = MaterialTheme.colorScheme.background.luminance() > .5f
        SideEffect {
            if (window != null) WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
        Scaffold(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                ShadowTopAppBar(title = {
                    Text(if (inDirectory) "章节目录" else bookTitle.ifBlank { "阅读章节" },
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }, navigationIcon = {
                    IconButton(onClick = ::back) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, if (inDirectory) "返回书籍" else "返回目录")
                    }
                }, scrollBehavior = scroll, actions = {
                    if (current != null && current.parts > 1 && (current.previous != null || current.next != null)) {
                        var menu by remember(page.request, canTurn) { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menu = true }, enabled = canTurn) { Icon(Icons.Outlined.MoreVert, "跳转章节") }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                current.previous?.let { id ->
                                    DropdownMenuItem(text = { Text("上一章") }, onClick = { menu = false; select(id) })
                                }
                                current.next?.let { id ->
                                    DropdownMenuItem(text = { Text("下一章") }, onClick = { menu = false; select(id) })
                                }
                            }
                        }
                    }
                })
            },
            bottomBar = {
                val entries = index?.value
                if (entries != null && entries.items.isNotEmpty()) {
                    ReaderPager("${entries.offset + 1}–${entries.offset + entries.items.size} / ${entries.total} 项",
                        previousLabel = "上一页目录", nextLabel = "下一页目录",
                        previous = if (offset > 0) ({ version = entries.version; offset = (offset - 40).coerceAtLeast(0) }) else null,
                        next = entries.next?.let { next -> { version = entries.version; offset = next } })
                } else if (current != null && (current.parts > 1 || current.previous != null || current.next != null)) {
                    val hasEarlierPart = current.part > 0
                    val hasLaterPart = current.part + 1 < current.parts
                    ReaderPager(if (current.parts > 1) "正文 ${current.part + 1} / ${current.parts}" else "",
                        previousLabel = if (hasEarlierPart) "上页正文" else "上一章",
                        nextLabel = if (hasLaterPart) "下页正文" else "下一章",
                        previous = when {
                            !canTurn -> null
                            hasEarlierPart -> ({ hash = current.hash; part-- })
                            else -> current.previous?.let { previous -> { select(previous) } }
                        },
                        next = when {
                            !canTurn -> null
                            hasLaterPart -> ({ hash = current.hash; part++ })
                            else -> current.next?.let { next -> { select(next) } }
                        })
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
                    when {
                        !readable -> Text("连接恢复后可继续阅读。", Modifier.padding(20.dp))
                        index != null -> {
                            val entries = index.value
                            if (entries == null) Box(Modifier.padding(20.dp)) { ReaderStatus(index, retry = ::retry) }
                            else if (entries.items.isEmpty() && index.error == null && !index.loading) {
                                Box(Modifier.padding(20.dp)) { ShadowEmptyState(Mark.Library, "当前版本暂无章节。") }
                            } else {
                                if (index.loading || index.error != null) {
                                    Box(Modifier.padding(horizontal = 20.dp)) { ReaderStatus(index, retry = ::retry) }
                                }
                                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = directoryScroll,
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)) {
                                    if (bookTitle.isNotBlank()) item {
                                        Text(bookTitle, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.headlineSmall)
                                    }
                                    items(entries.items, key = { it.id }) { item ->
                                        if (item.readable) {
                                            ReaderChapterRow(item.title) { version = entries.version; select(item.id) }
                                            HorizontalDivider(thickness = .5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                                        } else {
                                            Text(item.title, Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
                                                style = MaterialTheme.typography.titleSmall, color = Mark.Library.ink)
                                        }
                                    }
                                }
                            }
                        }
                        current != null -> {
                            if (!canTurn && chapterRead != null) {
                                Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) { ReaderStatus(chapterRead, stay) { revision++ } }
                            }
                            val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp, lineHeight = 32.sp)
                            key(page.request.chapter, current.part, current.hash) {
                                SelectionContainer(Modifier.weight(1f)) {
                                    LazyColumn(Modifier.fillMaxSize(), state = bodyScroll,
                                        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 28.dp)) {
                                        item("title") {
                                            Text(current.title, Modifier.padding(bottom = 16.dp).semantics { heading() },
                                                style = MaterialTheme.typography.headlineSmall)
                                        }
                                        if (page.blocks.isEmpty()) item("empty") { Text("本章暂无正文。", style = style) }
                                        items(page.blocks, key = { it.first }) { block ->
                                            val text = remember(current.text, block) { current.text.substring(block) }
                                            val line = if (block.last < current.text.lastIndex && text.endsWith('\n')) {
                                                text.dropLast(1).removeSuffix("\r")
                                            } else text
                                            Text(line, style = style)
                                        }
                                    }
                                }
                            }
                        }
                        chapterRead != null -> Box(Modifier.padding(20.dp)) {
                            ReaderStatus(chapterRead, retry = ::retry)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ReaderChapterRow(title: String, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable private fun ReaderPager(progress: String, previousLabel: String, nextLabel: String,
    previous: (() -> Unit)?, next: (() -> Unit)?,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            HorizontalDivider(thickness = .5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { previous?.invoke() }, enabled = previous != null) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, previousLabel)
                }
                Text(progress, Modifier.weight(1f), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                IconButton(onClick = { next?.invoke() }, enabled = next != null) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, nextLabel)
                }
            }
        }
    }
}

@Composable private fun ReaderStatus(read: DomainRead<*>, stay: (() -> Unit)? = null, retry: () -> Unit) {
    if (read.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (read.status == 413) "本章超过 4 MiB 阅读上限。" else read.error, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = retry) { Text("重新读取") }
        if (stay != null) TextButton(onClick = stay) { Text("留在当前页") }
    }
}
