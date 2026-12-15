package com.shadow.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.app.life.LifeWorkspacePage
import com.shadow.app.life.rememberLifeLauncher
import com.shadow.bot.ApiFailure
import com.shadow.bot.ResourceRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal typealias FoliantRead = suspend (String, String) -> JSONObject

// A blocking read may finish (or throw) after its screen or ledger revision has changed.
internal suspend fun FoliantRead.readActive(path: String, query: String): JSONObject {
    val context = currentCoroutineContext()
    context.ensureActive()
    val result = try { this(path, query) } catch (failure: Exception) {
        context.ensureActive()
        throw failure
    }
    context.ensureActive()
    return result
}

private val investmentPages = linkedMapOf("overview" to "概览", "stocks" to "持仓", "funds" to "基金",
    "trades" to "成交", "snapshots" to "估值", "plans" to "定投", "intraday" to "盘中观察", "market" to "晨报") + foliantResearchPages.mapValues { it.value.title }

private val pageFeatures = mapOf("snapshots" to "snapshots", "funds" to "funds", "plans" to "fund-plans",
    "intraday" to "intraday", "market" to "market-briefing") + foliantResearchPages.mapValues { it.value.path }
private val optionalEndpoints = pageFeatures.values.toSet() + setOf("fund-history", COMBINED_ASSET_VIEW)
private val observedStockCode = Regex("(?i)^(?:(?:SH|SZ|BJ)[.]?)?([0-9]{6})(?:[.](?:SH|SS|SZ|BJ))?$")

// Earlier servers deny unknown paths with 403. Discover optional views on an authorized existing route.
internal class FoliantBrowseReader(initialViews: Set<String>? = null, private val direct: FoliantRead) {
    private val mutex = Mutex()
    var features by mutableStateOf(initialViews)
        private set

    suspend fun read(path: String, query: String): JSONObject {
        val feature = when {
            path == COMBINED_ASSET_PATH -> COMBINED_ASSET_VIEW
            path.startsWith("funds/") -> "fund-history"
            else -> path.substringBefore('?')
        }
        if (feature in optionalEndpoints) {
            // A saved grant may predate newly released mobile pages. Recheck discovery
            // before returning an unsupported message, never probe an unadvertised URL.
            val supported = mutex.withLock {
                features?.takeIf { feature in it }
                    ?: direct.readActive("me", "").foliantMobileViews().also { features = it }
            }
            if (feature !in supported) throw ApiFailure(404, "当前投资服务尚未提供这一页。")
        }
        val result = direct.readActive(path, query)
        if (path == "portfolio") features = result.foliantMobileViews()
        return result
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FoliantScreen(vm: BotViewModel, initialTrade: String? = null,
    initialHolding: Destination.InvestmentHolding? = null, initialSearch: Destination.InvestmentSearch? = null, initialPage: String = "overview") {
    val context = LocalContext.current
    val life = rememberLifeLauncher(vm, vm.state.collectAsState().value)
    val store = remember(context) { SecureStateStore(context) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val identityChange by FoliantClient.identityChanges.collectAsState()
    var retry by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { retry++ }
    val history = key(identityChange) { rememberSaveableStateHolder() }
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    key(identityChange) {
        var grant by remember { mutableStateOf<FoliantGrant?>(null) }
        var ready by remember { mutableStateOf(false) }
        var issue by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(resumed, retry) {
            if (!resumed) return@LaunchedEffect
            try { grant = FoliantClient.activeGrant(context); issue = null }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: ApiFailure) {
                if (error.status in setOf(401, 403, 404, 410)) grant = null
                issue = error.message
            }
            catch (_: Exception) { issue = "暂时无法读取投资账本。" }
            ready = true
        }
        val current = grant
        val ledgerVersion by FoliantClient.ledgerRevision.collectAsState()
        val access = current?.let { InvestmentScope(it, ledgerVersion) }
        SideEffect { if (ready) vm.holdingMemory.select(access) }
        val externalScope = initialTrade?.substringAfter('_') ?: initialHolding?.ledger ?: initialSearch?.ledger
        val id = initialTrade?.substringBefore('_')?.toLongOrNull()
        val scope = rememberCoroutineScope()
        val onExit = {
            vm.navigate(when (val route = vm.state.value.destination) {
                is Destination.Resource -> route.origin
                is Destination.InvestmentTrade -> route.origin
                is Destination.InvestmentHolding -> route.origin
                is Destination.InvestmentSearch -> route.origin
                else -> vm.state.value.investmentOrigin
            })
        }
        val matches = (externalScope == null || externalScope == current?.ledger) &&
            (initialTrade == null || id != null && id > 0)
        Column(Modifier.fillMaxSize()) {
            if (!ready || current == null || !matches) InvestmentTopBar(onExit)
            when {
                !ready -> LinearProgressIndicator(Modifier.fillMaxWidth())
                current == null -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(issue ?: if (FoliantClient.configured) "登录后可查看本人投资账本。" else "此版本尚未配置投资服务。")
                    if (FoliantClient.useSharedAccount && (issue == null || context.shadowAccount() == null)) {
                        Button(onClick = { life(LifeWorkspacePage.Today) }) { Text("登录 Shadow") }
                    } else if (FoliantClient.configured && !FoliantClient.useSharedAccount) Button(onClick = {
                        launcher.launch(Intent(context, OidcLoginActivity::class.java).putExtra("foliant", true))
                    }) { Text("使用统一账号授权") }
                    if (issue != null) TextButton(onClick = { retry++ }) { Text("重新读取") }
                }
                !matches ->
                    Text("这条记录与当前投资账本不匹配。", Modifier.padding(20.dp))
                else -> {
                    val start = when {
                        id != null -> "trade/$id"
                        initialHolding != null -> (if (initialHolding.fund) "fund/" else "stock/") + Uri.encode(initialHolding.code)
                        initialSearch != null -> initialSearch.section + "/" + Uri.encode(initialSearch.query)
                        else -> initialPage
                    }
                    val preferences = remember(context, current.ledger) {
                        val scope = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(current.ledger.toByteArray()).joinToString("") { "%02x".format(it) }
                        context.getSharedPreferences("foliant-view-$scope", android.content.Context.MODE_PRIVATE)
                    }
                    androidx.compose.runtime.CompositionLocalProvider(LocalFoliantPreferences provides preferences) {
                        history.SaveableStateProvider(current.generation + "/" + start) {
                            FoliantWorkspace(start, read = { path, query ->
                                vm.holdingMemory.read(requireNotNull(access), path, query, verify = {
                                    FoliantClient.activeGrant(context) == current && FoliantClient.ledgerRevision.value == ledgerVersion
                                }) { endpoint, params -> FoliantClient.read(context, endpoint, current.generation, params) }
                            },
                                onDenied = { vm.holdingMemory.select(null); issue = it.message; grant = null },
                                onDisconnect = if (FoliantClient.useSharedAccount) null else ({ scope.launch { FoliantClient.logout(store) } }),
                                onExit = onExit,
                                resolveInstallment = { FoliantClient.resolveOccurrence(context, current.generation, it) },
                                initialViews = current.mobileViews,
                                onAsk = { row ->
                                    val ref = runCatching { ResourceRef("foliant.trade", "${row.getLong("id")}_${current.ledger}") }.getOrNull()
                                    val directory = vm.state.value.bot.projectDirectory
                                    if (ref == null) vm.shareError("这个成交编号超出助手卡片支持的范围。")
                                    else if (directory?.nativeResources != true) vm.shareError("连接支持投资卡片的助手后即可提问。")
                                    else {
                                        try {
                                            val fresh = FoliantClient.read(context, "trades/${row.getLong("id")}", current.generation)
                                            check(fresh.getLong("id") == row.getLong("id"))
                                            val page = vm.readResource(directory, ref)
                                            check(page.ref == ref && vm.state.value.bot.projectDirectory == directory &&
                                                FoliantClient.activeGrant(context) == current)
                                            vm.shareResource(ref, listOf("name","code","trade_type").mapNotNull(fresh::folioText).joinToString(" · "))
                                        } catch (cancel: CancellationException) { throw cancel }
                                        catch (_: Exception) { vm.shareError("当前助手连接无法核对这笔成交的账本。") }
                                    }
                                })
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun InvestmentTopBar(onBack: (() -> Unit)?, title: String = "投资账本",
    backLabel: String = "返回", scrollBehavior: TopAppBarScrollBehavior? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    ShadowTopAppBar(title = {
        Column {
            val titleStyle = if (subtitle == null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
            Text(title, style = titleStyle, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    },
        navigationIcon = {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, backLabel) }
        }, actions = actions, scrollBehavior = scrollBehavior)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FoliantWorkspace(start: String, read: FoliantRead, onDenied: (ApiFailure) -> Unit,
    onDisconnect: (() -> Unit)?, onExit: () -> Unit, onAsk: suspend (JSONObject) -> Unit,
    resolveInstallment: (suspend (FundOccurrenceDecision) -> JSONObject)? = null, initialViews: Set<String>? = null) {
    var stack by rememberSaveable(start) { mutableStateOf(listOf(start)) }
    val history = rememberSaveableStateHolder()
    val ledgerRevision by FoliantClient.ledgerRevision.collectAsState()
    var changes by remember { mutableIntStateOf(0) }
    val revision = ledgerRevision + changes
    val tradePages = remember(revision) { object : LinkedHashMap<Pair<String, String>, JSONObject>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, JSONObject>?) = size > 64
    } }
    val data = remember { mutableStateMapOf<String, JSONObject>() }
    val snapshots = remember(revision) { mutableStateMapOf<String, OfflinePage>() }
    val loadedRevisions = remember { mutableStateMapOf<String, Int>() }
    val latestRead by rememberUpdatedState(read)
    val reader = remember(initialViews) { FoliantBrowseReader(initialViews) { path, query -> latestRead(path, query) } }
    val available = investmentPages.filterKeys { pageFeatures[it]?.let { feature -> reader.features?.contains(feature) } != false }
    val researchTabs = foliantResearchPages.filterValues { it.path in reader.features.orEmpty() }.mapValues { it.value.title }
    val route = stack.last()
    val kind = route.substringBefore('/')
    val argument = Uri.decode(route.substringAfter('/', ""))
    val scope = rememberCoroutineScope()
    var handling by remember { mutableStateOf(false) }
    var selectedOccurrence by rememberSaveable(start, stateSaver = fundSelectionSaver) { mutableStateOf<FundOccurrenceSelection?>(null) }
    var receiptError by rememberSaveable(start) { mutableStateOf<String?>(null) }
    var receiptConflict by rememberSaveable(start) { mutableStateOf(false) }
    var receiptNotice by remember(route) { mutableStateOf<String?>(null) }
    var combinedAttempt by remember { mutableIntStateOf(0) }
    var lastCombinedAttempt by remember { mutableIntStateOf(-1) }
    var combinedError by remember { mutableStateOf<String?>(null) }
    val combinedAvailable = reader.features?.contains(COMBINED_ASSET_VIEW) == true
    var combinedLoading by remember(kind, combinedAvailable, revision, combinedAttempt) { mutableStateOf(false) }
    suspend fun readCombined(): JSONObject {
        val attempt = combinedAttempt
        val result = try { reader.read(COMBINED_ASSET_PATH, "") }
        catch (failure: ApiFailure) {
            when (failure.status) {
                401 -> { data.clear(); loadedRevisions.clear() }
                403, 404, 410 -> {
                    data.remove(COMBINED_ASSET_PATH)
                    loadedRevisions.remove(COMBINED_ASSET_PATH)
                }
            }
            throw failure
        }
        data[COMBINED_ASSET_PATH] = result
        loadedRevisions[COMBINED_ASSET_PATH] = revision
        lastCombinedAttempt = attempt
        combinedError = null
        return result
    }
    LaunchedEffect(kind, combinedAvailable, revision, combinedAttempt) {
        if (kind != "overview" || !combinedAvailable) return@LaunchedEffect
        if (lastCombinedAttempt == combinedAttempt && loadedRevisions[COMBINED_ASSET_PATH] == revision &&
            data.containsKey(COMBINED_ASSET_PATH)) return@LaunchedEffect
        combinedLoading = true
        combinedError = null
        try { readCombined() }
        catch (cancel: CancellationException) { throw cancel }
        catch (denied: ApiFailure) {
            if (denied.status == 401) onDenied(denied)
            else combinedError = denied.message
        } catch (_: Exception) { combinedError = "暂时无法读取合并资产。" }
        finally { combinedLoading = false }
    }
    fun selectOccurrence(selection: FundOccurrenceSelection?) {
        selectedOccurrence = selection
        receiptError = null
        receiptConflict = false
    }
    fun finishOccurrence(message: String) {
        selectOccurrence(null)
        receiptNotice = message
        data.remove("funds")
        for (key in data.keys.filter { it.startsWith("funds/") }) data.remove(key)
        data.remove(COMBINED_ASSET_PATH)
        changes++
    }
    fun submitOccurrence(decision: FundOccurrenceDecision) {
        val resolve = resolveInstallment ?: return
        val unit = selectedOccurrence?.target?.takeIf { it.id == decision.occurrenceId }?.unit ?: return
        if (handling || receiptConflict) return
        handling = true
        receiptError = null
        scope.launch {
            try {
                val reply = resolve(decision)
                check(reply.folioText("occurrence_id") == decision.occurrenceId)
                val status = reply.folioText("status")
                val message = when (decision.action) {
                    FundOccurrenceAction.Skip -> {
                        check(status == "cancelled")
                        "已跳过本期定投。"
                    }
                    FundOccurrenceAction.Confirm -> {
                        check(status == "confirmed" || status == "partial")
                        val paid = checkNotNull(reply.folioNumber("confirmed_amount")).investmentAmount()
                        if (status == "confirmed") "本期已确认入账，共 $paid $unit。" else "回执已入账，本期累计确认 $paid $unit。"
                    }
                }
                finishOccurrence(message)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: ApiFailure) {
                when (error.status) {
                    401 -> { selectOccurrence(null); data.clear(); onDenied(error) }
                    409 -> {
                        receiptConflict = true
                        receiptError = "定投期次已变化。请返回核对最新状态后再操作。"
                        data.remove("fund-plans")
                        loadedRevisions.remove("fund-plans")
                        changes++
                    }
                    422 -> receiptError = error.message
                    else -> receiptError = error.message ?: "暂时无法确认处理结果，请核对期次。"
                }
            } catch (_: Exception) {
                receiptError = "暂时无法确认处理结果。直接重试会核对原请求，保留已填回执。"
            } finally {
                handling = false
            }
        }
    }
    selectedOccurrence?.let { selection ->
        FundOccurrenceDialog(selection, handling, receiptError,
            close = { selectOccurrence(null) },
            submit = ::submitOccurrence, conflict = receiptConflict)
    }
    fun navigate(path: String) { if (stack.last() != path) stack = stack + path }
    fun openObservedStock(raw: String) {
        val code = observedStockCode.matchEntire(raw)?.groupValues?.get(1) ?: return
        val holding = data["portfolio"]?.folioRows("holdings")?.firstOrNull {
            it.folioText("code")?.let(observedStockCode::matchEntire)?.groupValues?.get(1) == code
        }?.folioText("code")
        navigate(if (holding != null) "stock/${Uri.encode(holding)}" else "trades/${Uri.encode(code)}")
    }
    val primaryRoutes = setOf("overview", "stocks", "funds", "trades") + researchTabs.keys
    fun selectPage(page: String) {
        stack = when {
            page == start -> listOf(start)
            page !in primaryRoutes -> stack + page
            start == "overview" -> listOf(start, page)
            else -> listOf(page)
        }
    }
    fun back() {
        if (stack.size > 1) stack = stack.dropLast(1)
        else {
            stack = listOf(start)
            onExit()
        }
    }
    BackHandler { back() }
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val goBack = { if (dispatcher != null) dispatcher.onBackPressed() else back() }
    val scroll = key(route) { TopAppBarDefaults.pinnedScrollBehavior() }
    val primaryPage = route in primaryRoutes || kind in researchTabs
    var previousStack by remember { mutableStateOf<List<String>?>(null) }
    val direction = remember(route) {
        previousStack?.let { previous ->
            when {
                primaryPage && previous.last() in primaryRoutes -> 0
                route in previous.dropLast(1) -> -1
                else -> 1
            }
        }
    }
    SideEffect { previousStack = stack }
    val holdingData = when (kind) {
        "stock" -> data["portfolio"]
        "fund", "fund-history" -> data["funds"]
        else -> null
    }
    val holding = remember(holdingData, argument) { holdingData?.folioRows("holdings")?.find { it.folioText("code") == argument } }
    val title = when (kind) {
        "overview" -> "投资概览"
        "stocks" -> "股票持仓"
        "funds" -> "基金持仓"
        "trades" -> "成交记录"
        "stock" -> "股票详情"
        "fund" -> "基金详情"
        "fund-history" -> "基金历史"
        "plans" -> "基金定投"
        "plan" -> "定投详情"
        "intraday" -> "盘中观察"
        "market" -> "市场晨报"
        "cash" -> "现金余额"
        else -> foliantResearchPages[kind]?.title ?: "投资账本"
    }
    val subtitle = when (kind) {
        "stock", "fund", "fund-history" -> listOfNotNull(holding?.folioText("name"), argument).distinct().joinToString(" · ")
        "trades" -> argument.takeIf { it.isNotBlank() }
        else -> null
    }
    Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)) {
        if (kind in researchTabs && researchTabs.size > 1) {
            ShadowTopAppBar(title = {
                ShadowTabs(researchTabs, kind, { selected ->
                    if (selected != kind) stack = stack.dropLast(1) + selected
                }, Modifier.padding(end = 8.dp))
            }, navigationIcon = {
                IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            })
        } else if (kind !in setOf("trade", "snapshots", "cash")) InvestmentTopBar(goBack, title = title, scrollBehavior = scroll, subtitle = subtitle) {
            if (kind == "funds" && "plans" in available) TextButton(onClick = { navigate("plans") }) { Text("定投") }
        }
        if (primaryPage) {
            val primary = linkedMapOf("overview" to "组合", "stocks" to "持仓")
            if ("funds" in available || kind == "funds") primary["funds"] = "基金"
            primary["trades"] = "成交"
            researchTabs.keys.firstOrNull()?.let { primary[it] = "研究" }
            val selected = if (kind in researchTabs) researchTabs.keys.first() else kind
            ShadowTabs(primary, selected, { if (selected != it) selectPage(it) }, Modifier.padding(horizontal = 20.dp))
        }
        ShadowPageTransition(route, direction, Modifier.weight(1f).fillMaxWidth()) {
            history.SaveableStateProvider(route) {
                when (kind) {
                    "trades" -> key(revision) {
                        FoliantTradesBrowser(argument, reader::read, { navigate("trade/$it") }, onDenied, tradePages,
                            serverFilters = reader.features?.contains(FOLIANT_TRADE_FILTERS) == true)
                    }
                    "trade" -> {
                        val id = argument.toLongOrNull()?.takeIf { it > 0 }
                        if (id != null) FoliantTradeDetail(id, reader::read, onAsk, onDenied, goBack)
                        else {
                            InvestmentTopBar(goBack, title = "成交详情")
                            ShadowEmptyState(Mark.Investment, "这条成交的编号无效。")
                        }
                    }
                    "snapshots" -> FoliantPerformanceView(reader::read, onDenied, goBack, revision)
                    in foliantResearchPages -> FoliantResearchView(kind, reader::read, onDenied, revision, ::openObservedStock)
                    "market" -> FoliantMarketBriefingView(reader::read, onDenied, revision, ::openObservedStock)
                    "cash" -> FoliantReadPage(COMBINED_ASSET_PATH, { _, _ -> readCombined() },
                        onDenied = { if (it.status == 401) onDenied(it) }, revision = revision,
                        header = { refresh, canRefresh ->
                            InvestmentTopBar(goBack, title = title, scrollBehavior = scroll,
                                actions = { ShadowRefreshButton("刷新现金余额", canRefresh, refresh) })
                        },
                        pullRefreshLabel = "刷新现金余额") { result, _, _ -> CombinedCashDetail(result) }
                    else -> {
                        val endpoint = when (kind) {
                            "fund-history" -> "funds/$argument/history"
                            "fund", "funds" -> "funds"
                            "plan", "plans" -> "fund-plans"
                            "intraday" -> "intraday"
                            else -> "portfolio"
                        }
                        val refreshLabel = when (kind) {
                            "overview" -> "刷新账本概览"
                            "stocks" -> "刷新股票持仓"
                            "funds" -> "刷新基金持仓"
                            "stock", "fund" -> "刷新持仓详情"
                            "fund-history" -> "刷新基金历史"
                            "plans", "plan" -> "刷新基金定投"
                            "intraday" -> "刷新盘中观察"
                            else -> null
                        }
                        FoliantDataset(endpoint, data, loadedRevisions, snapshots, reader::read, onDenied, refreshLabel, revision,
                            additionalLoading = kind == "overview" && combinedLoading,
                            onRefresh = { if (kind == "overview" && combinedAvailable) combinedAttempt++ }) { result, refresh, canReload, current ->
                            when (kind) {
                                "overview" -> PortfolioOverview(result, available.keys, ::selectPage,
                                    { symbol -> navigate("stock/" + Uri.encode(symbol)) }, onDisconnect,
                                    combined = if (combinedAvailable && loadedRevisions[endpoint] == revision) ({
                                        CombinedAssetsCard(data[COMBINED_ASSET_PATH], combinedError, openStocks = { selectPage("stocks") },
                                            openFunds = if ("funds" in available) ({ selectPage("funds") }) else null,
                                            openCash = { navigate("cash") }) { combinedAttempt++ }
                                    }) else null)
                                "stocks", "stock", "funds", "fund" -> HoldingPages(kind, argument, result, refresh, ::navigate, ::back, canReload, endpoint in snapshots)
                                "fund-history" -> FundHistoryPage(result, argument, reader::read, onDenied, holding?.takeIf { it.folioText("currency") != null }?.fundUnit())
                                "plans", "plan" -> FundPlanPages(argument, result, ::navigate, ::back, receiptNotice,
                                    dismissFeedback = { receiptNotice = null },
                                    choose = if (resolveInstallment != null && current && !handling) ::selectOccurrence else null)
                                "intraday" -> IntradayPage(result, ::openObservedStock)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class OfflinePage(val stamp: String, val failedAt: Long = android.os.SystemClock.elapsedRealtime()) {
    fun recent() = android.os.SystemClock.elapsedRealtime() - failedAt < 30_000L
}

@Composable private fun FoliantDataset(path: String, cache: MutableMap<String, JSONObject>, loadedRevisions: MutableMap<String, Int>,
    snapshots: MutableMap<String, OfflinePage>, read: FoliantRead,
    onDenied: (ApiFailure) -> Unit, refreshLabel: String?, revision: Int,
    additionalLoading: Boolean = false, onRefresh: () -> Unit = {},
    body: @Composable (JSONObject, () -> Unit, Boolean, Boolean) -> Unit) {
    var attempt by remember(path, revision) { mutableIntStateOf(0) }
    val reuse = remember(path, attempt, revision) {
        attempt == 0 && cache.containsKey(path) &&
            (loadedRevisions[path] == revision || snapshots[path]?.recent() == true)
    }
    var loading by remember(path, attempt, revision) { mutableStateOf(!reuse) }
    var message by remember(path, attempt, revision) { mutableStateOf<String?>(null) }
    LaunchedEffect(path, attempt, revision) {
        if (reuse) return@LaunchedEffect
        loading = true
        message = null
        try {
            cache[path] = read(path, "")
            snapshots.remove(path)
            loadedRevisions[path] = revision
        }
        catch (cancel: CancellationException) { throw cancel }
        catch (offline: OfflineHoldings) {
            cache[path] = offline.snapshot.data
            loadedRevisions.remove(path)
            snapshots[path] = OfflinePage(offline.snapshot.stamp())
        }
        catch (error: ApiFailure) {
            if (path == "portfolio" || path == "funds") {
                cache.remove(path)
                snapshots.remove(path)
                loadedRevisions.remove(path)
            }
            if (error.status == 401 || error.status == 403) { cache.clear(); onDenied(error) }
            else {
                if (error.status == 404 || error.status == 410) cache.remove(path)
                message = error.message
            }
        } catch (_: Exception) {
            if (path == "portfolio" || path == "funds") {
                cache.remove(path)
                snapshots.remove(path)
                loadedRevisions.remove(path)
            }
            message = "暂时无法读取投资数据。"
        }
        finally { loading = false }
    }
    val refresh: () -> Unit = {
        if (!loading && !additionalLoading) {
            loading = true
            attempt++
            onRefresh()
        }
    }
    val holdingPage = path == "portfolio" || path == "funds"
    val visible = cache[path]?.takeIf { !holdingPage || loadedRevisions[path] == revision || path in snapshots }
    Column {
        if (loading && (refreshLabel == null || visible == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        val status = snapshots[path]?.let { "显示上次读取的持仓 · ${it.stamp}" } ?: message
        status?.let {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (visible != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(it, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = refresh, enabled = !loading) { Text("重试") }
                    }
                } else {
                    ShadowEmptyState(Mark.Investment, it) {
                        TextButton(onClick = refresh, enabled = !loading) { Text("重试") }
                    }
                }
            }
        }
        visible?.let { result ->
            val current = !loading && loadedRevisions[path] == revision
            if (refreshLabel != null) ShadowRefresh(loading || additionalLoading, refresh, refreshLabel, Modifier.fillMaxSize()) { body(result, refresh, !loading && !additionalLoading, current) }
            else body(result, refresh, !loading && !additionalLoading, current)
        }
    }
}

internal val LocalFoliantPreferences = androidx.compose.runtime.staticCompositionLocalOf<android.content.SharedPreferences?> { null }
