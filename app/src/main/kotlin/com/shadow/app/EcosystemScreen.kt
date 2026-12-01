package com.shadow.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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

internal enum class LocalShadowApp(val label: String, val purpose: String, val packageId: String) {
    Media("Media", "阅读、观看与收听", "com.shadow.media"),
    Link("Link", "网络与私有连接", "com.shadow.link");

    fun launchIntent(context: Context, commute: Boolean = false): Intent? {
        if (commute) {
            require(this == Media)
            return Intent(Intent.ACTION_VIEW, "shadowmedia://commute?minutes=20".toUri())
                .setPackage(packageId).takeIf { it.resolveActivity(context.packageManager) != null }
        }
        return context.packageManager.getLaunchIntentForPackage(packageId)
    }
}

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
    val context = LocalContext.current
    val launchLife = rememberLifeLauncher(vm, state)
    val previews = directory?.projects.orEmpty().filter(::hasContent)
    val entries = if (picking) previews else directory?.projects.orEmpty()
    var query by remember(state.baseUrl, directory?.connectionId, picking) { mutableStateOf("") }
    fun open(entry: EcosystemProject) { vm.navigate(Destination.Project(entry.id, picking)) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!picking) item { LifeWorkspace(launchLife) }
        if (picking && readable && native && "lifeRecordCards" in bot.capabilities) item {
            OutlinedButton(onClick = { launchLife(LifeWorkspacePage.Today) }) { Text("从生活记录选择卡片") }
        }
        if (!picking && previews.isNotEmpty()) item {
            Text("近期记录", style = MaterialTheme.typography.titleLarge)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(previews, key = { it.id }) { entry ->
                    AssistChip(onClick = { open(entry) }, label = { Text(entry.preview ?: "体重趋势") })
                }
            }
        }
        item { Text(if (picking) "选择来源项目" else "我的项目", style = MaterialTheme.typography.titleLarge) }
        if (picking && !native && bot.connected && !bot.offline && bot.syncIssue == null) {
            item { Text("当前服务尚未开放可分享的项目记录。") }
        } else if (directory == null) {
            item {
                val message = when {
                    bot.needsLogin || state.baseUrl.isEmpty() -> "连接助手服务后，可查看服务提供的项目和数据。"
                    bot.offline || bot.syncIssue != null || !bot.connected && bot.error != null -> "暂时无法读取项目目录。"
                    !bot.connected || state.connecting -> "正在连接助手服务。"
                    else -> "当前服务未提供项目目录。"
                }
                Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (bot.needsLogin || state.baseUrl.isEmpty()) TextButton(onClick = { vm.navigate(Destination.Settings) }) { Text("连接设置") }
                else TextButton(onClick = vm::refresh, enabled = !state.connecting && !bot.busy) { Text("重新读取") }
            }
        } else if (entries.isEmpty()) {
            item { Text(if (picking) "服务尚未提供可分享的项目记录。" else "服务尚未列出项目。") }
        } else {
            item {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text("搜索项目") }, modifier = Modifier.fillMaxWidth())
            }
            val matches = entries.filter { entry ->
                listOf(entry.name, entry.title, entry.description, entry.category, entry.preview.orEmpty())
                    .any { it.contains(query.trim(), ignoreCase = true) }
            }
            if (matches.isEmpty()) item { Text("没有匹配的项目。") }
            items(matches.sortedByDescending(::hasContent), key = { it.id }) { entry ->
                val row: @Composable () -> Unit = {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(listOf(entry.name, entry.title).filter(String::isNotBlank).distinct().joinToString(" · "),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (entry.description.isNotBlank()) Text(entry.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!picking && entry.id == "life") {
                            Text("进入生活工作区", style = MaterialTheme.typography.labelMedium)
                            if (canEnter(entry)) {
                                TextButton(onClick = { open(entry) }) {
                                    Text(if (catalog?.projectActivity == true) "项目记录与对话" else "查看项目记录")
                                }
                            }
                        }
                        else if (entry.preview != null) Text("查看${entry.preview}", style = MaterialTheme.typography.labelMedium)
                        else if (canEnter(entry)) Text("项目对话与事项", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (!picking && entry.id == "life") Surface(onClick = { launchLife(LifeWorkspacePage.Today) }, shape = MaterialTheme.shapes.medium, content = row)
                else if (canEnter(entry)) Surface(onClick = { open(entry) }, shape = MaterialTheme.shapes.medium, content = row)
                else Surface(shape = MaterialTheme.shapes.medium, content = row)
            }
        }
        if (!picking) {
            item { PersonalSites(vm::shareError) }
            item { Text("本机应用", style = MaterialTheme.typography.titleLarge) }
            item { LocalApplications(context, visible, vm::shareError) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun LifeWorkspace(launchLife: (LifeWorkspacePage) -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Life", style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { launchLife(LifeWorkspacePage.Today) }) { Text("进入生活") }
                OutlinedButton(onClick = { launchLife(LifeWorkspacePage.QuickRecord) }) { Text("快速记录") }
                TextButton(onClick = { launchLife(LifeWorkspacePage.Weight) }) { Text("体重趋势") }
            }
        }
    }
}

@Composable private fun LocalApplications(context: Context, visible: Boolean, onError: (String) -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            LocalShadowApp.entries.forEach { app ->
                val installed = remember(context, visible, app) { app.launchIntent(context) != null }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(app.label, style = MaterialTheme.typography.titleMedium)
                        Text(app.purpose, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { openLocalApp(context, app, false, onError) }, enabled = installed) {
                        Text(if (installed) "打开" else "不可用")
                    }
                }
                if (app == LocalShadowApp.Media && installed) {
                    val hasCommute = remember(context, visible) { app.launchIntent(context, commute = true) != null }
                    if (hasCommute) TextButton(onClick = { openLocalApp(context, app, true, onError) }) { Text("通勤听 20 分钟") }
                }
            }
        }
    }
}

private fun openLocalApp(context: Context, app: LocalShadowApp, commute: Boolean, report: (String) -> Unit) {
    try {
        val intent = app.launchIntent(context, commute) ?: throw ActivityNotFoundException()
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) { report("当前手机无法打开 ${app.label}。") }
    catch (_: SecurityException) { report("当前手机无法打开 ${app.label}。") }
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
    Surface(onClick = open, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(record.title, style = MaterialTheme.typography.titleMedium)
            if (record.detail.isNotBlank()) Text(record.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("查看${ref.label}", style = MaterialTheme.typography.labelMedium)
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
