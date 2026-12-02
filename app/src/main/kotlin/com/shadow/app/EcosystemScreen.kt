package com.shadow.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.bot.ApiFailure
import com.shadow.bot.EcosystemProject
import com.shadow.bot.ProjectDirectory
import com.shadow.bot.ProjectRecord
import com.shadow.bot.ResourceRef
import com.shadow.bot.ResourceListPage
import com.shadow.app.life.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal val activeMobileProjects = setOf("life", "foliant", "losna")

internal class ProjectBrowseMemory {
    var list = LazyListState()
        private set
    var completed = ProjectPages()
    var revision by mutableIntStateOf(0)
        private set
    fun refresh() {
        completed = ProjectPages()
        list = LazyListState()
        revision++
    }
}

@Composable internal fun rememberProjectBrowseMemory(state: ScreenState): ProjectBrowseMemory {
    val route = when (val destination = state.destination) {
        is Destination.Project -> destination
        is Destination.Resource -> destination.origin as? Destination.Project
        else -> null
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val readable = lifecycle.isAtLeast(Lifecycle.State.STARTED) && state.bot.connected && !state.connecting &&
        !state.bot.offline && !state.bot.needsLogin && state.bot.syncIssue == null
    return remember(route, state.bot.projectDirectory, readable) { ProjectBrowseMemory() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun EcosystemScreen(state: ScreenState, vm: BotViewModel,
    memory: ProjectBrowseMemory = rememberProjectBrowseMemory(state)) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val bot = state.bot
    val catalog = bot.projectDirectory.takeUnless { state.connecting || bot.needsLogin }
    val readable = visible && bot.connected && !bot.offline && bot.syncIssue == null
    val directory = catalog.takeIf { readable }
    val route = state.destination as? Destination.Project
    val picking = state.destination == Destination.ResourcePicker || route?.picking == true
    val native = catalog?.nativeResources == true
    fun hasContent(project: EcosystemProject) = project.preview != null || native && project.weightTrend
    fun canEnter(project: EcosystemProject) = hasContent(project) || !picking && catalog?.projectActivity == true
    val project = catalog?.projects?.firstOrNull { it.id == route?.id && canEnter(it) }
    if (route != null) {
        if (catalog != null && project != null && (!picking || native)) {
            ProjectDataView(catalog, project, readable, native, picking, vm, memory)
        } else {
            val message = when {
                bot.needsLogin -> "当前连接已失效，重新连接后可查看此项目。"
                state.connecting || !bot.connected || bot.offline -> "连接恢复后可重新读取此项目。"
                picking && !native -> "当前服务未提供可选择的原生记录。"
                else -> "此项目已从目录移除或关闭了数据访问。"
            }
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { vm.navigate(if (picking) Destination.ResourcePicker else Destination.Ecosystem) }) {
                    Text("返回项目目录")
                }
            }
        }
        return
    }
    val launchLife = rememberLifeLauncher(vm, state)
    val entries = directory?.projects.orEmpty().filter { it.id in activeMobileProjects }
    val unavailable = when {
        bot.needsLogin || state.baseUrl.isEmpty() -> "连接助手服务后可读取。"
        bot.offline || bot.syncIssue != null || !bot.connected && bot.error != null -> "暂时无法读取项目目录。"
        !bot.connected || state.connecting -> "正在连接助手服务。"
        else -> "当前服务未提供项目目录。"
    }
    if (picking) {
        val projects = entries.filter(::hasContent)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("选择来源项目", style = MaterialTheme.typography.titleLarge) }
            if (readable && native && "lifeRecordCards" in bot.capabilities) item {
                OutlinedButton(onClick = { launchLife(LifeWorkspacePage.Today) }) { Text("从生活记录选择卡片") }
            }
            when {
                directory == null -> item { Text(unavailable) }
                !native || projects.isEmpty() -> item { Text("服务尚未提供可分享的项目记录。") }
                else -> items(projects, key = { it.id }) { entry ->
                    OutlinedButton(onClick = { vm.navigate(Destination.Project(entry.id, true)) }) {
                        Text("查看${entry.preview ?: "体重趋势"}")
                    }
                }
            }
        }
        return
    }
    val life = entries.firstOrNull { it.id == "life" && canEnter(it) }
    val foliant = entries.firstOrNull { it.id == "foliant" && canEnter(it) }
    var search by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("全部") }
    val term = search.trim()
    fun show(label: String) = filter == "全部" || filter == label
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedTextField(search, { search = it.take(120) }, Modifier.fillMaxWidth(),
                label = { Text("搜索记录或事项") }, singleLine = true,
                shape = MaterialTheme.shapes.large,
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = if (search.isEmpty()) null else ({
                    IconButton(onClick = { search = "" }) { Icon(Icons.Outlined.Close, "清除搜索") }
                }))
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (label in listOf("全部", "生活", "投资", "助手")) {
                    FilterChip(selected = filter == label, onClick = { filter = label }, label = { Text(if (label == "助手") "助手事项" else label) })
                }
            }
        }
        if (show("生活")) item(key = "life") {
            OverviewCard("Life · 生活", Icons.Outlined.Home, colors.primaryContainer) {
                LocalLifeOverview(term, vm, state) {
                    if (term.isEmpty()) RecentProjectRecord(directory, life, vm)
                }
                Button(onClick = { launchLife(LifeWorkspacePage.Today) }) { Text("进入生活") }
                TextButton(onClick = { launchLife(LifeWorkspacePage.Weight) }) { Text("体重趋势") }
                if (life != null) TextButton(onClick = { vm.navigate(Destination.Project(life.id)) }) {
                    Text(if (directory?.projectActivity == true) "项目记录与对话" else "查看项目记录")
                }
            }
        }
        if (show("投资")) item(key = "foliant") {
            OverviewCard("Foliant · 投资", Icons.AutoMirrored.Outlined.List, colors.secondaryContainer) {
                if (FoliantClient.configured) {
                    InvestmentOverview(term, vm)
                    TextButton(onClick = { vm.navigate(Destination.Investments) }) { Text("查看本人投资组合") }
                } else {
                    if (foliant != null) Text("来自助手连接", Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelMedium)
                    if (term.isEmpty()) RecentProjectRecord(directory, foliant, vm)
                    else if (foliant != null) Text("此助手连接支持浏览近期成交。", Modifier.fillMaxWidth())
                    if (foliant != null) TextButton(onClick = { vm.navigate(Destination.Project(foliant.id)) }) {
                        Text(foliant.preview ?: "项目对话与事项")
                    } else {
                        Text(if (directory == null) unavailable else "当前连接未开放投资记录。", Modifier.fillMaxWidth())
                        if (bot.needsLogin || state.baseUrl.isEmpty()) TextButton(onClick = { vm.navigate(Destination.Settings) }) { Text("连接设置") }
                        else TextButton(onClick = vm::refresh, enabled = !state.connecting && !bot.busy) { Text("重新读取") }
                    }
                }
            }
        }
        if (show("助手")) item(key = "losna") {
            OverviewCard("Losna · 助手", Icons.Outlined.Face, colors.tertiaryContainer) {
                val roles = bot.roles.filterNot { it.archived }
                if (readable && !state.connecting && !bot.needsLogin && roles.isNotEmpty()) {
                    if ("workBrowse" in bot.capabilities) AssistantOverview(term, vm, roles.map { it.id }, state)
                    Text("进行中的事项 · ${roles.sumOf { it.activeWorks }}", Modifier.fillMaxWidth())
                } else Text(when {
                    bot.needsLogin -> "请重新连接助手账号。"
                    state.baseUrl.isBlank() -> "连接助手后可查看事项。"
                    bot.offline || bot.syncIssue != null -> "助手暂时离线。"
                    readable -> "暂无助手事项。"
                    else -> "正在连接助手。"
                }, Modifier.fillMaxWidth())
                TextButton(onClick = { vm.navigate(Destination.Conversations) }) { Text("查看助手会话") }
            }
        }
    }
}

@Composable private fun RecentProjectRecord(directory: ProjectDirectory?, project: EcosystemProject?, vm: BotViewModel) {
    if (directory == null || project?.preview == null) return
    var attempt by remember(directory, project) { mutableIntStateOf(0) }
    var record by remember(directory, project, attempt) { mutableStateOf<ProjectRecord?>(null) }
    var status by remember(directory, project, attempt) { mutableStateOf("正在读取近期记录…") }
    var failed by remember(directory, project, attempt) { mutableStateOf(false) }
    LaunchedEffect(directory, project, attempt) {
        try {
            val rows = if (directory.resourceLists) vm.readResourceList(directory, project, null).items
                else vm.readProjectPreview(directory, project).items
            record = rows.firstOrNull()
            status = if (record == null) "暂无近期记录" else ""
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            status = domainReadError(failure)
            failed = true
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        record?.let { row ->
            val ref = row.ref?.takeIf { directory.nativeResources }
            if (ref != null) TextButton(onClick = { vm.openProjectResource(directory, ref) }) { Text(row.title) }
            else Text(row.title, style = MaterialTheme.typography.titleMedium)
            if (row.detail.isNotBlank()) Text(row.detail, style = MaterialTheme.typography.bodyMedium)
        }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        if (failed) TextButton(onClick = { attempt++ }) { Text("重试摘要") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun OverviewCard(title: String, icon: ImageVector, tint: Color, actions: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column {
            Surface(color = tint) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null)
                    Text(title, style = MaterialTheme.typography.titleLarge)
                }
            }
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                actions()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ProjectDataView(directory: ProjectDirectory, project: EcosystemProject,
    readable: Boolean, native: Boolean, picking: Boolean, vm: BotViewModel, memory: ProjectBrowseMemory) {
    fun current() = vm.state.value.bot.projectDirectory == directory && !vm.state.value.connecting
    val domains = project.preview != null || native && project.weightTrend
    var activityTab by remember(directory, project, picking) { mutableStateOf(!domains) }
    Column(Modifier.fillMaxSize()) {
        if (!picking && domains && directory.projectActivity) Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !activityTab, onClick = { activityTab = false }, label = { Text("项目记录") })
            FilterChip(selected = activityTab, onClick = { activityTab = true }, label = { Text("对话与事项") })
        }
        if (!picking && directory.projectActivity && activityTab) {
            ProjectActivityView(directory, project, readable, read = { vm.readProjectActivity(directory, project) },
                onBack = { vm.navigate(Destination.Ecosystem) }, onRefreshConnection = vm::refresh)
        } else {
        ProjectRecords(directory, project, readable, native, picking, read = { cursor ->
            if (directory.resourceLists) vm.readResourceList(directory, project, cursor)
            else vm.readProjectPreview(directory, project).let { ResourceListPage(it.projectId, it.title, it.items, null) }
        }, onBack = { vm.navigate(if (picking) Destination.ResourcePicker else Destination.Ecosystem) },
            onRefreshConnection = vm::refresh, onOpen = { if (current()) vm.openProjectResource(directory,it) },
            onCollect = { if (current()) vm.collectReference(it) }, onDiscuss = { if (current()) vm.discussInAssistant(it) }, memory = memory)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ProjectRecords(directory: ProjectDirectory, project: EcosystemProject, readable: Boolean,
    native: Boolean, picking: Boolean, read: suspend (String?) -> ResourceListPage, onBack: () -> Unit,
    onRefreshConnection: () -> Unit, onOpen: (ResourceRef) -> Unit, onCollect: (String) -> Unit, onDiscuss: (String) -> Unit,
    memory: ProjectBrowseMemory = remember(directory, project, readable) { ProjectBrowseMemory() }) {
    val paging = remember(memory, memory.revision) { mutableStateOf(memory.completed) }
    var attempt by remember(paging) { mutableIntStateOf(0) }
    val pages = paging.value
    LaunchedEffect(paging, attempt) {
        if (!readable || project.preview == null || attempt == 0 && memory.completed.loaded) return@LaunchedEffect
        val cursor = paging.value.nextCursor
        paging.value = paging.value.copy(loading = true, error = null)
        try {
            val records = read(cursor)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val updated = paging.value.append(cursor, records)
            memory.completed = updated
            paging.value = updated
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            val status = (failure as? ApiFailure)?.status
            val retained = if (status == 401 || status == 403 || status == 404) {
                memory.completed = ProjectPages()
                memory.completed
            } else paging.value
            paging.value = retained.copy(loading = false, error = domainReadError(failure))
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = memory.list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onBack) { Text("返回项目目录") }
                TextButton(onClick = { if (readable) memory.refresh() else onRefreshConnection() },
                    enabled = !readable || project.preview == null || !pages.loading) { Text("重新读取") }
            }
            Text(project.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(project.title.ifBlank { project.name }, style = MaterialTheme.typography.headlineSmall)
        }
        if (readable && native && project.weightTrend) item {
            OutlinedButton(onClick = { onOpen(ResourceRef.weightTrend) }, modifier = Modifier.fillMaxWidth()) {
                Text("近 30 天体重趋势")
            }
        }
        project.preview?.let { title -> item {
            val heading = if (!directory.resourceLists) title else when (project.id) {
                "life" -> "餐食记录"
                "foliant" -> "成交记录"
                "novel" -> "我的书架"
                "mdc" -> "片库作品"
                else -> title
            }
            Text(heading, style = MaterialTheme.typography.titleMedium)
        } }
        if (!readable) item { Text("连接恢复后会重新读取项目记录。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        val rows = pages.items
        if (pages.loaded && rows.isEmpty() && pages.nextCursor == null) item { Text("项目中暂时没有可显示的记录。") }
        items(rows) { row ->
            val ref = row.ref?.takeIf { native }
            if (ref != null) {
                NativeRecordRow(ref, row) { onOpen(ref) }
            } else if (picking) {
                ListItem(headlineContent = { Text(row.title) }, supportingContent = { Text("此摘要未提供可插入的记录。") })
            } else {
                ProjectRecordCard("${project.name} · ${project.preview}", row,
                    onCollect = onCollect, onDiscuss = onDiscuss)
            }
        }
        if (readable && pages.loading && project.preview != null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        pages.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        if (readable && !pages.loading && (pages.nextCursor != null || pages.error != null)) item {
            OutlinedButton(onClick = { if (!paging.value.loading) { paging.value = pages.copy(loading = true); attempt++ } },
                modifier = Modifier.fillMaxWidth()) {
                Text(if (pages.error != null) "重试此页" else "加载更多")
            }
        }
    }
}

internal data class ProjectPages(
    val items: List<ProjectRecord> = emptyList(),
    val nextCursor: String? = null,
    val consumed: Set<String> = emptySet(),
    val loaded: Boolean = false,
    val loading: Boolean = true,
    val error: String? = null,
) {
    fun append(cursor: String?, page: ResourceListPage): ProjectPages {
        require(cursor == nextCursor && (!loaded || cursor != null)) { "记录列表已变化。" }
        val visited = if (cursor == null) consumed else consumed + cursor
        require(page.nextCursor == null || page.nextCursor !in visited) { "记录列表游标已失效，请重新读取。" }
        val seen = items.mapNotNullTo(mutableSetOf()) { it.ref }
        val additions = page.items.filter { it.ref?.let(seen::add) != false }
        return ProjectPages(items + additions, page.nextCursor, visited, loaded = true, loading = false)
    }
}

@Composable internal fun NativeRecordRow(ref: ResourceRef, record: ProjectRecord, open: () -> Unit) {
    val tint = when (ref.projectId) {
        "life" -> MaterialTheme.colorScheme.primaryContainer
        "foliant" -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.tertiaryContainer
    }
    Surface(onClick = open, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Surface(shape = MaterialTheme.shapes.small, color = tint) {
                Text("查看${ref.label}", Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
            }
            Text(record.title, style = MaterialTheme.typography.titleMedium)
            if (record.detail.isNotBlank()) Text(record.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal data class DomainRead<T>(val value: T? = null, val error: String? = null, val status: Int? = null)

@Composable internal fun <T> readDomainData(directory: ProjectDirectory?, target: Any, revision: Int,
    readable: Boolean, load: suspend () -> T): DomainRead<T> {
    val result = remember(directory, target, revision, readable) { mutableStateOf(DomainRead<T>()) }
    LaunchedEffect(result) {
        if (readable) try { result.value = DomainRead(value = load()) }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { result.value = DomainRead(error = domainReadError(failure), status = (failure as? ApiFailure)?.status) }
    }
    return result.value
}

private fun domainReadError(failure: Exception) = when ((failure as? ApiFailure)?.status) {
    401 -> "登录已过期，请重新连接。"
    403 -> "当前连接没有读取此记录的权限。"
    404 -> "原记录已移除或来源已关闭。"
    409 -> "记录列表已变化，请重新读取。"
    else -> "暂时无法读取项目记录，请重试。"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ProjectRecordCard(source: String, record: ProjectRecord, onCollect: (String) -> Unit, onDiscuss: (String) -> Unit) {
    val text = listOf(source, record.title, record.detail).filter(String::isNotBlank).joinToString("\n")
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(record.title, style = MaterialTheme.typography.titleMedium)
            if (record.detail.isNotBlank()) Text(record.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow {
                TextButton(onClick = { onCollect(text) }) { Text("存入资料") }
                TextButton(onClick = { onDiscuss(text) }) { Text("带到助手草稿") }
            }
        }
    }
}
