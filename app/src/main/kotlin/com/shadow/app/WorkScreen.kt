package com.shadow.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.bot.BotState
import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import kotlinx.coroutines.launch

@Composable internal fun Progress(bot: BotState, vm: BotViewModel, listState: LazyListState = rememberLazyListState(), connecting: Boolean = false) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val browser = bot.workBrowser
    val browsing = "workBrowse" in bot.capabilities
    var query by remember(browser.query) { mutableStateOf(browser.query) }
    val keyboard = LocalSoftwareKeyboardController.current
    var collapsed by remember(bot.selected, browser.query, browser.status, filter) { mutableStateOf(emptySet<String>()) }
    val works = if (browsing) browser.items else remember(bot.works, filter) {
        when (filter) {
            1 -> bot.works.filter { it.isOngoing() }
            2 -> bot.works.filterNot { it.isOngoing() }
            else -> bot.works
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (browsing) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp)) {
            ShadowSearchBar(query, { query = it.take(200) }, "搜索全部事项",
                onSubmit = { vm.searchWorks(query, browser.status) },
                onClear = { query = ""; vm.searchWorks("", browser.status) })
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val filters = if (browsing) listOf("" to "全部", "ongoing" to "进行中", "ended" to "已结束", "needs_input" to "等我回答")
            else remember(bot.works) {
                val ongoing = bot.works.count { it.isOngoing() }
                listOf("" to "全部 ${bot.works.size}", "ongoing" to "进行中 $ongoing", "ended" to "已结束 ${bot.works.size - ongoing}")
            }
            filters.forEachIndexed { index, (status, label) ->
                ShadowFilterChip(if (browsing) browser.status == status else filter == index,
                    { if (browsing) { keyboard?.hide(); vm.searchWorks(query, status) } else filter = index },
                    compact = true, label = { Text(label, style = MaterialTheme.typography.labelMedium) })
            }
        }
        val board = remember(works, browser.query.isNotBlank()) {
            if (browser.query.isNotBlank()) mapOf(null to works) else works.sortedBy {
                when {
                    it.paused || it.state == "waiting" || it.state == "interrupted" || it.state == "failed" -> 0
                    it.state == "running" || it.state == "queued" -> 1
                    else -> 2
                }
            }.groupBy { it.statusLabel() }
        }
        val workItems: LazyListScope.() -> Unit = {
            if (browsing) browser.error?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClick = vm::reloadWorks, enabled = !browser.loading) { Text("重新读取") } } }
            if (works.isEmpty() && (!browsing || browser.loaded) && browser.error == null) item {
                ShadowEmptyState(Mark.Assistant, if (browsing && (browser.query.isNotEmpty() || browser.status.isNotEmpty()))
                    "没有找到相关事项，试试其他关键词或状态。"
                else if (bot.works.isEmpty()) "还没有事项，在聊天里交代就好。" else "这里暂时没有事项。")
            }
            for ((boardState, group) in board) {
                if (boardState != null) {
                    val openGroup = boardState !in collapsed
                    item(key = "group:$boardState") {
                        AssistantGroupHeading("$boardState · 已载入 ${group.size} 项", workStatusTone(boardState).ink, openGroup) {
                            collapsed = if (openGroup) collapsed + boardState else collapsed - boardState
                        }
                    }
                    if (!openGroup) continue
                }
                items(group, key = { "work:${it.id}" }) { work ->
                    val open = if ("workDetails" in bot.capabilities) ({ vm.openWork(work.id) }) else null
                    ShadowCard(onClick = open) {
                        if (boardState == null) WorkStatusPill(work.statusLabel())
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(work.goal, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if ("workDetails" in bot.capabilities) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "查看事项", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (work.state == "running" && work.nativeActivity.isNotEmpty())
                            Text(work.nativeActivity.activityText(), style = MaterialTheme.typography.bodySmall)
                        val (label, summary) = when {
                            work.inputQuestion.isNotBlank() -> "需要你补充" to work.inputQuestion
                            work.state == "waiting" && work.waitLabel().isNotBlank() -> "等待原因" to work.waitLabel()
                            work.nextStep.isNotBlank() && (work.isOngoing() || work.result.isBlank()) -> "下一步" to work.nextStep
                            else -> "工作结果" to work.result
                        }
                        if (summary.isNotBlank() && work.goal != summary && (!browsing || browser.query.isEmpty())) {
                            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                            Text(summary, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        if (browsing && work.match.isNotBlank()) SearchMessageText(work.match, browser.query, selectable = open == null, maxLines = 4)
                    }
                }
            }
            if (works.isNotEmpty()) item { Text("手机关闭后，已接收的事项仍会继续。", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (!browsing) item { Text("当前服务仅显示最近 100 项；升级服务后可搜索更早的事项。", style = MaterialTheme.typography.labelSmall) }
            else if (browser.loaded) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (works.isNotEmpty() || browser.next != null) Text("已显示 ${works.size} / ${browser.total} 项",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (browser.next != null && works.size < 600) TextButton(onClick = vm::moreWorks, enabled = !browser.loading && browser.error == null) { Text("加载更多事项") }
                    if (browser.next != null && works.size >= 600) Text("已达本次浏览上限，请用关键词或状态缩小范围。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        ShadowRefresh(browsing && browser.loading, vm::reloadWorks, "刷新事项", Modifier.weight(1f).fillMaxWidth(),
            enabled = browsing && !bot.needsLogin && !bot.busy && !connecting) {
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), content = workItems)
        }
    }
}

private fun workStatusTone(label: String): ShadowTone = when (label) {
    "已完成", "已核对", "已核实为空" -> ShadowTone.Green
    "等待处理", "等待继续", "等待条件", "已暂停", "待补充", "部分完成", "入口未绑定" -> ShadowTone.Gold
    "暂未完成", "执行中断", "执行失败" -> ShadowTone.Red
    "正在处理", "跟进中" -> ShadowTone.Purple
    else -> ShadowTone.Neutral
}

@Composable internal fun WorkStatusPill(label: String) {
    val tone = workStatusTone(label)
    val (foreground, background) = if (tone == ShadowTone.Neutral)
        MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerLow
    else tone.onAccent to tone.accent
    Surface(color = background, contentColor = foreground, shape = RoundedCornerShape(50)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (label == "正在处理") CircularProgressIndicator(Modifier.size(15.dp), color = foreground, strokeWidth = 1.5.dp)
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal data class WorkArtifactTarget(val entry: String, val workId: String, val artifact: com.shadow.bot.Artifact) {
    fun matches(bot: BotState): Boolean {
        val detail = bot.workDetail ?: return false
        return !bot.needsLogin && bot.selected == entry && detail.work.entryId == entry && detail.work.id == workId &&
            "artifactDownload" in bot.capabilities && artifact.downloadable && artifact in detail.artifacts
    }
}

@Composable internal fun WorkDetailScreen(state: ScreenState, vm: BotViewModel) {
    var saving by rememberSaveable { mutableStateOf<String?>(null) }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        vm.finishArtifactSave(saving, uri)
        saving = null
    }
    val detail = state.bot.workDetail?.takeIf { it.work.id == state.viewedWorkId }
    if (detail == null) {
        if (state.bot.busy) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BusyMark(Mark.Assistant, 28.dp) }
        else Column(Modifier.padding(24.dp)) {
            Text("暂时无法显示该事项。")
            if (state.viewedWorkId != null) {
                OutlinedButton(onClick = vm::reloadWorkDetail, enabled = !state.connecting && !state.bot.needsLogin) { Text("重新读取事项") }
            }
        }
        return
    }
    val work = detail.work
    val pending = state.bot.pending.filter { it.workId == work.id }
    val draft = state.workDrafts[work.id].orEmpty()
    var timelineExpanded by rememberSaveable(work.id) { mutableStateOf(false) }
    var runsExpanded by rememberSaveable(work.id) { mutableStateOf(false) }
    val content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val status = work.statusLabel()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    WorkStatusPill(status)
                    if (work.paused && status != "已暂停") WorkStatusPill("已暂停")
                }
                Text(work.goal, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                if (work.nextStep.isNotBlank()) Text(work.nextStep, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (work.projectId.isNotBlank()) Text("所属项目 · ${work.projectId}")
                if (work.planId.isNotBlank()) Text("关联计划 · ${work.planId}")
                val question = work.inputQuestion.let { short ->
                    if (short.isNotBlank() && work.waitDetail.startsWith(short)) work.waitDetail else short
                }
                if (question.isNotBlank()) EvidenceExcerpt("需要你补充", question)
                if (work.nativeActivity.isNotEmpty()) Text(work.nativeActivity.activityText(), style = MaterialTheme.typography.bodySmall)
                val reason = work.waitLabel()
                if (reason.isNotBlank() && reason != question)
                    EvidenceExcerpt("等待原因", reason)
                else if (work.waitKind == "external_event" && work.waitingReason.isBlank()) Text("等待外部事件")
                if (work.waitDetail.isNotBlank() && work.waitDetail != reason && work.waitDetail != question &&
                    work.waitDetail != work.result) Text(work.waitDetail, style = MaterialTheme.typography.bodyMedium)
                if (work.stopReason in setOf("failed", "cancelled", "interrupted", "timeout")) {
                    Text("上次执行" + when (work.stopReason) {
                        "failed" -> "失败"
                        "cancelled" -> "已取消"
                        "timeout" -> "超时"
                        else -> "中断"
                    })
                }
            }
        }
        if (detail.deliveryParts.isNotEmpty()) item {
            val labels = mapOf("sent" to "已送达", "pending" to "待送达", "partial" to "部分送达",
                "unknown" to "送达待核对", "undelivered" to "未送达", "waiting_input" to "等待入口恢复")
            Text(detail.deliveryParts.entries.joinToString(" · ") { (part, status) ->
                (if (part == "text") "正文" else "附件") + (labels[status] ?: "待核对")
            }, style = MaterialTheme.typography.bodySmall)
        }
        if (detail.related.isNotEmpty()) item {
            Column { SectionTitle("关联资料"); detail.related.forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
        }
        if (work.result.isNotBlank()) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("最新结果")
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, border = shadowCardBorder()) {
                    SelectionContainer { MarkdownText(work.result, Modifier.fillMaxWidth().padding(16.dp), MaterialTheme.typography.bodyMedium) }
                }
                if (detail.resultTruncated) Text("结果较长，已显示前 16000 字；可在聊天中继续询问。", style = MaterialTheme.typography.labelSmall)
            }
        }
        if (detail.resultDetail.isNotBlank() && detail.resultDetail != work.result) item {
            var expanded by rememberSaveable(work.id) { mutableStateOf(false) }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起完整结果" else "查看完整结果") }
            if (expanded) SelectionContainer { MarkdownText(detail.resultDetail, style = MaterialTheme.typography.bodyMedium) }
        }
        if (detail.artifacts.isNotEmpty()) item {
            val shown = detail.artifacts.size
            SectionTitle(if (work.artifactCount > shown) "成果 · 已显示 $shown/${work.artifactCount}" else "成果 · $shown")
        }
        items(detail.artifacts, key = { it.id }) { artifact ->
            val canPreview = artifact.textPreview && "artifactText" in state.bot.capabilities
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, border = shadowCardBorder(),
                modifier = Modifier.fillMaxWidth().clickable(enabled = canPreview) { vm.previewArtifact(artifact.id) }) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MarkTile(attachmentMark(artifact.type), 34.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(artifact.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val fileType = fileTypeTitle(artifact.type)
                        Text(if (artifact.size > 0) "${attachmentSize(artifact.size)} · $fileType" else fileType,
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (artifact.createdAt > 0) Text(time(artifact.createdAt), style = MaterialTheme.typography.labelMedium)
                        val canExport = artifact.downloadable && "artifactDownload" in state.bot.capabilities
                        if (canPreview || !canExport) Text(if (canPreview) "查看内容" else "在工作台查看",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (canExport) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val target = WorkArtifactTarget(work.entryId, work.id, artifact)
                            TextButton(onClick = { saving = vm.prepareArtifactSave(target); save.launch(artifact.name) }) { Text("保存") }
                            TextButton(onClick = { vm.exportArtifact(target) }) { Text("分享") }
                        }
                    }
                    if (canPreview) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "查看成果")
                }
            }
        }
        if (detail.plan.isNotEmpty()) item {
            val finished = detail.plan.count { it.status == "completed" }
            val label = if (detail.planTruncated) "已展示的计划步骤" else "当前计划"
            SectionTitle("$label · $finished / ${detail.plan.size}")
            LinearProgressIndicator(progress = { finished.toFloat() / detail.plan.size }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                color = if (finished == detail.plan.size) ShadowTone.Green.accent else Mark.Assistant.accent,
                trackColor = MaterialTheme.colorScheme.outlineVariant, drawStopIndicator = {})
        }
        items(detail.plan.size) { index ->
            val step = detail.plan[index]
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Surface(shape = RoundedCornerShape(8.dp),
                    color = if (step.status == "completed") ShadowTone.Green.accent else MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = if (step.status == "completed") ShadowTone.Green.onAccent else MaterialTheme.colorScheme.onSurface) {
                    Box(Modifier.sizeIn(minWidth = 28.dp, minHeight = 28.dp), contentAlignment = Alignment.Center) {
                        if (step.status == "completed") Icon(Icons.Outlined.Check, "已完成", Modifier.size(16.dp))
                        else Text("${index + 1}", style = MaterialTheme.typography.labelMedium)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(step.content, color = if (step.status == "completed") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                    if (step.status == "in_progress") Text("正在处理", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (detail.planTruncated) item { Text("仅显示前 100 项计划。", style = MaterialTheme.typography.labelSmall) }
        if (pending.isNotEmpty()) item { SectionTitle("等待确认的操作") }
        items(pending, key = { it.id }) { command ->
            ShadowCard(padding = 14.dp) {
                Text(command.label + command.text.takeIf(String::isNotBlank)?.let { "：$it" }.orEmpty())
                if (command.versionConflict) {
                    Text("事项已更新，旧操作未执行。请核对最新内容。")
                    if (command.action == "work.resume" && "work.resume" in detail.allowedActions) {
                        TextButton(onClick = { vm.recoverWorkDraft(command) },
                            enabled = draft.isBlank() && !state.bot.busy && !state.connecting) { Text("取回补充内容") }
                        if (draft.isNotBlank()) Text("已有草稿，请先保留或清空草稿。")
                    }
                }
                PendingCommandActions(command, state, vm, "按原编号重试")
            }
        }
        if ("work.resume" in detail.allowedActions) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("继续这件事")
                ShadowTextField(draft, vm::workDraft, label = { Text("补充要求、退回理由或复核范围") }, minLines = 2, maxLines = 6,
                    isError = draft.length > 4000, supportingText = { if (draft.length > 3600) Text("${draft.length} / 4000") },
                    modifier = Modifier.fillMaxWidth())
                Button(onClick = { vm.submitWork("work.resume") }, enabled = draft.isNotBlank() && draft.length <= 4000 && !state.bot.busy && !state.bot.needsLogin && pending.isEmpty(),
                    modifier = Modifier.fillMaxWidth()) { Text("继续处理") }
            }
        }
        if (detail.confirmed) item { Text("已确认此版本") }
        if ("work.confirm" in detail.allowedActions && "resultConfirmation" in state.bot.capabilities) item {
            Button(onClick = { vm.submitWork("work.confirm") },
                enabled = !state.bot.busy && !state.bot.needsLogin && pending.isEmpty()) { Text("确认此版本") }
        }
        if (work.state == "completed" && "resultConfirmation" in state.bot.capabilities) item {
            key(work.id, work.version, state.bot.asideScope) {
                val scope = rememberCoroutineScope()
                var review by remember { mutableStateOf("") }
                var reading by remember { mutableStateOf(false) }
                Column {
                    TextButton(enabled = !reading && !state.bot.offline && !state.bot.needsLogin, onClick = {
                        reading = true
                        scope.launch {
                            try { review = vm.reviewWork(work) }
                            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                            catch (_: Exception) { review = "无法复核，请刷新并核对前置步骤。" }
                            finally { reading = false }
                        }
                    }) { Text(if (reading) "复核中…" else "独立复核摘录（只读）") }
                    if (review.isNotBlank()) Text(review)
                }
            }
        }
        if ("work.cancel" in detail.allowedActions) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InlineConfirmation("停止后续执行", "确认停止", enabled = !state.bot.busy && !state.bot.needsLogin && pending.isEmpty()) {
                    vm.submitWork("work.cancel")
                }
                Text("已产生的结果和外部操作会保留。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (detail.nextAction.isNotBlank()) item { Text(detail.nextAction) }
        detail.dependencyProgress.forEachIndexed { index, progress ->
            item {
                Column {
                    Text(progress)
                    detail.dependencyIds.getOrNull(index)?.takeIf(String::isNotBlank)?.let { id ->
                        TextButton(onClick = { vm.openWork(id) }) { Text("查看或退回此步骤") }
                    }
                }
            }
        }
        if (detail.inputProgress.isNotEmpty()) item {
            var showInputs by rememberSaveable(work.id) { mutableStateOf(false) }
            Column {
                TextButton(onClick = { showInputs = !showInputs }) { Text("补充记录 · " + detail.inputProgress.size) }
                if (showInputs) Text(detail.inputProgress.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            }
        }
        executionTimeline(detail.timeline, timelineExpanded) { timelineExpanded = !timelineExpanded }
        if (detail.runs.isNotEmpty()) item {
            TextButton(onClick = { runsExpanded = !runsExpanded }, modifier = Modifier.fillMaxWidth()) {
                Text("最近执行记录 · ${detail.runs.size}", Modifier.weight(1f))
                Icon(if (runsExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    if (runsExpanded) "收起执行记录" else "展开执行记录")
            }
        }
        if (runsExpanded) items(detail.runs, key = { it.id }) { run ->
            ShadowCard(padding = 16.dp) {
                WorkStatusPill(workState(run.state))
                if (run.startedAt > 0) Text("开始 · ${time(run.startedAt)}", style = MaterialTheme.typography.bodyMedium)
                if (run.finishedAt > 0) Text("结束 · ${time(run.finishedAt)}", style = MaterialTheme.typography.bodyMedium)
                if (run.result.isNotBlank()) Text(run.result)
                if (run.truncated) Text("本次结果已截短。", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    ShadowRefresh(state.bot.busy, vm::reloadWorkDetail, "刷新事项详情", Modifier.fillMaxSize(),
        enabled = !state.connecting && !state.bot.needsLogin) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable internal fun ArtifactScreen(state: ScreenState, vm: BotViewModel) {
    var saving by rememberSaveable { mutableStateOf<String?>(null) }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        vm.finishArtifactSave(saving, uri)
        saving = null
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val artifact = state.bot.artifactText?.takeIf { it.id == state.viewedArtifactId && it.workId == state.viewedWorkId }
    if (artifact == null && state.bot.busy) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BusyMark(Mark.Assistant, 28.dp) }
        return
    }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (artifact == null) item { Text("成果暂不可用，请返回事项重新查看。") }
        else {
            item {
                Text(artifact.name, style = MaterialTheme.typography.titleLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(artifact.name, artifact.text))) }
                    }) { Text("复制预览") }
                    val detail = state.bot.workDetail
                    val file = detail?.artifacts?.firstOrNull { it.id == artifact.id }
                    if (detail != null && file != null) {
                        val target = WorkArtifactTarget(detail.work.entryId, artifact.workId, file)
                        if (target.matches(state.bot)) {
                            TextButton(onClick = { saving = vm.prepareArtifactSave(target); save.launch(file.name) }) { Text("保存") }
                            TextButton(onClick = { vm.exportArtifact(target) }) { Text("分享") }
                        }
                    }
                    if (state.artifactOrigin == Destination.Chat) TextButton(onClick = {
                        vm.navigate(Destination.WorkDetail)
                        if (detail?.work?.id != artifact.workId) vm.reloadWorkDetail()
                    }) { Text("查看所属事项") }
                }
            }
            item { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
            item { ShadowCard(padding = 16.dp) {
                SelectionContainer {
                    if (artifact.name.substringAfterLast('.', "").lowercase() in setOf("md", "markdown")) MarkdownText(artifact.text)
                    else Text(artifact.text, style = MaterialTheme.typography.bodyLarge)
                }
            } }
            if (artifact.truncated) item { Text("仅显示前 64000 字，复制预览也只包含这部分内容。", style = MaterialTheme.typography.bodySmall) }
        }
    }
}
