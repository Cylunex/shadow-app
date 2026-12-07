package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.bot.EcosystemProject
import com.shadow.bot.ProjectActivity
import com.shadow.bot.ProjectDirectory
import com.shadow.bot.ProjectMessage
import com.shadow.bot.ProjectWork

@Composable internal fun ProjectActivityView(directory: ProjectDirectory, project: EcosystemProject, readable: Boolean,
    read: suspend () -> ProjectActivity, onBack: () -> Unit, onRefreshConnection: () -> Unit,
    openMessage: ((ProjectMessage) -> Unit)? = null, openWork: ((ProjectWork) -> Unit)? = null, header: @Composable () -> Unit = {}) {
    var revision by remember(directory, project) { mutableIntStateOf(0) }
    val result = readDomainData(directory, project, revision, readable && directory.projectActivity, read)
    val activity = result.value
    var manualRefresh by remember(directory, project) { mutableStateOf(false) }
    LaunchedEffect(result.loading) { if (!result.loading) manualRefresh = false }
    var selectedPartner by remember(directory, project) { mutableStateOf<String?>(null) }
    ProjectPage(project.title.ifBlank { project.name }, onBack,
        refresh = { if (readable) { manualRefresh = true; revision++ } else onRefreshConnection() },
        canRefresh = !readable || !result.loading, header = header) {
        if (readable && result.loading && (manualRefresh || activity == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (readable && result.error != null) item { Text(result.error, color = MaterialTheme.colorScheme.error) }
            when {
                !readable -> item { Text("连接恢复后会重新读取项目活动。") }
                activity == null -> Unit
                activity.messages.isEmpty() && activity.works.isEmpty() -> item { ShadowEmptyState(Mark.Assistant, "这个项目还没有对话或事项。") }
                else -> {
                    val partners = (activity.messages.map { it.entryId to it.entryName } + activity.works.map { it.entryId to it.entryName }).toMap()
                    val partner = selectedPartner?.takeIf { it in partners }
                    val messages = activity.messages.filter { partner == null || it.entryId == partner }
                    val works = activity.works.filter { partner == null || it.entryId == partner }
                    if (partners.size > 1) item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ShadowFilterChip(partner == null, { selectedPartner = null }, label = { Text("全部伙伴") })
                            for ((id, name) in partners) ShadowFilterChip(partner == id, { selectedPartner = id },
                                label = { Text(name.ifBlank { "伙伴" }) })
                        }
                    }
                    item { Text("最近对话 · ${messages.size}", style = MaterialTheme.typography.titleMedium) }
                    if (messages.isEmpty()) item { Text("当前范围暂无对话。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(messages) { message ->
                        val author = if (message.role == "user") "我" else message.entryName
                        val meta = listOf("与${message.entryName}的对话", contactTime(message.at).takeIf { message.at > 0 })
                            .filterNotNull().joinToString(" · ")
                        Box(Modifier.fillMaxWidth(), contentAlignment = if (message.role == "user") androidx.compose.ui.Alignment.CenterEnd else androidx.compose.ui.Alignment.CenterStart) {
                            ActivityEntry(title = author, meta = meta, preview = message.text, detailLabel = "消息内容", detail = message.text,
                                modifier = Modifier.fillMaxWidth(.9f), fromUser = message.role == "user",
                                action = openMessage?.let { "查看消息前后文" to { it(message) } })
                        }
                    }
                    item { Text("最近事项 · ${works.size}", style = MaterialTheme.typography.titleMedium) }
                    if (works.isEmpty()) item { Text("当前范围暂无事项。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(works) { work ->
                        val state = work.state.takeIf(String::isNotBlank)?.let(::workState) ?: "暂无状态"
                        ActivityEntry(title = work.goal.ifBlank { "事项 ${work.id}" }, meta = work.entryName, preview = "", status = state,
                            detailLabel = "事项结果", detail = work.result.ifBlank { "尚无结果。" }, modifier = Modifier.fillMaxWidth(),
                            action = openWork?.let { "打开事项详情" to { it(work) } })
                    }
                }
            }
        }
    }
}

@Composable private fun ActivityEntry(title: String, meta: String, preview: String, detailLabel: String, detail: String,
    modifier: Modifier = Modifier, fromUser: Boolean = false, status: String? = null, action: Pair<String, () -> Unit>? = null) {
    var expanded by remember(title, meta, preview, detail) { mutableStateOf(false) }
    ShadowCard(modifier = modifier, onClick = { expanded = !expanded }, padding = 16.dp,
        color = if (fromUser) Mark.Assistant.wash else MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (status != null) WorkStatusPill(status)
                Text(meta, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            if (expanded) {
                Text(detailLabel, style = MaterialTheme.typography.labelMedium)
                SelectionContainer { Text(detail) }
                if (detail.length == 600 || title.length == 600) Text("项目活动每个字段最多显示 600 字。", style = MaterialTheme.typography.bodySmall)
            } else if (preview.isNotBlank()) Text(preview, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (expanded) "收起" else "展开$detailLabel", style = MaterialTheme.typography.labelMedium, color = Mark.Assistant.ink)
            if (action != null) TextButton(onClick = action.second) { Text(action.first) }
        }
    }
}
