package com.shadow.app.life

import com.shadow.app.attachmentSize
import com.shadow.app.localTimestampLabel

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.shadow.app.fileTypeTitle
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color

import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowTabs
import com.shadow.app.shadowExpansion
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role

import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowTopAppBar

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LifeLibraryPage(
    host: ComponentActivity, owner: ProductSession, id: String, article: LifeArticle, editor: LifeLibraryEditor,
    openOriginal: (String, Int) -> Unit, reportPage: Int? = null, refresh: () -> Unit,
) {
    val ownerKey = libraryOwnerKey(owner, id)
    var section by rememberSaveable(ownerKey, article.revision) { mutableStateOf("body") }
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
    val bodyList = rememberLazyListState()
    val notesList = rememberLazyListState()
    val sourcesList = rememberLazyListState()
    val list = when (section) { "notes" -> notesList; "sources" -> sourcesList; else -> bodyList }
    val uiScope = rememberCoroutineScope()
    val focus = host.intent.getStringExtra("focusAnnotation")
    var located by rememberSaveable(focus,id) { mutableStateOf(false) }
    val request = editor.commandId
    val draft = editor.draft
    val canNote = LibraryAction.Note.capability in capabilities
    val canMark = LibraryAction.Position.capability in capabilities
    val estimate = remember(article.text, article.revision, article.reading) { article.readingEstimate() }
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
                    if (draft?.revision == article.revision && draft.action.capability in capabilities) Button(onClick = {
                        editor.recover(owner,id,article,capabilities)
                    }) { Text("继续提交原请求") }
                    OutlinedButton(onClick = review) { Text("重新打开资料") }
                }
            }
            editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = host::finish) { Text("返回") }
        }
        return
    }
    if (draft != null) {
        val leave = com.shadow.app.rememberDraftBack(editor.draftChanged, editor.busy, editor::reset)
        BackHandler(onBack = leave)
        if (draft.revision != article.revision) {
            val viewCurrent = com.shadow.app.rememberDraftBack(editor.draftChanged, editor.busy, review)
            Column(Modifier.safeDrawingPadding().padding(20.dp)) {
                Text("这条资料已更新到修订 ${article.revision}。")
                TextButton(onClick = viewCurrent) { Text("查看当前内容") }
            }
        } else if (draft.action == LibraryAction.Recognize) {
            LibraryRecognitionForm(host,owner,article,editor,draft,capabilities,id,leave)
        } else {
            LibraryWriteForm(draft, editor::change, leave, {
                editor.submit(owner, id, article, capabilities, draft)
            }, editor.error, draft.action.capability in capabilities)
        }
        return
    }
    val investment = remember(owner, article) { libraryInvestment(article, owner) }
    var readBody by rememberSaveable(id, article.revision, focus) { mutableStateOf(focus != null) }
    if (investment != null && !readBody) {
        val evidence = investment.evidence
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            LifeLibraryHeading(article.title, back = host::finish)
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    DataCaption("${evidence.date} · ${investment.screens.size} 屏 · ${evidence.rows.size} 行")
                    TextButton(onClick = { readBody = true }) { Text("查看正文、笔记与原始来源") }
                    LifeRecordDiscussion(host, owner, ResourceRef("life.library_item", id))
                }
                itemsIndexed(evidence.rows) { index, row -> InvestmentEvidenceRow(evidence.scene, evidence.columns.zip(row), index) }
            }
        }
        return
    }
    val returnToInvestmentList = investment != null && focus == null
    BackHandler(returnToInvestmentList) { readBody = false }
    var requestedPart by rememberSaveable(ownerKey, article.revision) { mutableStateOf<Int?>(null) }
    fun showPart(index: Int) { requestedPart = index; section = "body" }
    val paragraphStart = if (parts.isNotEmpty() && (canNote || canMark)) 2 else 1
    LaunchedEffect(section, requestedPart, paragraphStart) {
        if (section == "body" && requestedPart != null) {
            list.scrollToItem(requireNotNull(requestedPart) + paragraphStart)
            requestedPart = null
        }
    }
    LaunchedEffect(focus,article.revision) {
        val note=article.notes.find { it.id==focus }
        if (!located && note!=null) {
            located=true
            val pdf=note.pdf
            val part=note.textPart(article,parts)
            if(pdf!=null && note.revision==article.revision && article.originals.any { it.id==pdf.asset && it.mime=="application/pdf" })
                openOriginal(pdf.asset,pdf.page)
            else if(part!=null) showPart(part)
            else section = "notes"
        }
    }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
        LifeLibraryHeading("生活资料", scroll = scroll) { if (returnToInvestmentList) readBody = false else host.finish() }
        ShadowTabs(linkedMapOf("body" to "正文", "notes" to "阅读笔记 ${article.notes.size}", "sources" to "原件与来源"),
            section, { section = it },
            Modifier.padding(horizontal = 16.dp))
        var actionPart by rememberSaveable(article.revision) { mutableStateOf<Int?>(null) }
        var find by rememberSaveable(id, article.revision) { mutableStateOf("") }
        var finding by rememberSaveable(id, article.revision) { mutableStateOf(false) }
        var hit by rememberSaveable(id, article.revision) { mutableIntStateOf(0) }
        val matches = remember(find, article.text) { readingMatches(article.text.orEmpty(), find) }
        val offsetHit = matches.getOrNull(hit)
        if (section == "body" && finding && parts.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                OutlinedTextField(find, { find = it.take(160); hit = 0 }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("查找当前正文") })
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(when {
                        find.isBlank() -> ""
                        matches.isEmpty() -> "未找到"
                        else -> "${hit + 1} / ${matches.size}"
                    }, Modifier.weight(1f))
                    fun jump(delta: Int) {
                        if (matches.isEmpty()) return
                        hit = (hit + delta + matches.size) % matches.size
                        val index = parts.indexOfLast { it.offset <= matches[hit] }.coerceAtLeast(0)
                        uiScope.launch { list.scrollToItem(index + paragraphStart) }
                    }
                    if (matches.isNotEmpty()) {
                        TextButton(onClick = { jump(-1) }) { Text("上一处") }
                        TextButton(onClick = { jump(0) }) { Text("定位") }
                        TextButton(onClick = { jump(1) }) { Text("下一处") }
                    }
                    TextButton(onClick = { finding = false; find = ""; hit = 0 }) { Text("关闭") }
                }
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = "heading") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DataCaption("修订 ${article.revision}")
                    Text(article.title, style = MaterialTheme.typography.headlineMedium)
                    if (section == "body" && parts.isNotEmpty() && !finding) {
                        TextButton(onClick = { finding = true }) { Text("查找当前正文") }
                    }
                    if(investment!=null) TextButton(onClick = { readBody = false }) { Text("按投资列表查看") }
                    if(focus!=null && section == "body") {
                        val selected=article.notes.find { it.id==focus }
                        Text(selected?.let { "所选批注 · "+it.text } ?: "该批注已无法读取。")
                    }
                    LifeRecordDiscussion(host, owner, ResourceRef("life.library_item", id))
                    if (section == "sources") article.url?.let { SelectionContainer { Text(it) } }
                    listOfNotNull(article.documentDate,article.category,article.tags?.takeIf{it.isNotEmpty()}?.joinToString("、")).takeIf{it.isNotEmpty()}?.let{Text(it.joinToString(" · "))}
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (section == "body" && LibraryAction.Revise.capability in capabilities && article.tags != null) OutlinedButton(onClick = {
                            editor.change(LibraryEdit(LibraryAction.Revise, article.revision, title = article.title,
                                text = article.text.orEmpty(), url = article.url.orEmpty(),category=article.category.orEmpty(),
                                documentDate=article.documentDate.orEmpty(),tagLines=article.tags.joinToString("\n")))
                        }) { Text("修订资料") }
                        if (section != "sources" && canNote) TextButton(onClick = { editor.change(LibraryEdit(LibraryAction.Note, article.revision)) }) { Text("写笔记") }
                    }
                    if (section == "body" && estimate != null) DataCaption(estimate)
                    if (section == "body") article.reading?.let { position ->
                        if (position.revision != article.revision) {
                            DataCaption("修订 ${position.revision} 已读 ${position.percent}%，当前修订还没有阅读进度。")
                            return@let
                        }
                        LinearProgressIndicator(progress = { position.progress.toFloat() }, modifier = Modifier.fillMaxWidth(),
                            color = Mark.Library.ink, trackColor = Mark.Library.wash, drawStopIndicator = {})
                        Text("已读 ${position.percent}% · 修订 ${position.revision}", style = MaterialTheme.typography.bodySmall)
                        if (position.pdf?.let { pdf -> article.originals.any { it.id == pdf.asset && it.mime == "application/pdf" } } == true) {
                            val pdf = requireNotNull(position.pdf)
                            TextButton(onClick = { openOriginal(pdf.asset,pdf.page) }) { Text("继续阅读 PDF 第 ${pdf.page} 页") }
                        } else if (position.pdf == null && parts.isNotEmpty()) {
                            val offset = position.offset ?: (article.text.orEmpty().length * position.progress).toInt()
                            val index = parts.indexOfLast { it.offset <= offset }.coerceAtLeast(0)
                            TextButton(onClick = { uiScope.launch { list.scrollToItem(index + paragraphStart) } }) { Text("继续阅读") }
                        }
                    }
                    if (section == "sources" && article.losnaScreenshot) {
                        DataCaption(if (article.jobs.none { it.kind == "vision" }) "原图已标记交给 Losna，等待识别。" else "Losna 识别进度见下方原件处理记录。")
                    } else if (section == "sources" && LibraryAction.Recognize.capability in capabilities && article.originals.any { it.id == article.primaryOriginal && it.mime in visionFormats }) {
                        OutlinedButton(onClick = { editor.change(LibraryEdit(LibraryAction.Recognize,article.revision)) }) { Text("识别原件") }
                    }
                    if (section == "body" && canMark) {
                        val finished = article.reading?.let { it.revision == article.revision && it.progress == 1.0 } == true
                        TextButton(onClick = {
                            editor.submit(owner, id, article, capabilities, LibraryEdit(LibraryAction.Position,
                                article.revision, wholeArticleProgress = if (finished) 0 else 1))
                        }) { Text(if (finished) "重设为在读 0%" else "标为读完") }
                    }
                    editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (section == "body" && parts.isEmpty()) item {
                Text("这条资料没有正文。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (article.originals.isNotEmpty()) TextButton(onClick = { section = "sources" }) { Text("查看原件") }
            }
            if (section == "body" && parts.isNotEmpty() && (canNote || canMark)) item("paragraph-actions-hint") {
                DataCaption("轻点段落可${when {
                    canNote && canMark -> "写笔记或标记阅读位置"
                    canNote -> "写笔记"
                    else -> "标记阅读位置"
                }}")
            }
            if (section == "body") itemsIndexed(parts, key = { _, part -> "text-${part.offset}" }) { index, part ->
                val selected = actionPart == part.offset
                val open = if (canNote || canMark) Modifier.clip(MaterialTheme.shapes.small)
                    .background(if (selected) Mark.Library.wash else Color.Transparent).clickable(role = Role.Button,
                    onClickLabel = if (selected) "收起段落操作" else "段落操作") {
                    actionPart = if (selected) null else part.offset
                } else Modifier
                Column(Modifier.shadowExpansion(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SelectionContainer {
                        Text(highlightedPart(part, offsetHit, find.trim().length), open.fillMaxWidth().padding(vertical = 4.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    val end = part.offset + part.text.length
                    if (selected) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (canNote) TextButton(onClick = {
                            editor.change(LibraryEdit(LibraryAction.Note, article.revision, part.offset, end))
                        }) { Text("为这段写笔记") }
                        if (canMark) TextButton(onClick = {
                            editor.submit(owner, id, article, capabilities, LibraryEdit(LibraryAction.Position, article.revision, part.offset, end))
                        }) { Text(if (index == parts.lastIndex) "标为读完" else "记到这里") }
                    }
                }
            }
            if (section == "sources") {
                if (article.originals.isEmpty() && article.sources.isEmpty() && article.snippets.isEmpty() && article.jobs.isEmpty() && article.url.isNullOrBlank()) item {
                    Text("没有随资料附带的原件或来源。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(article.originals, key = { "asset-${it.id}" }) { asset ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (asset.mime == "application/pdf" && reportPage != null) TextButton(onClick = { openOriginal(asset.id, reportPage) }) {
                            Text("查看报告原件第 ${reportPage} 页")
                        }
                        OutlinedButton(onClick = { openOriginal(asset.id, 1) }) {
                            Text("查看原件 · ${fileTypeTitle(asset.mime)} · ${attachmentSize(asset.bytes)}")
                        }
                    }
                }
                if (article.sources.isNotEmpty()) item { Text("原始来源", style = MaterialTheme.typography.titleMedium) }
                itemsIndexed(article.sources) { _, source ->
                    Column {
                        val kind = mapOf("text" to "文字","link" to "链接","image" to "图片","file" to "文件","import" to "导入","manual" to "手动记录")[source.kind] ?: source.kind
                        Text(listOfNotNull(kind, localTimestampLabel(source.date, recordZone(source.zone))).joinToString(" · "))
                        source.text?.let { SelectionContainer { Text(it) } }
                    }
                }
                if (article.snippets.isNotEmpty()) item { Text("可检索的原件内容", style = MaterialTheme.typography.titleMedium) }
                itemsIndexed(article.snippets) { _, snippet ->
                    Column { Text("修订 ${snippet.revision}",style=MaterialTheme.typography.labelMedium); SelectionContainer { Text(snippet.text) } }
                }
                if (article.jobs.isNotEmpty()) item { Text("原件处理", style = MaterialTheme.typography.titleMedium) }
                items(article.jobs,key = { "job-${it.id}" }) { job ->
                    Column {
                        val state = mapOf("queued" to "等待处理","running" to "处理中","completed" to "已完成","failed" to "失败")[job.state] ?: job.state
                        Text("$state · 已尝试 ${job.tries} 次")
                        job.error?.let { Text(it) }
                        if (job.state == "failed" && (article.tags?.contains("截图收录") != true || job.kind == "vision") && LibraryAction.Retry.capability in capabilities) TextButton(onClick = {
                            editor.submit(owner,id,article,capabilities,LibraryEdit(LibraryAction.Retry,article.revision,job=job.id))
                        }) { Text("重新处理") }
                    }
                }
            }
            if (section == "notes" && article.notes.isEmpty()) item {
                Text("这条资料还没有阅读笔记。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (section == "notes") items(article.notes, key = { "note-${it.id}" }) { note ->
                ShadowCard(padding = 16.dp) {
                    val range = note.textRange(article)
                    val excerpt = range?.let { article.text?.substring(it)?.trim() }.orEmpty()
                    if (excerpt.isNotEmpty() && excerpt != note.text.trim()) {
                        Text("“$excerpt”", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    if (note.revision != null && note.revision != article.revision) {
                        Text("来自修订 ${note.revision}", style = MaterialTheme.typography.labelMedium)
                    }
                    SelectionContainer { Text(note.text, style = MaterialTheme.typography.titleSmall) }
                    LifeRecordDiscussion(host,owner,ResourceRef("life.library_annotation",note.id,parentId=id))
                    note.textPart(article, parts)?.let { index ->
                        TextButton(onClick = { showPart(index) }) { Text("定位到批注段落") }
                    }
                    note.pdf?.takeIf { pdf -> note.revision == article.revision && article.originals.any { it.id == pdf.asset && it.mime == "application/pdf" } }?.let { pdf ->
                        TextButton(onClick = { openOriginal(pdf.asset,pdf.page) }) { Text("定位到原件第 ${pdf.page} 页") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun LifeLibraryHeading(title: String, scroll: TopAppBarScrollBehavior? = null, back: () -> Unit) {
    ShadowTopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
        windowInsets = if (scroll == null) WindowInsets(0, 0, 0, 0) else TopAppBarDefaults.windowInsets, scrollBehavior = scroll)
}

@Composable
private fun LibraryWriteForm(
    draft: LibraryEdit, change: (LibraryEdit) -> Unit, back: () -> Unit,
    save: () -> Unit, error: String?, enabled: Boolean,
) {
    LazyColumn(Modifier.safeDrawingPadding().imePadding().fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TextButton(onClick = back) { Text("返回资料") } }
        item { Text(draft.action.title, style = MaterialTheme.typography.headlineMedium) }
        item { Text("修订 ${draft.revision}", style = MaterialTheme.typography.labelMedium) }
        draft.pdf?.let { item { Text("原件第 ${it.page} / ${draft.pages} 页") } }
        if (draft.action == LibraryAction.Revise) {
            item { ShadowTextField(draft.title, { change(draft.copy(title = it)) }, Modifier.fillMaxWidth(), label = { Text("标题") }, singleLine = true, imeAction = ImeAction.Next) }
            item { ShadowTextField(draft.text, { change(draft.copy(text = it)) }, Modifier.fillMaxWidth(), label = { Text("正文") }, minLines = 4, maxLines = 12) }
            item {
                val tags = remember { FocusRequester() }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShadowTextField(draft.category.orEmpty(), { change(draft.copy(category = it.take(80))) },
                        Modifier.fillMaxWidth(), label = { Text("分类") }, singleLine = true, imeAction = ImeAction.Next,
                        keyboardActions = KeyboardActions(onNext = { tags.requestFocus() }))
                    ShadowDateField(draft.documentDate.orEmpty(), "资料日期（可选）") { change(draft.copy(documentDate = it)) }
                    ShadowTextField(draft.tagLines.orEmpty(), { change(draft.copy(tagLines = it.take(1980))) },
                        Modifier.fillMaxWidth().focusRequester(tags), label = { Text("标签（每行一个）") }, maxLines = 5)
                }
            }
            item { ShadowTextField(draft.url, { change(draft.copy(url = it)) }, Modifier.fillMaxWidth(), label = { Text("链接") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), imeAction = ImeAction.Next) }
        }
        if (draft.action != LibraryAction.Position) item { ShadowTextField(draft.note, { change(draft.copy(note = it)) }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 8,
            label = { Text(if (draft.action == LibraryAction.Revise) "修订说明（选填）" else "笔记内容") }) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        item { Button(onClick = save, enabled = enabled) { Text("保存") } }
    }
}

@Composable
private fun LibraryRecognitionForm(host:ComponentActivity,owner:ProductSession,article:LifeArticle,editor:LifeLibraryEditor,
    draft:LibraryEdit,capabilities:Set<String>,id:String,back:()->Unit) {
    var models by remember(owner) { mutableStateOf<List<Pair<String,String>>?>(null) }
    var error by remember(owner) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner,retry) {
        error=null
        try {
            val zone = java.time.ZoneId.systemDefault()
            val day = java.time.LocalDate.now(zone)
            models=readLifeApi(host.application as ShadowApp,owner,"/api/life/capture-workspace?date=$day&time_zone=${android.net.Uri.encode(zone.id)}") { input ->
                input.readLifeJson().reviewRows("screenshot_models").map { it.getString("id") to it.getString("name") }
            }
        } catch(cancel:CancellationException) { throw cancel } catch(e:Exception) { error=e.message ?: "识别模型暂时不可用。" }
    }
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item { TextButton(onClick=back){Text("返回资料")};Text("识别原件",style=MaterialTheme.typography.headlineSmall)
            Text("所选模型将收到这份原件，用于识别正文。") }
        if(models==null && error==null)item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { JournalError(it) { retry++ } } }
        if(models?.isEmpty()==true)item { Text("当前账号没有可用的原件识别模型。") }
        items(models.orEmpty(),key={it.first}) { (key,name) ->
            ShadowFilterChip(selected=draft.processor==key,onClick={editor.change(draft.copy(processor=key))},label={Text(name)})
        }
        item {
            editor.error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            Button(enabled=models.orEmpty().any{it.first==draft.processor} && draft.action.capability in capabilities,
                onClick={editor.submit(owner,id,article,capabilities,draft)}) { Text("交给所选模型识别") }
        }
    }
}
