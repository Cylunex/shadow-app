package com.shadow.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.ui.Alignment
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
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
    val source = if (state.destination == Destination.Library) state.libraryOrigin else state.destination
    val route = when (val destination = source) {
        is Destination.Project -> destination
        is Destination.Resource -> destination.origin as? Destination.Project
        else -> null
    }
    return remember(route, state.bot.projectDirectory, state.bot.needsLogin) { ProjectBrowseMemory() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun EcosystemScreen(state: ScreenState, vm: BotViewModel,
    memory: ProjectBrowseMemory = rememberProjectBrowseMemory(state),
    startSearch: () -> Unit = { vm.navigate(Destination.OverviewSearch) }) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val bot = state.bot
    val catalog = bot.projectDirectory.takeUnless { state.connecting || bot.needsLogin }
    val readable = visible && state.assistantOnline
    val directory = catalog.takeIf { readable }
    val route = state.destination as? Destination.Project
    val picking = state.destination == Destination.ResourcePicker || route?.picking == true
    val native = catalog?.nativeResources == true
    fun hasContent(project: EcosystemProject) = project.preview != null || native && project.weightTrend
    fun canEnter(project: EcosystemProject) = hasContent(project) || !picking && catalog?.projectActivity == true
    val project = catalog?.projects?.firstOrNull { it.id == route?.id && canEnter(it) }
    if (route != null) {
        if (catalog != null && project != null && (!picking || native)) {
            ProjectDataView(catalog, project, readable, native, route, vm, memory)
        } else {
            val message = when {
                bot.needsLogin -> "当前连接已失效，重新连接后可查看此项目。"
                state.connecting || !bot.connected || bot.offline -> "连接恢复后可重新读取此项目。"
                picking && !native -> "当前服务未提供可选择的原生记录。"
                else -> "此项目已从目录移除或关闭了数据访问。"
            }
            ProjectPage(project?.title?.ifBlank { project.name } ?: "项目内容",
                onBack = { vm.navigate(if (picking) Destination.ResourcePicker else route.origin) },
                refresh = vm::refresh, canRefresh = !state.connecting) {
                Text(message, Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                ShadowCard(padding = 14.dp) {
                    ShadowRow(Mark.Life, "从生活记录选择卡片", open = { launchLife(LifeWorkspacePage.Today) })
                }
            }
            when {
                directory == null -> item { Text(unavailable) }
                !native || projects.isEmpty() -> item { ShadowEmptyState(Mark.Library, "服务尚未提供可分享的项目记录。") }
                else -> items(projects, key = { it.id }) { entry ->
                    ShadowCard(padding = 14.dp) {
                        val mark = when (entry.id) {
                            "life" -> Mark.Life
                            "foliant" -> Mark.Investment
                            else -> Mark.Library
                        }
                        ShadowRow(mark, "查看${entry.preview ?: "体重趋势"}", entry.name, titleMaxLines = 2,
                            open = { vm.navigate(Destination.Project(entry.id, true)) })
                    }
                }
            }
        }
        return
    }
    val life = entries.firstOrNull { it.id == "life" && canEnter(it) }
    val foliant = entries.firstOrNull { it.id == "foliant" && canEnter(it) }
    val launcher = moduleLauncher(state, vm, startSearch)
    OverviewHome(state, vm, directory, life, foliant, startSearch, launcher)
}

internal class RecentReading<T> {
    var value by mutableStateOf<T?>(null)
        private set
    var failure by mutableStateOf<Exception?>(null)
        private set
    private var loadedAt: Long? = null
    private var job: kotlinx.coroutines.Job? = null

    fun invalidate() {
        job?.cancel()
        loadedAt = null
    }

    fun load(scope: kotlinx.coroutines.CoroutineScope, read: suspend () -> T) {
        if (job?.isActive == true || loadedAt?.let { android.os.SystemClock.elapsedRealtime() - it < 300_000 } == true) return
        job = scope.launch {
            failure = null
            try {
                val result = read()
                ensureActive()
                value = result
                loadedAt = android.os.SystemClock.elapsedRealtime()
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                ensureActive()
                if (error is ApiFailure && error.status in setOf(401, 403)) value = null
                failure = error
            }
        }
    }
}

@Composable internal fun RecentProjectRecord(directory: ProjectDirectory?, project: EcosystemProject?, vm: BotViewModel, refresh: Int = 0) {
    if (directory == null || project?.preview == null) return
    val reading = vm.projectSummary(directory, project)
    fun load() = reading.load(vm.viewModelScope) {
        if (directory.resourceLists) vm.readResourceList(directory, project, null).items.take(1)
        else vm.readProjectPreview(directory, project).items.take(1)
    }
    LaunchedEffect(reading, refresh) { load() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        reading.value?.firstOrNull()?.let { row ->
            val ref = row.ref?.takeIf { directory.nativeResources }
            if (ref != null) TextButton(onClick = { vm.openProjectResource(directory, ref) }) { Text(row.title) }
            else Text(row.title, style = MaterialTheme.typography.titleMedium)
            if (row.detail.isNotBlank()) Text(row.detail, style = MaterialTheme.typography.bodyMedium)
        }
        val failure = reading.failure
        when {
            failure != null -> {
                Text(domainReadError(failure), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { load() }) { Text("重试摘要") }
            }
            reading.value == null -> Text("正在读取近期记录…", style = MaterialTheme.typography.bodySmall)
            reading.value?.isEmpty() == true -> Text("暂无近期记录", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ProjectDataView(directory: ProjectDirectory, project: EcosystemProject,
    readable: Boolean, native: Boolean, route: Destination.Project, vm: BotViewModel, memory: ProjectBrowseMemory) {
    val picking = route.picking
    val screen by vm.state.collectAsState()
    fun current() = vm.state.value.bot.projectDirectory == directory && !vm.state.value.connecting
    val domains = project.preview != null || native && project.weightTrend
    var activityTab by androidx.compose.runtime.saveable.rememberSaveable(directory.generation, directory.epoch, project.id, picking) { mutableStateOf(!domains) }
    val header: @Composable () -> Unit = {
        if (!picking && domains && directory.projectActivity) {
            ShadowTabs(linkedMapOf("records" to "项目记录", "activity" to "对话与事项"),
                if (activityTab) "activity" else "records", { activityTab = it == "activity" },
                Modifier.padding(horizontal = 20.dp))
        }
    }
    val back = { vm.navigate(if (picking) Destination.ResourcePicker else route.origin) }
    if (!picking && directory.projectActivity && activityTab) {
        ProjectActivityView(directory, project, readable, read = { vm.readProjectActivity(directory, project) },
            onBack = back, onRefreshConnection = vm::refresh,
            openMessage = if (readable && "messageContext" in screen.bot.capabilities) ({ if (current()) vm.openProjectMessage(it) }) else null,
            openWork = if (readable && "workDetails" in screen.bot.capabilities) ({ if (current()) vm.openProjectWork(it) }) else null,
            header = header)
    } else {
        ProjectRecords(directory, project, readable, native, picking, read = { cursor ->
            if (directory.resourceLists) vm.readResourceList(directory, project, cursor)
            else vm.readProjectPreview(directory, project).let { ResourceListPage(it.projectId, it.title, it.items, null) }
        }, onBack = back, onRefreshConnection = vm::refresh,
            onOpen = { if (current()) vm.openProjectResource(directory, it) },
            onCollect = { if (current()) vm.collectReference(it) },
            onDiscuss = { if (current()) vm.discussInAssistant(it) }, memory = memory, header = header)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ProjectPage(title: String, onBack: () -> Unit, refresh: () -> Unit, canRefresh: Boolean,
    header: @Composable () -> Unit = {}, content: @Composable () -> Unit,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)) {
        ShadowTopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回项目目录") }
            }, actions = { ShadowRefreshButton("重新读取", canRefresh, refresh) }, scrollBehavior = scroll)
        header()
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ProjectRecords(directory: ProjectDirectory, project: EcosystemProject, readable: Boolean,
    native: Boolean, picking: Boolean, read: suspend (String?) -> ResourceListPage, onBack: () -> Unit,
    onRefreshConnection: () -> Unit, onOpen: (ResourceRef) -> Unit, onCollect: (String) -> Unit, onDiscuss: (String) -> Unit,
    memory: ProjectBrowseMemory = remember(directory, project) { ProjectBrowseMemory() },
    header: @Composable () -> Unit = {},
) {
    val paging = remember(memory, memory.revision) { mutableStateOf(memory.completed) }
    var attempt by remember(paging) { mutableIntStateOf(0) }
    val pages = paging.value
    LaunchedEffect(paging, attempt, readable) {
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
    ProjectPage(project.title.ifBlank { project.name }, onBack,
        refresh = { if (readable) memory.refresh() else onRefreshConnection() },
        canRefresh = !readable || project.preview == null || !pages.loading, header = header) {
        LazyColumn(Modifier.fillMaxSize(), state = memory.list, contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
            if (readable && pages.loaded && pages.error == null && rows.isEmpty() && pages.nextCursor == null) item {
                ShadowEmptyState(when (project.id) {
                    "life" -> Mark.Life
                    "foliant" -> Mark.Investment
                    else -> Mark.Library
                }, "项目中暂时没有可显示的记录。")
            }
            items(rows) { row ->
                val ref = row.ref?.takeIf { native }
                if (ref != null) {
                    NativeRecordRow(ref, row) { onOpen(ref) }
                } else if (picking) {
                    ShadowCard(padding = 12.dp) { Text(row.title, style = MaterialTheme.typography.titleMedium); DataCaption("此摘要未提供可插入的记录。") }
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
    val mark = when (ref.kind) {
        "life.meal" -> Mark.Meal
        "life.weightTrend" -> Mark.Health
        "life.money_entry", "life.purchase" -> Mark.Money
        "foliant.trade" -> Mark.Investment
        else -> if (ref.projectId == "life") Mark.Life else Mark.Library
    }
    ShadowCard(onClick = open, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MarkTile(mark, 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(ref.label, style = MaterialTheme.typography.labelSmall, color = mark.ink)
                Text(record.title, style = MaterialTheme.typography.titleMedium)
                if (record.detail.isNotBlank() && record.detail != record.title) Text(record.detail,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

internal data class DomainRead<T>(
    val value: T? = null, val error: String? = null, val status: Int? = null, val loading: Boolean = false,
)

@Composable internal fun <T> readDomainData(directory: ProjectDirectory?, target: Any, revision: Int,
    readable: Boolean, load: suspend () -> T): DomainRead<T> {
    val result = remember(directory, target) { mutableStateOf(DomainRead<T>()) }
    var loading by remember(directory, target, revision, readable) { mutableStateOf(readable) }
    LaunchedEffect(directory, target, revision, readable) {
        if (!readable) return@LaunchedEffect
        result.value = DomainRead(value = result.value.value)
        try {
            result.value = DomainRead(value = load())
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            val status = (failure as? ApiFailure)?.status
            result.value = DomainRead(result.value.value.takeUnless { status in setOf(401, 403, 404, 410) }, domainReadError(failure), status)
        }
        loading = false
    }
    return if (loading) DomainRead(value = result.value.value, loading = true) else result.value
}

internal fun domainReadError(failure: Exception) = when ((failure as? ApiFailure)?.status) {
    401 -> "登录已过期，请重新连接。"
    403 -> "当前连接没有读取此记录的权限。"
    404 -> "原记录已移除或来源已关闭。"
    409 -> "记录列表已变化，请重新读取。"
    else -> "暂时无法读取项目记录，请重试。"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ProjectRecordCard(source: String, record: ProjectRecord, onCollect: (String) -> Unit, onDiscuss: (String) -> Unit) {
    val text = listOf(source, record.title, record.detail).filter(String::isNotBlank).joinToString("\n")
    var menu by remember(record) { mutableStateOf(false) }
    ShadowCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(record.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "记录操作") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("存入资料") }, onClick = { menu = false; onCollect(text) })
                    DropdownMenuItem(text = { Text("带到助手草稿") }, onClick = { menu = false; onDiscuss(text) })
                }
            }
        }
        if (record.detail.isNotBlank()) DataCaption(record.detail)
    }
}
