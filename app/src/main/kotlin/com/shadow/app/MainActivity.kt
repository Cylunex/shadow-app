package com.shadow.app

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import com.shadow.app.life.LocalLifeLaunch
import com.shadow.app.life.LIFE_SHELL_NAVIGATION
import com.shadow.app.life.LifeShellDestination
import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import android.Manifest
import android.net.Uri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.shadow.app.life.MealPhotoVault
import com.shadow.life.ShadowApp
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.text.style.TextOverflow
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Add
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shadow.bot.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[BotViewModel::class.java] }
    private val lifeLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val destination = LifeShellDestination.fromResult(result.resultCode)
        if (destination == null) model.finishLife(result.resultCode == RESULT_OK, result.data)
        else model.switchFromLife(destination)
    }
    internal fun openLife(intent: Intent, direct: Boolean) {
        if (model.beginLife(direct)) {
            try { lifeLauncher.launch(intent.putExtra(LIFE_SHELL_NAVIGATION, !direct)) }
            catch (_: RuntimeException) { model.cancelLifeLaunch() }
        }
    }
    internal var searchShortcut: (() -> Unit)? = null

    override fun onKeyShortcut(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_K && (event.isCtrlPressed || event.isMetaPressed)) {
            searchShortcut?.let { if (event.repeatCount == 0) it(); return true }
        }
        return super.onKeyShortcut(keyCode, event)
    }

    private var pendingCollection by mutableStateOf<String?>(null)
    private fun receiveShare(incoming: Intent?) {
        if (incoming == null) return
        incoming.getStringExtra("bot-entry")?.let {
            model.openNotification(it, incoming.getStringExtra("bot-session"))
            incoming.removeExtra("bot-entry")
            incoming.removeExtra("bot-session")
        }
        try {
            if (incoming.action == ACTION_COLLECT_TEXT) {
                val text = incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                incoming.removeExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrBlank() && text.length <= PersonalLibraryFile.maxBody) pendingCollection = text
                else model.shareError("请分享可收录的文字，最多 ${PersonalLibraryFile.maxBody} 字。")
                return
            }
            @Suppress("DEPRECATION")
            val files: List<Uri> = when (incoming.action) {
                Intent.ACTION_SEND -> listOfNotNull(incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                Intent.ACTION_SEND_MULTIPLE -> incoming.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                else -> emptyList()
            }
            val key = if (incoming.action == Intent.ACTION_PROCESS_TEXT) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
            val text = SharedText.read(if (files.isNotEmpty()) Intent.ACTION_SEND else incoming.action,
                if (files.isNotEmpty()) "text/plain" else incoming.type, incoming.getCharSequenceExtra(key))
            if (text != null || files.isNotEmpty()) model.receiveShare(text, files)
            incoming.removeExtra(key)
            incoming.removeExtra(Intent.EXTRA_STREAM)
        } catch (_: Exception) { model.shareError("无法接收这段文字，请分享不超过 4000 字的纯文本。") }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receiveShare(intent) }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pending-library-text", pendingCollection)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        applyShadowTheme()
        super.onCreate(savedInstanceState)
        (application as? ShadowApp)?.let { life -> lifecycleScope.launch { MealPhotoVault.recoverActive(life) } }
        pendingCollection = savedInstanceState?.getString("pending-library-text")
        if (savedInstanceState == null) receiveShare(intent)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            CompositionLocalProvider(LocalLifeLaunch provides ::openLife) { BotTheme { BotApp(model, pendingCollection) { pendingCollection = null } } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun BotApp(vm: BotViewModel, incomingLibraryText: String?, onCollectionOpened: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(incomingLibraryText, state.connecting) {
        if (incomingLibraryText != null && !vm.state.value.connecting) {
            vm.collectReference(incomingLibraryText)
            onCollectionOpened()
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) vm.foreground(true)
            if (event == Lifecycle.Event.ON_STOP) vm.foreground(false)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); vm.foreground(false) }
    }
    BotScreen(state, vm)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun BotScreen(state: ScreenState, vm: BotViewModel) {
    WorkspaceScreen(state, vm)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun WorkspaceScreen(state: ScreenState, vm: BotViewModel) {
    val overviewPages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val projectBrowser = rememberProjectBrowseMemory(state)
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val returningToSearch = (state.destination as? Destination.Module)?.fromSearch == true
    val startSearch: () -> Unit = {
        if (!returningToSearch) overviewPages.removeState("search-" + vm.overviewSessionKey)
        vm.navigate(Destination.OverviewSearch)
    }
    if (activity != null && (state.destination == Destination.Ecosystem || state.destination is Destination.Module)) {
        DisposableEffect(activity, vm, overviewPages, returningToSearch) {
            activity.searchShortcut = startSearch
            onDispose { activity.searchShortcut = null }
        }
    }
    val chatListState = remember(state.baseUrl, state.bot.selected, state.bot.projectDirectory?.connectionId) { LazyListState() }
    val searchListState = key(vm.overviewSessionKey, state.bot.selected, state.bot.searchQuery) {
        rememberLazyListState()
    }
    val contextPage = state.bot.messageContext
    val contextList = key(vm.overviewSessionKey, state.bot.selected, contextPage?.identity) {
        val index = contextPage?.items?.indexOfFirst { it.id == contextPage.anchor.id && it.role == contextPage.anchor.role } ?: -1
        rememberLazyListState(initialFirstVisibleItemIndex = index + 1)
    }
    val workListState = key(vm.overviewSessionKey, state.bot.selected, state.bot.workBrowser.query, state.bot.workBrowser.status) {
        rememberLazyListState()
    }
    val role = state.bot.roles.find { it.id == state.bot.selected }
    val parent = when (val destination = state.destination) {
        is Destination.Resource -> destination.origin
        is Destination.Project -> if (destination.picking) Destination.ResourcePicker else destination.origin
        Destination.ResourcePicker -> Destination.Chat
        is Destination.InvestmentTrade -> destination.origin
        is Destination.InvestmentHolding -> destination.origin
        is Destination.InvestmentSearch -> destination.origin
        Destination.Library -> state.libraryOrigin
        Destination.Chat -> state.chatOrigin
        Destination.Investments -> state.investmentOrigin
        Destination.OverviewSearch -> state.searchOrigin
        Destination.Conversations -> state.contactsOrigin
        is Destination.Module -> if (destination.fromSearch) Destination.OverviewSearch else Destination.Ecosystem
        Destination.Profile -> Destination.Ecosystem
        Destination.Settings -> state.settingsOrigin
        Destination.MessageContext -> state.messageContextOrigin
        Destination.WorkDetail -> state.workOrigin
        Destination.ArtifactPreview -> state.artifactOrigin
        Destination.Search -> Destination.Chat
        Destination.AttachmentPreview -> state.attachmentOrigin
        Destination.Commitments -> if (state.agendaCommitmentId != null) Destination.Agenda else state.toolOrigin
        Destination.Agenda, Destination.Progress, Destination.Persona, Destination.Memories, Destination.Browser, Destination.Growth -> state.toolOrigin
        else -> Destination.Conversations
    }
    var memoryDraftDirty by remember(state.bot.memoryBrowser.detail?.item?.id) { mutableStateOf(false) }
    val dirty = state.destination == Destination.Persona && state.personaDraft != state.persona ||
        state.destination == Destination.Memories && memoryDraftDirty
    val back = rememberDraftBack(dirty,
        busy = state.destination in setOf(Destination.Persona, Destination.Memories) && state.bot.busy) {
        when {
            state.destination == Destination.Memories && state.bot.memoryBrowser.detail != null -> vm.closeMemory()
            state.destination == Destination.Browser && state.bot.currentBrowserPage != null -> vm.closeBrowserPage()
            else -> vm.navigate(parent)
        }
    }
    var lastPage by remember { mutableStateOf<Pair<Destination, Destination>?>(null) }
    val direction = remember(state.destination) {
        lastPage?.let { (previous, previousParent) ->
            when {
                previous.isHomeTab && state.destination.isHomeTab -> 0
                previousParent == state.destination -> -1
                else -> 1
            }
        }
    }
    SideEffect { lastPage = state.destination to parent }
    val investmentDestination = when (val current = state.destination) {
        Destination.Investments, is Destination.InvestmentTrade, is Destination.InvestmentHolding, is Destination.InvestmentSearch -> true
        is Destination.Resource -> current.ref.kind == "foliant.trade" && FoliantClient.configured
        else -> false
    }
    val investmentIdentity by FoliantClient.identityChanges.collectAsState()
    val frameScope = listOf(vm.overviewSessionKey, investmentIdentity, state.bot.projectDirectory,
        state.bot.needsLogin)
    val resource = state.destination as? Destination.Resource
    val nativeResource = resource != null &&
        !(resource.ref.kind == "foliant.trade" && '_' in resource.ref.id && FoliantClient.configured)
    BackHandler(state.destination != Destination.Ecosystem) { back() }
    var menuOpen by remember(state.destination) { mutableStateOf(false) }
    if (menuOpen) ChatToolsSheet(state, vm, { menuOpen = false })
    val scrollBehavior = key(state.destination) { TopAppBarDefaults.pinnedScrollBehavior() }
    Scaffold(modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background, bottomBar = {
        if (state.destination.isHomeTab) ShadowNavigation(state.destination) { if (it == Destination.Conversations) vm.enterAssistant() else vm.navigate(it) }
    }, topBar = {
        if (!investmentDestination && !nativeResource && state.destination !is Destination.Project && state.destination !is Destination.Module &&
            state.destination !in setOf(Destination.Ecosystem, Destination.Profile, Destination.Library, Destination.MessageContext)) ShadowTopAppBar(scrollBehavior = scrollBehavior, title = {
            if (state.destination == Destination.Chat) Row(
                modifier = Modifier.clickable(onClickLabel = "打开我的伙伴") { vm.navigate(Destination.Conversations) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BotAvatar(role?.name ?: "S", role?.id.orEmpty(), 34.dp)
                Column {
                    Text(role?.name ?: "聊天", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (state.bot.syncIssue != null) "连接恢复后会自动更新" else "我的伙伴 ›", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else Text(when (val destination = state.destination) {
            is Destination.Project -> state.bot.projectDirectory?.projects?.find { it.id == destination.id }?.title?.ifBlank { destination.id } ?: "项目内容"
            is Destination.Resource -> destination.ref.label
            Destination.ResourcePicker -> "选择项目卡片"
            is Destination.InvestmentTrade -> "成交详情"
            is Destination.InvestmentHolding -> "持仓详情"
            is Destination.InvestmentSearch -> "投资搜索"
            Destination.Investments -> "投资组合"
            is Destination.Module -> destination.module.title
            Destination.Ecosystem -> "今日概览"
            Destination.OverviewSearch -> "搜索"
            Destination.Profile -> "我的"
            Destination.Library -> "我的资料"
            Destination.Conversations -> "我的助手"
            Destination.Chat -> role?.name ?: "聊天"
            Destination.Search -> "搜索聊天记录"
            Destination.MessageContext -> "消息前后文"
            Destination.Settings -> "连接设置"
            Destination.CreateRole -> "新的伙伴"
            Destination.Agenda -> "今日安排"
            Destination.Progress -> "事项与成果"
            Destination.WorkDetail -> "事项详情"
            Destination.ArtifactPreview -> "成果预览"
            Destination.AttachmentPreview -> "附件"
            Destination.Memories -> "共享记忆"
            Destination.Browser -> "浏览器接手"
            Destination.Commitments -> "持续事项"
            Destination.Growth -> "成长手记"
            Destination.Persona -> "角色与人设"
        }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
            if (!state.destination.isHomeTab) IconButton(onClick = back) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
            }
        }, actions = {
            if (state.destination.isHomeTab) {
                IconButton(onClick = { vm.navigate(Destination.Settings) },
                    modifier = Modifier.semantics { contentDescription = "连接设置" }) { MarkIcon(Mark.Settings) }
                if (state.destination == Destination.Conversations && "createRole" in state.bot.capabilities) IconButton(onClick = { vm.navigate(Destination.CreateRole) }) { Icon(Icons.Outlined.Add, "添加伙伴") }
            } else if (state.destination == Destination.Chat) {
                if ("messageHistory" in state.bot.capabilities) {
                    IconButton(onClick = { vm.navigate(Destination.Search) }) {
                        Icon(Icons.Outlined.Search, "搜索聊天记录")
                    }
                }
                IconButton(onClick = { menuOpen = true }) { Icon(Icons.Outlined.MoreVert, "聊天选项") }
            } else {
                val canRead = !state.connecting && !state.bot.needsLogin && !state.bot.busy
                when (state.destination) {
                    Destination.WorkDetail -> ShadowRefreshButton("刷新事项", canRead, vm::reloadWorkDetail)
                    Destination.ArtifactPreview -> ShadowRefreshButton("刷新成果", canRead, vm::reloadWorkDetail)
                    Destination.Agenda -> if ("agenda" in state.bot.capabilities) {
                        ShadowRefreshButton("刷新今日安排", canRead, vm::refreshAgenda)
                    }
                    Destination.Progress -> if ("workBrowse" in state.bot.capabilities) {
                        ShadowRefreshButton("刷新事项", canRead && !state.bot.workBrowser.loading, vm::reloadWorks)
                    }
                    Destination.Commitments -> if ("commitmentDetails" in state.bot.capabilities) {
                        ShadowRefreshButton("刷新持续事项", canRead && !state.bot.commitments.loading, vm::reloadCommitments)
                    }
                    Destination.Memories -> if ("memoryBrowse" in state.bot.capabilities && state.bot.memoryBrowser.detail == null) {
                        ShadowRefreshButton("刷新记忆", canRead && !state.bot.memoryBrowser.loading, vm::reloadMemories)
                    }
                    Destination.Growth -> if ("growth" in state.bot.capabilities) {
                        ShadowRefreshButton("刷新成长手记", canRead && !state.bot.growth.loading, vm::reloadGrowth)
                    }
                    Destination.Browser -> {
                        val page = state.bot.currentBrowserPage
                        if (page != null) BrowserPageTextAction(page)
                        else if ("browserHandoff" in state.bot.capabilities) {
                            ShadowRefreshButton("刷新接手列表", canRead && !state.bot.browser.loading, vm::reloadBrowser)
                        }
                    }
                    else -> Unit
                }
            }
        })
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
            if (state.connecting) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "正在连接助手" })
            else if (state.bot.busy && (state.destination == Destination.OverviewSearch || state.destination is Destination.Module))
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "正在同步助手" })
            val error = state.notice ?: state.bot.error.takeUnless { state.destination == Destination.Library }
            val retry: (() -> Unit)? = if (state.notice == null || state.bot.needsLogin) ({
                if (state.bot.needsLogin) vm.navigate(Destination.Settings) else vm.refresh()
            }) else null
            NoticeBanner(error, state.bot.needsLogin, retry, vm::dismissNotice)
            ShadowPageTransition(state.destination, direction, Modifier.weight(1f).fillMaxWidth(), frameScope) {
                when (val destination = state.destination) {
                    Destination.Ecosystem -> overviewPages.SaveableStateProvider("overview-" + vm.overviewSessionKey) {
                        EcosystemScreen(state, vm, projectBrowser, startSearch)
                    }
                    is Destination.Module -> overviewPages.SaveableStateProvider("module-" + destination.module.name + "-" + vm.overviewSessionKey) {
                        ShadowModuleScreen(destination.module, state, vm, startSearch)
                    }
                    Destination.Profile -> overviewPages.SaveableStateProvider("profile") { ProfileScreen(state, vm) }
                    Destination.OverviewSearch -> overviewPages.SaveableStateProvider("search-" + vm.overviewSessionKey) { OverviewSearchScreen(state, vm) }
                    Destination.ResourcePicker -> EcosystemScreen(state, vm, projectBrowser)
                    is Destination.Project -> overviewPages.SaveableStateProvider("project-${vm.overviewSessionKey}-${destination.id}-${destination.picking}") {
                        EcosystemScreen(state, vm, projectBrowser)
                    }
                    Destination.Investments -> overviewPages.SaveableStateProvider("investments") { FoliantScreen(vm, initialPage = state.investmentStart) }
                    is Destination.InvestmentTrade -> FoliantScreen(vm, "${destination.id}_${destination.ledger}")
                    is Destination.InvestmentHolding -> FoliantScreen(vm, initialHolding = destination)
                    is Destination.InvestmentSearch -> FoliantScreen(vm, initialSearch = destination)
                    is Destination.Resource -> if (nativeResource) ResourceScreen(state, vm, destination.ref, back, projectBrowser::refresh)
                        else FoliantScreen(vm, destination.ref.id)
                    Destination.Library -> PersonalLibraryScreen(vm::discussInAssistant, state.libraryIncomingText, vm::libraryTextHandled,
                        onBack = back, initialNoteId = state.libraryNoteId, initialQuery = state.libraryQuery, initialSites = state.librarySites)
                    Destination.Conversations -> overviewPages.SaveableStateProvider("contacts-" + vm.overviewSessionKey) { Contacts(state, vm) }
                    Destination.Chat -> key(state.bot.selected) { Chat(state, vm, chatListState) }
                    Destination.Settings -> Settings(state, vm)
                    Destination.CreateRole -> CreateRole(state, vm)
                    Destination.Agenda -> AgendaScreen(state, vm)
                    Destination.Progress -> Progress(state.bot, vm, workListState, connecting = state.connecting)
                    Destination.WorkDetail -> WorkDetailScreen(state, vm)
                    Destination.ArtifactPreview -> ArtifactScreen(state, vm)
                    Destination.Search -> MessageSearchScreen(state, vm, searchListState)
                    Destination.MessageContext -> MessageContextScreen(state, vm, back, contextList)
                    Destination.AttachmentPreview -> AttachmentPreviewScreen(state, vm)
                    Destination.Memories -> MemoryScreen(state, vm) { memoryDraftDirty = it }
                    Destination.Browser -> BrowserScreen(state, vm)
                    Destination.Commitments -> CommitmentScreen(state, vm)
                    Destination.Growth -> GrowthScreen(state, vm)
                    Destination.Persona -> PersonaEditor(state, vm)
                }
            }
        }
    }
}

@Composable private fun NoticeBanner(message: String?, needsLogin: Boolean, retry: (() -> Unit)?, dismiss: (String) -> Unit) {
    AnimatedContent(message, transitionSpec = {
        (fadeIn() + slideInVertically { -it / 2 }) togetherWith (fadeOut() + slideOutVertically { -it / 2 })
    }, label = "全局提示") { visible ->
        if (visible != null) {
            val swipe = rememberSwipeToDismissBoxState()
            SwipeToDismissBox(state = swipe, backgroundContent = {}, onDismiss = { if (message == visible) dismiss(visible) }) {
                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(visible, Modifier.weight(1f).padding(start = 8.dp, top = 6.dp, bottom = 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
                        if (retry != null) TextButton(onClick = retry) { Text(if (needsLogin) "重连" else "刷新") }
                        IconButton(onClick = { dismiss(visible) }) { Icon(Icons.Outlined.Close, "关闭提示", Modifier.size(18.dp)) }
                    }
                }
            }
        }
    }
}

private data class ChatTool(val mark: Mark, val label: String, val available: Boolean, val disclose: Boolean = true, val open: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ChatToolsSheet(state: ScreenState, vm: BotViewModel, dismiss: () -> Unit) {
    val capabilities = state.bot.capabilities
    val archived = state.bot.roles.find { it.id == state.bot.selected }?.archived == true
    val groups = listOf(
        listOf(
            ChatTool(Mark.List, "事项与成果", !state.directGateway || "work" in capabilities) { vm.navigate(Destination.Progress) },
            ChatTool(Mark.More, "浏览器接手", "browserHandoff" in capabilities) { vm.navigate(Destination.Browser) },
        ),
        listOf(
            ChatTool(Mark.Library, "共享记忆", "memories" in capabilities) { vm.navigate(Destination.Memories) },
            ChatTool(Mark.Calendar, "今日安排", "agenda" in capabilities) { vm.navigate(Destination.Agenda) },
            ChatTool(Mark.Calendar, "持续事项", "commitments" in capabilities) { vm.navigate(Destination.Commitments) },
            ChatTool(Mark.Document, "成长手记", "growth" in capabilities) { vm.navigate(Destination.Growth) },
        ),
        listOf(
            ChatTool(Mark.Profile, "角色与人设", "personas" in capabilities) { vm.navigate(Destination.Persona) },
            ChatTool(Mark.Assistant, "我的伙伴", true) { vm.navigate(Destination.Conversations) },
            ChatTool(Mark.Archive, if (archived) "移回聊天列表" else "归档聊天", "contactArchive" in capabilities, disclose = false) { vm.archiveContact() },
        ),
    ).map { group -> group.filter { it.available } }.filter { it.isNotEmpty() }
    ModalBottomSheet(onDismissRequest = dismiss,
        sheetState = rememberExpandedSheetState(),
        containerColor = MaterialTheme.colorScheme.surface) {
        LazyColumn(Modifier.navigationBarsPadding(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            item { Text("聊天选项", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleLarge) }
            groups.forEachIndexed { index, group ->
                if (index > 0) item { HorizontalDivider(Modifier.padding(vertical = 6.dp)) }
                items(group, key = { it.label }) { tool ->
                    ShadowRow(tool.mark, tool.label, disclose = tool.disclose, open = { dismiss(); tool.open() })
                }
            }
        }
    }
}

@Composable private fun ShadowNavigation(selected: Destination, navigate: (Destination) -> Unit) {
    val accent = shadowAccent(9)
    val colors = MaterialTheme.colorScheme
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Column {
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surface, tonalElevation = 0.dp) {
            listOf(
                Triple(Destination.Ecosystem, "概览", Mark.Overview),
                Triple(Destination.Conversations, "助手", Mark.Assistant),
                Triple(Destination.Profile, "我的", Mark.Profile),
            ).forEach { (tab, name, mark) ->
                ShadowNavigationItem(selected == tab, name, mark, if (shadowDark) accent else colors.primary) {
                    if (selected != tab) {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                        navigate(tab)
                    }
                }
            }
        }
    }
}

@Composable private fun CreateRole(state: ScreenState, vm: BotViewModel) {
    var name by rememberSaveable { mutableStateOf("") }
    val id = rememberSaveable { "bot-" + UUID.randomUUID().toString() }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("从一个名字开始", style = MaterialTheme.typography.headlineSmall)
        Text("创建后可以自由设置性格与表达方式。伙伴共享你的有效记忆，聊天各自延续。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        ShadowTextField(name, { name = it.take(100) }, label = { Text("名字") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = { vm.createRole(id, name) }, enabled = name.isNotBlank() && !state.bot.busy, modifier = Modifier.fillMaxWidth()) { Text("开始聊天") }
    }
}
@Composable private fun ProfileScreen(state: ScreenState, vm: BotViewModel) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ProfileAvatar(state.loginName, 56.dp)
            Column {
                Text(state.loginName ?: "我的", style = MaterialTheme.typography.headlineMedium)
                com.shadow.app.life.DataCaption(if (state.loginName == null) "本机个人空间" else "统一账号")
            }
        } }
        item { ShadowCard { Text("账号与服务", style = MaterialTheme.typography.titleLarge); AccountSources(state, vm) } }
        item { ShadowCard { ShadowRow(Mark.Library, "资料库", "笔记、收藏与站点", open = { vm.navigate(Destination.Library) }) } }
        item { ShadowCard { HomeNameSetting(); ShadowRowDivider(); AppearanceSettings(); ModuleAccentSettings(9) } }
        item { ProfileNotifications(state) }
        item { com.shadow.app.life.DataCaption("Shadow  ·  " + androidx.compose.ui.platform.LocalContext.current.let { context ->
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }) }
    }
}

@Composable private fun ProfileNotifications(state: ScreenState) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var notifications by remember { mutableStateOf(BackgroundChecks.enabled(context)) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        notifications = granted; BackgroundChecks.configure(context, granted)
    }
    if (state.baseUrl.isNotBlank() && (!state.directGateway || "inbox" in state.bot.capabilities || notifications)) {
        ShadowCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("后台提醒", style = MaterialTheme.typography.titleMedium)
                    com.shadow.app.life.DataCaption("定期检查新回复和事项进展，强制停止后需再次打开。")
                }
                Switch(notifications, { enabled ->
                    if (enabled && android.os.Build.VERSION.SDK_INT >= 33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else {
                        notifications = enabled
                        BackgroundChecks.configure(context, enabled)
                    }
                })
            }
        }
    }
}

@androidx.annotation.RequiresApi(37)
@Composable private fun LocalNetworkAccess() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    fun allowed() = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var denied by remember { mutableStateOf(false) }
    val request = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        denied = !it
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(context) {
        granted = allowed()
        onPauseOrDispose { }
    }
    if (!granted) {
        TextButton(onClick = { request.launch(permission) }) { Text("连接局域网服务时授权") }
        if (denied) Text("可在系统设置中允许访问附近设备。使用公网服务无需此权限。")
    }
}

@Composable private fun Settings(state: ScreenState, vm: BotViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val login = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        vm.finishUnifiedLogin(result.resultCode == android.app.Activity.RESULT_OK, result.data?.getBooleanExtra("cleanup-incomplete", false) == true)
    }
    var direct by rememberSaveable(state.directGateway) { mutableStateOf(state.directGateway) }
    var legacy by remember(direct) { mutableStateOf(false) }
    var address by remember(state.baseUrl, direct) { mutableStateOf(if (direct == state.directGateway) state.baseUrl else "") }
    var token by remember(direct) { mutableStateOf("") }
    val settingsItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        if (state.shadowAssistant) {
            item { Text("助手服务", style = MaterialTheme.typography.headlineSmall) }
            item { Text(if (state.bot.needsLogin) "当前设备的助手连接已失效。" else "已通过 Shadow 账号连接 Losna。") }
            if (state.bot.needsLogin) item {
                Button(onClick = vm::connectShadowAssistant, enabled = !state.connecting && !state.bot.busy) {
                    Text(if (state.connecting) "正在连接…" else "重新连接助手")
                }
            }
            item { TextButton(onClick = { vm.navigate(Destination.Profile) }) { Text("管理 Shadow 账号") } }
        } else {
            item { Text("连接我的助手", style = MaterialTheme.typography.headlineSmall) }
            item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ShadowFilterChip(selected = !direct, onClick = { direct = false }, label = { Text("Losna / DSH") }, enabled = !state.connecting)
                ShadowFilterChip(selected = direct, onClick = { direct = true }, label = { Text("助手网关") }, enabled = !state.connecting)
            } }
            item {
                ShadowCard(padding = 16.dp) {
                    Text(if (direct) "填写兼容 Shadow Product API v1 的网关地址和网关签发的访问令牌。"
                        else "填写服务地址，通过浏览器登录你的统一账号。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ShadowTextField(address, { address = it }, label = { Text(if (direct) "Product API 根地址" else "服务地址") },
                        placeholder = { Text(if (direct) "https://example.com/shadow/api/" else "https://example.com/dsh/") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        imeAction = if (direct) ImeAction.Next else ImeAction.Done)
                    if (Build.VERSION.SDK_INT >= 37) LocalNetworkAccess()
                }
            }
            if (!direct) {
            if (state.bot.needsLogin && context.shadowAccount() != null) item {
                Button(onClick = vm::connectShadowAssistant, enabled = !state.connecting && !state.storageError && !state.bot.busy,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.connecting) "正在连接…" else "用 Shadow 账号重连")
                }
            }
            state.loginName?.let { name -> item { Text("统一登录 · $name", style = MaterialTheme.typography.bodyMedium) } }
            item { Button(onClick = {
                vm.beginUnifiedLogin(address)?.let { base ->
                    try { login.launch(Intent(context, OidcLoginActivity::class.java).putExtra("base", base)) }
                    catch (_: Exception) { vm.finishUnifiedLogin(false) }
                }
            }, enabled = !state.connecting && !state.storageError && !state.bot.busy && address.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (state.connecting) "正在登录…" else if (state.loginName != null) "重新登录" else "使用统一账号登录")
            } }
            item { TextButton(onClick = { legacy = !legacy }, enabled = !state.connecting) { Text(if (legacy) "收起口令连接" else "使用启动口令连接") } }
            }
            if (legacy || direct) {
                item {
                    ShadowCard(padding = 16.dp) {
                        ShadowTextField(token, { token = it }, label = { Text(if (direct) "网关访问令牌" else "当前启动口令") },
                            password = true, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Button(onClick = { vm.connect(address, token, direct); token = "" },
                            enabled = !state.connecting && !state.storageError && !state.bot.busy && address.isNotBlank() && token.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()) { Text(if (state.connecting) "正在连接…" else "连接") }
                    }
                }
            }
        }
        item { Text("聊天记录由助手服务保存。个人笔记和站点保存在这台设备上。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if ("deviceSessions" in state.bot.capabilities) item { MobileSettings(state, vm) }
        if (state.baseUrl.isNotBlank() && !state.shadowAssistant) item {
            if (state.confirmingDraftRemoval) {
                Column {
                    Text("断开会清除这个助手连接的本机草稿和待上传附件。个人资料库将保留。")
                    Row {
                        TextButton(onClick = vm::cancelDisconnect) { Text("保留连接") }
                        AssistantAction("清除草稿并断开", { vm.disconnect(discardDrafts = true) }, destructive = true)
                    }
                }
            } else {
                HorizontalDivider()
                TextButton(onClick = { vm.disconnect() }, enabled = !state.connecting && !state.bot.busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("断开本机连接") }
            }
        }
        if (state.bot.pending.isNotEmpty()) item { Text("待确认消息", style = MaterialTheme.typography.titleMedium) }
        items(state.bot.pending, key = { it.id }) { pending ->
            Column {
                Text("${pending.label}：${pending.text.ifBlank { "等待服务端确认" }}", maxLines = 3)
                PendingCommandActions(pending, state, vm, removeLabel = "移除待发记录")
            }
        }
        if (state.bot.pending.isNotEmpty()) item { Text("移除本机记录不会撤回服务端已接收的消息。", style = MaterialTheme.typography.bodySmall) }
    }
    val list: @Composable () -> Unit = {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = settingsItems)
    }
    if ("deviceSessions" in state.bot.capabilities && !state.connecting && !state.bot.needsLogin) {
        ShadowRefresh(state.deviceLoading, vm::loadDevices, "刷新设备列表", Modifier.fillMaxSize(), enabled = !state.deviceBusy) { list() }
    } else list()
}

private val recentTime = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
private val historicalTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA)
internal fun time(at: Long): String {
    if (at <= 0) return ""
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(at).atZone(zone)
    val pattern = if (date.year == java.time.Year.now(zone).value) recentTime else historicalTime
    return date.format(pattern)
}
internal fun workState(value: String) = when(value) {
    "queued" -> "等待处理"; "running" -> "正在处理"; "waiting" -> "等待继续"; "completed" -> "已完成"; "cancelled" -> "已取消"; "failed" -> "暂未完成"; "excluded" -> "已停止使用"; "interrupted" -> "执行中断"; "superseded" -> "已被新的要求接替"; else -> "状态待更新"
}
