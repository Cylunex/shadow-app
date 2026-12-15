package com.shadow.app

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.shadow.app.life.*
import com.shadow.life.ShadowApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal val defaultPins = listOf("cash", "meal", "training", "invest/plans")
internal val quickKeys = listOf("cash", "meal", "weigh", "note/new")

internal class ModuleLauncher(
    val features: Map<String, ModuleFeature>, val pins: List<String>, val recent: List<String>,
    val savePins: (List<String>) -> Unit, val open: (String) -> Unit, val pick: () -> Unit,
) {
    fun toggle(key: String) = savePins(if (key in pins) pins - key else pins + key)
    fun shortcuts(keys: List<String>, compact: Boolean = false): List<Shortcut> = keys.mapNotNull { key ->
        features[key]?.let { f -> Shortcut(if (compact) f.shortTitle else f.title, f.mark) { open(key) } }
    }
}

@Composable internal fun ModuleSwitchButton(open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(onClick = open, shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (shadowDark) colors.surfaceContainerHigh else colors.onSurface,
            contentColor = if (shadowDark) colors.onSurface else colors.surface,
        )) {
        MarkIcon(Mark.More, Modifier.size(17.dp), LocalContentColor.current)
        Spacer(Modifier.width(6.dp))
        Text("模块")
    }
}

@Composable internal fun moduleLauncher(state: ScreenState, vm: BotViewModel, search: () -> Unit): ModuleLauncher {
    val context = LocalContext.current
    val features = vm.features
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val prefs = remember(context) { context.getSharedPreferences("shadow_overview_layout", Context.MODE_PRIVATE) }
    fun read(key: String, default: String = "") = prefs.getString(key, default).orEmpty()
        .split(',').filter(features::containsKey).distinct()
    var pins by remember(prefs) { mutableStateOf(read("pins", defaultPins.joinToString(","))) }
    var recent by remember(prefs) { mutableStateOf(read("recent")) }
    var picker by remember { mutableStateOf(false) }
    var directoryOpen by rememberSaveable { mutableStateOf(false) }
    var tool by remember(state.bot.roles, state.bot.projectDirectory, state.bot.connected) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val launch = rememberLifeIntentLauncher(vm, state)
    val bot = state.bot
    val connected = state.assistantOnline
    val directory = bot.projectDirectory?.takeIf { connected }
    val projects = directory?.projects.orEmpty().filter {
        it.id in activeMobileProjects && (it.preview != null || directory?.nativeResources == true && it.weightTrend || directory?.projectActivity == true)
    }
    val roles = bot.roles.filterNot { it.archived }
    fun open(key: String) {
        val feature = features.getValue(key)
        if (state.destination == Destination.OverviewSearch) {
            focus.clearFocus()
            keyboard?.hide()
        }
        picker = false
        recent = (listOf(key) + recent).distinct().take(4)
        prefs.edit { putString("recent", recent.joinToString(",")) }
        fun workspace(page: LifeWorkspacePage) = launch(LifeWorkspaceActivity.intent(context, page))
        when {
            key == "today" -> workspace(LifeWorkspacePage.Today)
            key == "meals" -> workspace(LifeWorkspacePage.Meals)
            key == "weight" -> workspace(LifeWorkspacePage.Weight)
            key == "timeline" -> launch(LifeWorkspaceActivity.intent(context, LifeWorkspacePage.Today).setAction(LifeWorkspaceActivity.TIMELINE))
            key == "notes" -> vm.navigate(Destination.Library)
            key == "note/new" -> vm.newLocalNote()
            key == "sites" -> vm.openSites()
            key.startsWith("invest/") -> {
                val gateway = projects.find { it.id == "foliant" }
                if (!FoliantClient.configured && gateway != null) vm.navigate(Destination.Project(gateway.id, origin = state.destination))
                else vm.openInvestment(key.substringAfter('/'))
            }
            key == "chat" -> vm.enterAssistant()
            key == "roles" -> vm.navigate(Destination.Conversations)
            key == "settings" -> vm.navigate(Destination.Settings)
            key in assistantTools -> when {
                !connected || roles.isEmpty() -> vm.enterAssistant()
                assistantTools.getValue(key).second !in bot.capabilities && (state.directGateway || key != "work") ->
                    vm.shareError("当前助手服务未提供「${feature.title}」。")
                roles.size == 1 -> vm.openAssistantTool(roles.single().id, key)
                else -> tool = key
            }
            else -> scope.launch {
                val app = context.applicationContext as? ShadowApp
                val owner = withContext(Dispatchers.IO) { runCatching { app?.sessions?.active() }.getOrNull() }
                if (owner == null) workspace(LifeWorkspacePage.Today)
                else {
                    val day = LocalDate.now()
                    launch(when (key) {
                        "features" -> LifeFeatureDirectoryActivity.intent(context, owner, day)
                        "weigh" -> LifeDailyEntryActivity.weightIntent(context, owner, day)
                        "map" -> LifeTravelActivity.intent(context, owner).putExtra("mapTab", true)
                        else -> requireNotNull(feature.life).route(context, owner, day)
                    })
                }
            }
        }
    }
    val launcher = ModuleLauncher(features, pins, recent, savePins = { keys ->
        pins = keys.distinct().filter(features::containsKey)
        prefs.edit { putString("pins", pins.joinToString(",")) }
    }, open = ::open, pick = { picker = true })
    if (directoryOpen) FeatureDirectorySheet(null, launcher) { directoryOpen = false }
    if (picker) ModuleSheet({ picker = false }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("切换模块", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            DirectoryButton({ picker = false; directoryOpen = true })
            IconButton(onClick = { picker = false; search() }) { Icon(Icons.Outlined.Search, "搜索功能和记录") }
        }
        val active = (state.destination as? Destination.Module)?.module
        val columns = if (LocalDensity.current.fontScale > 1.35f) 2 else 3
        for (row in ShadowModule.entries.chunked(columns)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (module in row) {
                    val selected = active == module
                    Surface(onClick = { picker = false; if (!selected) vm.navigate(Destination.Module(module)) },
                        modifier = Modifier.weight(1f).fillMaxHeight(), shape = MaterialTheme.shapes.medium,
                        border = if (selected) BorderStroke(1.dp, module.mark.ink) else null,
                        color = when {
                            selected && shadowDark -> module.mark.tileColor
                            shadowDark -> MaterialTheme.colorScheme.surfaceContainerHigh
                            else -> MaterialTheme.colorScheme.surfaceContainerLow
                        }) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                MarkIcon(module.mark, Modifier.size(24.dp), module.mark.accent)
                                if (selected) Icon(Icons.Filled.Check, "当前模块", Modifier.size(18.dp), tint = module.mark.ink)
                            }
                            Text(module.title, style = MaterialTheme.typography.titleMedium)
                            Text(module.subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (recent.isNotEmpty()) {
            Text("最近使用", style = MaterialTheme.typography.titleMedium)
            for (key in recent) FeatureRow(launcher, features.getValue(key))
        }
        HorizontalDivider()
        for (key in listOf("today", "weight", "features").filterNot(recent::contains)) {
            val f = features.getValue(key)
            ShadowRow(f.mark, f.title, open = { open(key) })
        }
        for (project in projects) {
            ShadowRow(if (project.id == "foliant") Mark.Investment else Mark.Life,
                if (project.id == "life") "项目记录与对话" else project.name, project.preview.orEmpty(),
                open = { picker = false; vm.navigate(Destination.Project(project.id, origin = state.destination)) })
        }
        if (directory == null) DataCaption(when {
            state.bot.needsLogin || state.baseUrl.isEmpty() -> "连接助手服务后可读取项目目录。"
            bot.offline || bot.syncIssue != null || !bot.connected && bot.error != null -> "暂时无法读取项目目录。"
            !bot.connected || state.connecting -> "正在连接助手服务。"
            else -> "当前服务未提供项目目录。"
        })
        HorizontalDivider()
        AppearanceSettings()
        ModuleAccentSettings(active?.ordinal ?: 9)
    }
    tool?.let { key ->
        ModuleSheet({ tool = null }) {
            Text("选择伙伴", style = MaterialTheme.typography.titleLarge)
            for (role in roles) ShadowRow(Mark.Assistant, role.name, leading = { BotAvatar(role.name, role.id) },
                open = { tool = null; vm.openAssistantTool(role.id, key) })
        }
    }
    return launcher
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ModuleSheet(dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable internal fun FeatureRow(launcher: ModuleLauncher, feature: ModuleFeature, showModule: Boolean = false,
    location: String = feature.location, beforeOpen: () -> Unit = {}) {
    val pinned = feature.key in launcher.pins
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) { beforeOpen(); launcher.open(feature.key) }
            .heightIn(min = 56.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MarkTile(feature.mark, 36.dp)
            Column(Modifier.weight(1f)) {
                Text(feature.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (showModule) DataCaption(location)
            }
        }
        IconButton(onClick = { launcher.toggle(feature.key) }, modifier = Modifier.semantics {
            contentDescription = if (pinned) "从首页移除${feature.title}" else "固定到首页${feature.title}"
        }) {
            if (pinned) Icon(Icons.Filled.Star, null, tint = ShadowTone.Gold.accent)
            else MarkIcon(Mark.Pin, Modifier.size(21.dp), MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable internal fun FunctionResults(query: String, launcher: ModuleLauncher, navigate: (Destination) -> Unit,
    dedicated: Boolean = false) {
    val results = remember(query, launcher.features) { launcher.features.values.matchingFunctions(query) }
    val modules = ShadowModule.entries.filter { query in it.title }
    var expanded by rememberSaveable(query) { mutableStateOf(false) }
    if (results.isEmpty() && modules.isEmpty()) {
        if (dedicated) ShadowEmptyState(Mark.More, "没有匹配的功能，试试其他关键词。")
        return
    }
    ShadowCard(padding = 16.dp) {
        Text("功能与模块", style = MaterialTheme.typography.titleLarge)
        modules.forEach { module ->
            ShadowRow(module.mark, module.title, module.subtitle, open = { navigate(Destination.Module(module, fromSearch = true)) })
        }
        Column {
            for (hit in if (expanded) results else results.take(4)) {
                FeatureRow(launcher, hit.feature, showModule = true, location = hit.location.label)
            }
        }
        if (results.size > 4) TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起功能" else "查看全部 ${results.size} 个功能")
        }
    }
}
