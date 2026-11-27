package com.shadow.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.shadow.bot.ProjectPreview
import kotlinx.coroutines.CancellationException

internal enum class LocalShadowApp(val label: String, val purpose: String, val packageId: String) {
    Life("Life", "饮食、健康与收支", "com.shadow.life"),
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

@Composable internal fun EcosystemScreen(state: ScreenState, vm: BotViewModel) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val bot = state.bot
    val catalog = bot.projectDirectory.takeUnless { state.connecting || bot.needsLogin }
    val readable = visible && bot.connected && !bot.offline && bot.syncIssue == null
    val directory = catalog.takeIf { readable }
    var selectedId by remember(state.baseUrl, catalog) { mutableStateOf<String?>(null) }
    val project = catalog?.projects?.find { it.id == selectedId && it.preview != null }
    var query by rememberSaveable(state.baseUrl) { mutableStateOf("") }
    val list = rememberLazyListState()
    if (catalog != null && project != null) {
        BackHandler { selectedId = null }
        ProjectDataView(catalog, project, readable, vm, onBack = { selectedId = null })
        return
    }
    val context = LocalContext.current
    val previews = directory?.projects.orEmpty().filter { it.preview != null }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (previews.isNotEmpty()) item {
            Text("近期记录", style = MaterialTheme.typography.titleLarge)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(previews, key = { it.id }) { entry ->
                    AssistChip(onClick = { selectedId = entry.id }, label = { Text(entry.preview.orEmpty()) })
                }
            }
        }
        item { Text("本机应用", style = MaterialTheme.typography.titleLarge) }
        item {
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    LocalShadowApp.entries.forEach { app ->
                        val installed = remember(context, visible, app) { app.launchIntent(context) != null }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                                Text(app.label, style = MaterialTheme.typography.titleMedium)
                                Text(app.purpose, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { openLocalApp(context, app, false, vm::shareError) }, enabled = installed) {
                                Text(if (installed) "打开" else "不可用")
                            }
                        }
                        if (app == LocalShadowApp.Media && installed) {
                            val hasCommute = remember(context, visible) { app.launchIntent(context, commute = true) != null }
                            if (hasCommute) TextButton(onClick = { openLocalApp(context, app, true, vm::shareError) }) { Text("通勤听 20 分钟") }
                        }
                    }
                }
            }
        }
        item { PersonalSites(vm::shareError) }
        item { Text("我的项目", style = MaterialTheme.typography.titleLarge) }
        if (directory == null) {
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
        } else if (directory.projects.isEmpty()) {
            item { Text("服务尚未列出项目。") }
        } else {
            item {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text("搜索项目") }, modifier = Modifier.fillMaxWidth())
            }
            val matches = directory.projects.filter { project ->
                listOf(project.name, project.title, project.description, project.category, project.preview.orEmpty())
                    .any { it.contains(query.trim(), ignoreCase = true) }
            }
            if (matches.isEmpty()) item { Text("没有匹配的项目。") }
            items(matches, key = { it.id }) { entry ->
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(listOf(entry.name, entry.title).filter(String::isNotBlank).distinct().joinToString(" · "),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (entry.description.isNotBlank()) Text(entry.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        entry.preview?.let { title ->
                            TextButton(onClick = { selectedId = entry.id }) { Text("查看$title") }
                        }
                    }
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
@Composable private fun ProjectDataView(directory: ProjectDirectory, project: EcosystemProject, readable: Boolean, vm: BotViewModel, onBack: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var preview by remember(directory, project, revision, readable) { mutableStateOf<ProjectPreview?>(null) }
    var error by remember(directory, project, revision, readable) { mutableStateOf<String?>(null) }
    LaunchedEffect(directory, project, revision, readable) {
        if (!readable) return@LaunchedEffect
        try { preview = vm.readProjectPreview(directory, project) }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            error = when ((failure as? ApiFailure)?.status) {
                404 -> "这个项目的数据预览已关闭。"
                401, 403 -> "当前连接没有读取这些记录的权限。"
                else -> "暂时无法读取项目记录，请重试。"
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onBack) { Text("返回项目目录") }
                TextButton(onClick = { if (readable) revision++ else vm.refresh() }, enabled = !readable || preview != null || error != null) { Text("重新读取") }
            }
            Text(project.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(project.preview.orEmpty(), style = MaterialTheme.typography.headlineSmall)
        }
        if (!readable) item { Text("连接恢复后会重新读取项目记录。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else if (preview == null && error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        if (preview?.items?.isEmpty() == true) item { Text("项目中暂时没有可显示的记录。") }
        items(preview?.items.orEmpty()) { record ->
            ProjectRecordCard("${project.name} · ${project.preview}", record,
                onCollect = { if (vm.state.value.bot.projectDirectory == directory && !vm.state.value.connecting) vm.collectReference(it) },
                onDiscuss = { if (vm.state.value.bot.projectDirectory == directory && !vm.state.value.connecting) vm.discussInAssistant(it) })
        }
    }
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
