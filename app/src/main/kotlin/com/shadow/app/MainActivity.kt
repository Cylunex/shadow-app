package com.shadow.app

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import com.shadow.app.life.LocalLifeLaunch
import android.os.Bundle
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Add
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shadow.bot.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[BotViewModel::class.java] }
    private val lifeLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.finishLife(result.resultCode == RESULT_OK, result.data)
    }
    internal fun openLife(intent: Intent, direct: Boolean) {
        if (model.beginLife(direct)) {
            try { lifeLauncher.launch(intent) }
            catch (_: RuntimeException) { model.cancelLifeLaunch() }
        }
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
            if (incoming.action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_PROCESS_TEXT)) model.dismissShare()
            @Suppress("DEPRECATION")
            val files: List<Uri> = when (incoming.action) {
                Intent.ACTION_SEND -> listOfNotNull(incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                Intent.ACTION_SEND_MULTIPLE -> incoming.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                else -> emptyList()
            }
            val key = if (incoming.action == Intent.ACTION_PROCESS_TEXT) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
            SharedText.read(if (files.isNotEmpty()) Intent.ACTION_SEND else incoming.action, if (files.isNotEmpty()) "text/plain" else incoming.type, incoming.getCharSequenceExtra(key))?.let(model::receiveShare)
            if (files.isNotEmpty()) model.receiveFiles(files)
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
        vm.foreground(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { owner.lifecycle.removeObserver(observer); vm.foreground(false) }
    }
    BotScreen(state, vm)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun BotScreen(state: ScreenState, vm: BotViewModel) {
    val assistant = when (state.destination) {
        Destination.Conversations, Destination.Chat, Destination.Search, Destination.MessageContext,
        Destination.CreateRole, Destination.Progress, Destination.WorkDetail, Destination.ArtifactPreview,
        Destination.AttachmentPreview, Destination.Persona, Destination.Memories, Destination.Browser,
        Destination.Commitments, Destination.Growth -> true
        else -> false
    }
    LosnaTheme(assistant) { WorkspaceScreen(state, vm) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun WorkspaceScreen(state: ScreenState, vm: BotViewModel) {
    val overviewPages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val projectBrowser = rememberProjectBrowseMemory(state)
    val chatListState = remember(state.baseUrl, state.bot.selected, state.bot.projectDirectory?.connectionId) { LazyListState() }
    val searchListState = rememberLazyListState()
    val workListState = rememberLazyListState()
    LaunchedEffect(state.bot.selected, state.bot.workBrowser.query, state.bot.workBrowser.status, state.bot.workBrowser.revision) { workListState.scrollToItem(0) }
    LaunchedEffect(state.bot.selected, state.bot.searchQuery) { searchListState.scrollToItem(0) }
    val role = state.bot.roles.find { it.id == state.bot.selected }
    val back = {
        if (state.destination == Destination.Memories && state.bot.memoryBrowser.detail != null) vm.closeMemory()
        else vm.navigate(when (val destination = state.destination) {
            is Destination.Resource -> destination.origin
            is Destination.Project -> if (destination.picking) Destination.ResourcePicker else destination.origin
            Destination.ResourcePicker -> Destination.Chat
            is Destination.InvestmentTrade -> destination.origin
            is Destination.InvestmentHolding -> destination.origin
            Destination.Library -> Destination.Profile
            Destination.Chat -> state.chatOrigin
            Destination.Investments -> state.investmentOrigin
            Destination.OverviewSearch, Destination.Profile, Destination.Conversations -> Destination.Ecosystem
            Destination.Settings -> state.settingsOrigin
            Destination.MessageContext -> Destination.Search
            Destination.WorkDetail -> state.workOrigin
            Destination.ArtifactPreview -> Destination.WorkDetail
            Destination.Search, Destination.Progress, Destination.Persona, Destination.Memories, Destination.Commitments, Destination.Browser, Destination.Growth, Destination.AttachmentPreview -> Destination.Chat
            else -> Destination.Conversations
        })
    }
    val backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val investmentDestination = when (val current = state.destination) {
        Destination.Investments, is Destination.InvestmentTrade, is Destination.InvestmentHolding -> true
        is Destination.Resource -> current.ref.kind == "foliant.trade" && FoliantClient.configured
        else -> false
    }
    val resource = state.destination as? Destination.Resource
    val nativeResource = resource != null &&
        !(resource.ref.kind == "foliant.trade" && '_' in resource.ref.id && FoliantClient.configured)
    BackHandler(state.destination != Destination.Ecosystem) { back() }
    var menuOpen by remember(state.destination) { mutableStateOf(false) }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = {
        if (state.destination.isHomeTab) ShadowNavigation(state.destination) { if (it == Destination.Conversations) vm.enterAssistant() else vm.navigate(it) }
    }, topBar = {
        if (!nativeResource && state.destination != Destination.Ecosystem && state.destination != Destination.Profile) TopAppBar(title = {
            if (state.destination == Destination.Chat) Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BotAvatar(role?.name ?: "S", role?.id.orEmpty(), 34.dp)
                Column {
                    Text(role?.name ?: "聊天", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (state.bot.syncIssue != null) "连接恢复后会自动更新" else "随时接着聊", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else Text(when (val destination = state.destination) {
            is Destination.Project -> state.bot.projectDirectory?.projects?.find { it.id == destination.id }?.title?.ifBlank { destination.id } ?: "项目内容"
            is Destination.Resource -> destination.ref.label
            Destination.ResourcePicker -> "选择项目卡片"
            is Destination.InvestmentTrade -> "成交详情"
            is Destination.InvestmentHolding -> "持仓详情"
            Destination.Investments -> "投资组合"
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
            if (!state.destination.isHomeTab) IconButton(onClick = { if (investmentDestination && backDispatcher != null) backDispatcher.onBackPressed() else back() }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
            }
        }, actions = {
            if (state.destination.isHomeTab) {
                IconButton(onClick = { vm.navigate(Destination.Settings) }) { Icon(Icons.Outlined.Settings, "连接设置") }
                if (state.destination == Destination.Conversations && "createRole" in state.bot.capabilities) IconButton(onClick = { vm.navigate(Destination.CreateRole) }) { Icon(Icons.Outlined.Add, "添加伙伴") }
            } else if (state.destination == Destination.Chat) {
                Box {
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Outlined.MoreVert, "聊天选项") }
                    DropdownMenu(menuOpen, { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("我的伙伴") }, onClick = { menuOpen = false; vm.navigate(Destination.Conversations) })
                        if ("messageHistory" in state.bot.capabilities) DropdownMenuItem(text = { Text("搜索聊天记录") }, onClick = { menuOpen = false; vm.navigate(Destination.Search) })
                        if (!state.directGateway || "work" in state.bot.capabilities) DropdownMenuItem(text = { Text("事项与成果") }, onClick = { menuOpen = false; vm.navigate(Destination.Progress) })
                        if ("contactArchive" in state.bot.capabilities) DropdownMenuItem(text = { Text(if (role?.archived == true) "移回聊天列表" else "归档聊天") }, onClick = { menuOpen = false; vm.archiveContact() })
                        if ("personas" in state.bot.capabilities) DropdownMenuItem(text = { Text("角色与人设") }, onClick = { menuOpen = false; vm.navigate(Destination.Persona) })
                        if ("memories" in state.bot.capabilities) DropdownMenuItem(text = { Text("共享记忆") }, onClick = { menuOpen = false; vm.navigate(Destination.Memories) })
                        if ("browserHandoff" in state.bot.capabilities) DropdownMenuItem(text = { Text("浏览器接手") }, onClick = { menuOpen = false; vm.navigate(Destination.Browser) })
                        if ("commitments" in state.bot.capabilities) DropdownMenuItem(text = { Text("持续事项") }, onClick = { menuOpen = false; vm.navigate(Destination.Commitments) })
                        if ("growth" in state.bot.capabilities) DropdownMenuItem(text = { Text("成长手记") }, onClick = { menuOpen = false; vm.navigate(Destination.Growth) })
                    }
                }
            }
        }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
            val error = state.notice ?: state.bot.error.takeUnless { state.destination == Destination.Library }
            NoticeBanner(error, state.bot.needsLogin) {
                if (state.bot.needsLogin) vm.navigate(Destination.Settings) else vm.refresh()
            }
            when (val destination = state.destination) {
                Destination.Ecosystem -> overviewPages.SaveableStateProvider("overview-" + vm.overviewSessionKey) { EcosystemScreen(state, vm, projectBrowser) }
                Destination.Profile -> overviewPages.SaveableStateProvider("profile") { ProfileScreen(state, vm) }
                Destination.OverviewSearch -> overviewPages.SaveableStateProvider("search-" + vm.overviewSessionKey) { OverviewSearchScreen(state, vm) }
                Destination.ResourcePicker, is Destination.Project -> EcosystemScreen(state, vm, projectBrowser)
                Destination.Investments -> overviewPages.SaveableStateProvider("investments") { FoliantScreen(vm) }
                is Destination.InvestmentTrade -> FoliantScreen(vm, "${destination.id}_${destination.ledger}")
                is Destination.InvestmentHolding -> FoliantScreen(vm, initialHolding = destination)
                is Destination.Resource -> if (nativeResource) ResourceScreen(state, vm, destination.ref, back, projectBrowser::refresh)
                    else FoliantScreen(vm, destination.ref.id)
                Destination.Library -> PersonalLibraryScreen(vm::discussInAssistant, state.libraryIncomingText, vm::libraryTextHandled)
                Destination.Conversations -> Contacts(state, vm)
                Destination.Chat -> key(state.bot.selected) { Chat(state, vm, chatListState) }
                Destination.Settings -> Settings(state, vm)
                Destination.CreateRole -> CreateRole(state, vm)
                Destination.Progress -> Progress(state.bot, vm, workListState)
                Destination.WorkDetail -> WorkDetailScreen(state, vm)
                Destination.ArtifactPreview -> ArtifactScreen(state)
                Destination.Search -> MessageSearchScreen(state, vm, searchListState)
                Destination.MessageContext -> MessageContextScreen(state, vm)
                Destination.AttachmentPreview -> AttachmentPreviewScreen(state, vm)
                Destination.Memories -> MemoryScreen(state, vm)
                Destination.Browser -> BrowserScreen(state, vm)
                Destination.Commitments -> CommitmentScreen(state, vm)
                Destination.Growth -> GrowthScreen(state, vm)
                Destination.Persona -> PersonaEditor(state, vm)
            }
        }
    }
}

@Composable private fun NoticeBanner(message: String?, needsLogin: Boolean, retry: () -> Unit) {
    var dismissed by remember(message, needsLogin) { mutableStateOf(false) }
    AnimatedContent(message.takeUnless { dismissed }, transitionSpec = {
        (fadeIn() + slideInVertically { -it / 2 }) togetherWith (fadeOut() + slideOutVertically { -it / 2 })
    }, label = "全局提示") { visible ->
        if (visible != null) {
            val swipe = rememberSwipeToDismissBoxState()
            SwipeToDismissBox(state = swipe, backgroundContent = {}, onDismiss = { if (message == visible) dismissed = true }) {
                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(visible, Modifier.weight(1f).padding(start = 8.dp, top = 6.dp, bottom = 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = retry) { Text(if (needsLogin) "重连" else "刷新") }
                        IconButton(onClick = { dismissed = true }) { Icon(Icons.Outlined.Close, "关闭提示", Modifier.size(18.dp)) }
                    }
                }
            }
        }
    }
}

@Composable private fun ShadowNavigation(selected: Destination, navigate: (Destination) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surface, tonalElevation = 0.dp) {
            listOf(
                Triple(Destination.Ecosystem, "概览", Mark.Overview),
                Triple(Destination.Conversations, "助手", Mark.Assistant),
                Triple(Destination.Profile, "我的", Mark.Profile),
            ).forEach { (tab, name, mark) ->
                NavigationBarItem(selected = selected == tab, onClick = { if (selected != tab) navigate(tab) },
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = if (tab == Destination.Conversations) Mark.Assistant.ink else colors.surfaceContainer,
                        selectedTextColor = colors.onSurface, unselectedTextColor = colors.onSurfaceVariant),
                    icon = {
                        if (tab == Destination.Conversations && selected != tab) {
                            Surface(shape = CircleShape, color = colors.tertiaryContainer) {
                                MarkIcon(mark, Modifier.padding(horizontal = 10.dp, vertical = 3.dp).size(22.dp))
                            }
                        } else MarkIcon(mark, tint = when {
                            tab == Destination.Conversations -> colors.onTertiary
                            selected == tab -> colors.onSurface
                            else -> colors.onSurfaceVariant
                        })
                    }, label = { Text(name) })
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
        OutlinedTextField(name, { name = it.take(100) }, label = { Text("名字") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = { vm.createRole(id, name) }, enabled = name.isNotBlank() && !state.bot.busy, modifier = Modifier.fillMaxWidth()) { Text("开始聊天") }
    }
}
@Composable private fun ProfileScreen(state: ScreenState, vm: BotViewModel) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BotAvatar(state.loginName ?: "我", state.loginName.orEmpty(), 56.dp)
            Column {
                Text(state.loginName ?: "我的", style = MaterialTheme.typography.headlineMedium)
                com.shadow.app.life.DataCaption(if (state.loginName == null) "本机个人空间" else "统一账号")
            }
        } }
        item { ShadowCard { Text("账号与服务", style = MaterialTheme.typography.titleLarge); AccountSources(state, vm) } }
        item { ShadowCard { ShadowRow(Mark.Library, "资料库", "笔记、收藏与站点", open = { vm.navigate(Destination.Library) }) } }
        item { ShadowCard { AppearanceSettings() } }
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

@Composable private fun Settings(state: ScreenState, vm: BotViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val login = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        vm.finishUnifiedLogin(result.resultCode == android.app.Activity.RESULT_OK, result.data?.getBooleanExtra("cleanup-incomplete", false) == true)
    }
    var direct by rememberSaveable(state.directGateway) { mutableStateOf(state.directGateway) }
    var legacy by remember(direct) { mutableStateOf(false) }
    var address by remember(state.baseUrl, direct) { mutableStateOf(if (direct == state.directGateway) state.baseUrl else "") }
    var token by remember(direct) { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Text("连接我的助手", style = MaterialTheme.typography.headlineSmall) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !direct, onClick = { direct = false }, label = { Text("Losna / DSH") }, enabled = !state.connecting)
            FilterChip(selected = direct, onClick = { direct = true }, label = { Text("助手网关") }, enabled = !state.connecting)
        } }
        item { Text(if (direct) "填写兼容 Shadow Product API v1 的网关地址和网关签发的访问令牌。"
            else "填写服务地址，通过浏览器登录你的统一账号。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { OutlinedTextField(address, { address = it }, label = { Text(if (direct) "Product API 根地址" else "服务地址") },
            placeholder = { Text(if (direct) "https://example.com/shadow/api/" else "https://example.com/dsh/") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        if (!direct) {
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
            item { OutlinedTextField(token, { token = it }, label = { Text(if (direct) "网关访问令牌" else "当前启动口令") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item { Button(onClick = { vm.connect(address, token, direct); token = "" }, enabled = !state.connecting && !state.storageError && !state.bot.busy && address.isNotBlank() && token.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (state.connecting) "正在连接…" else "连接")
            } }
        }
        item { Text("聊天记录由助手服务保存。个人笔记和站点保存在这台设备上。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if ("deviceSessions" in state.bot.capabilities) item { MobileSettings(state, vm) }
        if (state.baseUrl.isNotBlank()) item {
            if (state.confirmingDraftRemoval) {
                Column {
                    Text("断开会清除这个助手连接的本机草稿和待上传附件。个人资料库将保留。")
                    Row {
                        TextButton(onClick = vm::cancelDisconnect) { Text("保留连接") }
                        TextButton(onClick = { vm.disconnect(discardDrafts = true) }) { Text("清除草稿并断开") }
                    }
                }
            } else TextButton(onClick = { vm.disconnect() }, enabled = !state.connecting && !state.bot.busy) { Text("断开本机连接") }
        }
        if (state.bot.pending.isNotEmpty()) item { Text("待确认消息", style = MaterialTheme.typography.titleMedium) }
        items(state.bot.pending, key = { it.id }) { pending ->
            Column {
                Text("${pending.label}：${pending.text.ifBlank { "等待服务端确认" }}", maxLines = 3)
                Row {
                    TextButton(onClick = { vm.retry(pending.id) }, enabled = !state.bot.busy && !state.connecting && !state.bot.needsLogin && pending.supportedBy(state.bot.capabilities, state.directGateway)) { Text("重试") }
                    TextButton(onClick = { vm.removePending(pending.id) }, enabled = !state.bot.busy && !state.connecting) { Text("移除待发记录") }
                }
            }
        }
        if (state.bot.pending.isNotEmpty()) item { Text("移除本机记录不会撤回服务端已接收的消息。", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable private fun Empty(text: String) { Text(text, Modifier.fillMaxWidth().padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
internal fun time(at: Long) = if (at <= 0) "" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))
internal fun workState(value: String) = when(value) {
    "queued" -> "等待处理"; "running" -> "正在处理"; "waiting" -> "等待继续"; "completed" -> "已完成"; "cancelled" -> "已取消"; "failed" -> "暂未完成"; "excluded" -> "已停止使用"; "interrupted" -> "执行中断"; "superseded" -> "已被新的要求接替"; else -> "状态待更新"
}
