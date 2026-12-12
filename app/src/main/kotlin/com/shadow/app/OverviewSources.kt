package com.shadow.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AssistChip
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.bot.ApiFailure
import com.shadow.app.life.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private class OverviewAuthorization(val explanation: String) : Exception(explanation)

internal data class OverviewRow(
    val title: String, val subtitle: String, val fields: List<Pair<String, String>> = emptyList(),
    val actionOnly: Boolean = false, val open: () -> Unit,
)

@Composable private fun <T> SourceRows(
    query: String, source: Any?, label: String, noResults: String,
    retained: RecentReading<List<T>>? = null, scope: kotlinx.coroutines.CoroutineScope? = null,
    status: @Composable () -> Unit = {}, refresh: Boolean = true, inset: Boolean = false, revision: Int = 0,
    empty: @Composable () -> Unit = { Text(noResults) }, more: @Composable () -> Unit = {},
    render: @Composable (T) -> Unit, read: suspend () -> List<T>,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var retry by remember { mutableIntStateOf(0) }
    val current = retained ?: remember(query, source) { RecentReading<List<T>>() }
    var refreshed by remember(current) { mutableIntStateOf(0) }
    LaunchedEffect(query, source, retry, resumed, revision) {
        if (!resumed) return@LaunchedEffect
        if (revision != refreshed) {
            current.invalidate()
            refreshed = revision
        }
        current.load(scope ?: this) {
            if (query.isNotEmpty()) delay(300)
            read()
        }
    }
    val result = current.value
    val failure = current.failure
    val grantMessage = when (failure) {
        is OverviewAuthorization -> failure.explanation
        is com.shadow.bot.ApiFailure -> failure.message.takeIf { failure.status in setOf(401, 403) }
        is LifeHttpFailure -> failure.message.takeIf { failure.status == 403 }
        else -> null
    }
    Column(Modifier.fillMaxWidth()) {
        if (result != null) status()
        when {
            grantMessage != null -> Text(grantMessage)
            result == null && failure == null -> ReadingSkeleton()
            result == null -> Unit
            result.isEmpty() -> empty()
            else -> result.forEachIndexed { index, row ->
                if (index > 0) {
                    if (inset) ShadowRowDivider() else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                render(row)
            }
        }
        if (failure != null && grantMessage == null) TextButton(onClick = { retry++ }) { Text("暂时无法读取，点击重试") }
        if (result != null && grantMessage == null) more()
        if (refresh && result != null) IconButton(onClick = { current.invalidate(); retry++ }, modifier = Modifier.align(Alignment.End)) { Icon(Icons.Outlined.Refresh, "刷新${label}摘要") }
    }
}

@Composable private fun OverviewReading(row: OverviewRow) {
    if (row.actionOnly) {
        TextButton(onClick = row.open) { Text(row.title) }
        return
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = row.open).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.subtitle.isNotBlank()) DataCaption(row.subtitle)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        MetricGrid(row.fields, MaterialTheme.typography.titleMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun LocalLifeOverview(query: String, vm: BotViewModel, state: ScreenState, day: LocalDate = LocalDate.now(), refresh: Boolean = true, revision: Int = 0, searchFilter: LifeBrowseFilter? = null, fallback: @Composable () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as? ShadowApp
    if (app == null) { fallback(); return }
    val launch = rememberUpdatedState(rememberLifeIntentLauncher(vm, state))
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun open(intent: android.content.Intent) {
        if (searchFilter != null) {
            focus.clearFocus()
            keyboard?.hide()
        }
        launch.value(intent)
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var ownerRevision by remember { mutableIntStateOf(0) }
    WatchLifeBrowseOwner(app) { ownerRevision++ }
    var owner by remember(ownerRevision) { mutableStateOf<ProductSession?>(null) }
    var checked by remember(ownerRevision) { mutableStateOf(false) }
    var failed by remember(ownerRevision) { mutableStateOf(false) }
    LaunchedEffect(ownerRevision, resumed, revision) {
        if (!resumed) return@LaunchedEffect
        val account = withContext(Dispatchers.IO) { runCatching { app.sessions.active() } }
        owner = account.getOrNull()
        failed = account.isFailure
        checked = true
    }
    val current = owner
    if (current == null) {
        if (failed) com.shadow.app.life.JournalError("暂时无法读取本机生活账号。") { ownerRevision++ }
        else if (checked && com.shadow.life.BuildConfig.SHADOW_OIDC_ISSUER.isNotBlank()) Text("连接生活账号后可查看记录。")
        else if (checked) fallback()
        return
    }
    val identity = libraryOwnerKey(current, current.apiBase) to searchFilter
    var cachedAt by remember(query, identity) { mutableStateOf<Long?>(null) }
    var hasMore by remember(query, identity) { mutableStateOf(false) }
    var recentDay by remember(day, identity) { mutableStateOf(day) }
    val emptyLabel = if (searchFilter == null) "近三天暂无生活记录" else "没有找到生活记录"
    SourceRows(query, identity to day, "生活", emptyLabel,
        status = {
            if (searchFilter == null && recentDay != day) DataCaption(recentDay.toString())
            LifeOfflineLabel(cachedAt)
        }, refresh = refresh, revision = revision, empty = {
            Text(emptyLabel)
            if (searchFilter == null && cachedAt == null) {
                val entries = listOf(
                    "记一餐" to { LifeMealItemsActivity.intent(context, current.accountId, current.subjectId, current.generation, day) },
                    "记一笔" to { LifeMoneyEntryActivity.intent(context, current, day) },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((label, intent) in entries) AssistChip(onClick = { launch.value(intent()) },
                        label = { Text(label) }, leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(15.dp)) })
                }
            }
        }, more = {
            if (searchFilter == null) TextButton(onClick = {
                open(android.content.Intent(context, LifeWorkspaceActivity::class.java).setAction(LifeWorkspaceActivity.TIMELINE)
                    .putExtra(LifeWorkspaceActivity.DATE, recentDay.toString()))
            }) { Text("查看全部生活记录") }
            else if (hasMore) TextButton(onClick = {
                open(LifeCollectionsActivity.searchIntent(context, current, query, searchFilter))
            }) { Text("查看全部生活结果") }
        }, render = { row: CollectionRow ->
            CollectionRecord(row, preview = null, searchQuery = query, open = {
                val target = if (row.library) LifeReferenceActivity.forAccount(context, row.id, current.accountId, current.subjectId)
                    else LifeDayDetailActivity.intent(context, current, requireNotNull(row.target))
                open(target)
            })
        }) {
        var next: String? = null
        val rows = if (searchFilter == null) {
            val zone = ZoneId.systemDefault()
            var entries = emptyList<CollectionRow>()
            recentDay = day
            for (offset in 0L..2L) {
                val date = day.minusDays(offset)
                val snapshot = try {
                    readLifeBrowseJson(app, current, dayPath(date, zone, null))
                } catch (failure: Exception) {
                    if (offset == 0L || !failure.isTemporaryLifeReadFailure()) throw failure
                    break
                }
                entries = readDaySlice(snapshot.value, date, zone).items.map(DayEvent::collectionRow)
                    .filter { it.library || it.target?.path != null }
                cachedAt = snapshot.cachedAt
                if (entries.isNotEmpty()) {
                    recentDay = date
                    break
                }
            }
            entries
        } else {
            val search = searchFilter
            val snapshot = readLifeBrowseJson(app, current, search.path(query, null))
            cachedAt = snapshot.cachedAt
            val page = search.page(snapshot.value, query)
            next = page.next
            page.rows
        }
        val available = rows.filter { it.library || it.target?.path != null }
        hasMore = available.size > 3 || next != null
        available.take(3)
    }
}

@Composable internal fun InvestmentOverview(query: String, vm: BotViewModel, refresh: Boolean = true, revision: Int = 0, module: ShadowModule? = null) {
    val context = LocalContext.current
    val store = remember(context) { SecureStateStore(context) }
    val identityRevision by FoliantClient.identityChanges.collectAsState()
    val ledgerRevision by FoliantClient.ledgerRevision.collectAsState()
    val source = identityRevision to ledgerRevision
    SourceRows(query, store to source, "投资", if (query.isEmpty()) "暂无成交记录" else "没有匹配的持仓或成交", retained = if (query.isEmpty() && module == null) vm.directTradeSummary(source) else null,
        scope = if (query.isEmpty()) vm.viewModelScope else null, refresh = refresh, revision = revision, inset = query.isEmpty(), render = { row: OverviewRow ->
        if (query.isEmpty() && !row.actionOnly) ShadowRow(Mark.Investment, row.title, listOf(row.subtitle, row.fields.first().second)
            .filter(String::isNotBlank).joinToString(" · "),
            row.fields.last().second, open = row.open)
        else OverviewReading(row)
    }) {
        val (generation, scope) = FoliantClient.activeGrant(context)
            ?: throw OverviewAuthorization("登录 Shadow 后可查看投资账本。")
        val origin = if (module != null) Destination.Module(module) else if (query.isEmpty()) Destination.Ecosystem else Destination.OverviewSearch
        fun more(title: String, section: String) = OverviewRow(title, "", actionOnly = true) {
            vm.navigate(Destination.InvestmentSearch(section, query, scope, origin))
        }
        fun holdings(data: JSONObject, fund: Boolean): List<OverviewRow> {
            val matches = data.folioRows("holdings").mapNotNull { row ->
                val code = row.folioText("code") ?: return@mapNotNull null
                val name = row.folioText("name") ?: code
                if (!name.contains(query, true) && !code.contains(query, true)) return@mapNotNull null
                OverviewRow(name, "${if (fund) "基金持仓" else "股票持仓"} · $code",
                    listOf("持仓数量" to row.folioNumber(if (fund) "shares" else "quantity").investmentText(),
                        "单位成本（元）" to row.folioNumber(if (fund) "cost_nav" else "cost_price").investmentText())) {
                    vm.navigate(Destination.InvestmentHolding(code, scope, Destination.OverviewSearch, fund))
                }
            }
            return matches.take(3) + listOfNotNull(if (matches.size > 3)
                more(if (fund) "查看全部基金持仓结果" else "查看全部股票持仓结果", if (fund) "funds" else "stocks") else null)
        }
        val summary = if (query.isEmpty()) emptyList() else {
            val reader = FoliantBrowseReader { path, filter -> FoliantClient.read(context, path, generation, filter) }
            val stocks = holdings(reader.read("portfolio", ""), fund = false)
            val funds = if (reader.features?.contains("funds") == true) {
                try { holdings(reader.read("funds", ""), fund = true) }
                catch (cancel: CancellationException) { throw cancel }
                catch (error: ApiFailure) { if (error.status == 401) throw error else emptyList() }
                catch (_: Exception) { emptyList() }
            } else emptyList()
            stocks + funds
        }
        val page = FoliantClient.read(context, "trades", generation, query)
        val trades = page.getJSONArray("records")
        val limit = if (query.isEmpty()) 1 else 3
        val matches = (0 until trades.length()).asSequence().mapNotNull { i ->
            val row = trades.optJSONObject(i) ?: return@mapNotNull null
            val id = row.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            val target = Destination.InvestmentTrade(id, scope, origin)
            val trade = TradeTime.parse(row.folioText("trade_time"))
            OverviewRow(row.folioText("name") ?: row.folioText("code") ?: "成交记录", listOfNotNull(row.folioText("code"), row.folioText("trade_type")).joinToString(" · "),
                listOf("成交时间" to trade.overviewTime(), "成交金额" to (row.folioNumber("amount")?.let { it.moneyText() + " 元" } ?: "未提供"))) {
                vm.navigate(target)
            }
        }.take(limit + 1).toList()
        val moreTrades = when {
            query.isEmpty() -> more("查看全部成交", "trades")
            matches.size > limit || page.folioText("next_cursor") != null -> more("查看全部成交结果", "trades")
            else -> null
        }
        summary + matches.take(limit) + listOfNotNull(moreTrades)
    }
}

@Composable internal fun AssistantOverview(query: String, vm: BotViewModel, roles: List<String>, state: ScreenState) {
    SourceRows(query, vm.overviewSessionKey to roles, "助手", if (query.isEmpty()) "暂无助手事项" else "没有找到相关事项",
        refresh = query.isEmpty(), render = { row: OverviewRow -> OverviewReading(row) }) {
        vm.overviewWorks(query).map { work ->
            val partner = state.bot.roles.firstOrNull { it.id == work.entryId }?.name.orEmpty()
            OverviewRow(work.goal, partner,
                listOf("进展" to if (work.paused) "已暂停" else workState(work.state))) { vm.openOverviewWork(work) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun OverviewSearchScreen(state: ScreenState, vm: BotViewModel) {
    var input by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val query = input.trim()
    val launcher = moduleLauncher(state, vm) {}
    var period by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(BrowsePeriod.All) }
    var domain by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val filter = LifeBrowseFilter(true, domain, period)
    val narrowed = period != BrowsePeriod.All || domain.isNotEmpty()
    val stateOfList = key(query, filter) { androidx.compose.foundation.lazy.rememberLazyListState() }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp)) {
        ShadowSearchBar(input, { input = it.take(120) }, "搜索记录或事项", autofocus = input.isEmpty())
        androidx.compose.foundation.lazy.LazyColumn(state = stateOfList,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (query.isNotEmpty() && !narrowed) item { FunctionResults(query, launcher, vm::navigate) }
            item {
                ShadowCard(padding = 16.dp) {
                    Text(if (query.isBlank() && !narrowed) "按日期和分类查找" else "生活记录", style = MaterialTheme.typography.titleLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BrowseMenu(browseDomains.getValue(domain), browseDomains.values.toList(), domain.isNotEmpty()) {
                            domain = browseDomains.keys.elementAt(it)
                        }
                        BrowseMenu(period.title, BrowsePeriod.entries.map { it.title }, period != BrowsePeriod.All) {
                            period = BrowsePeriod.entries[it]
                        }
                        if (narrowed) TextButton(onClick = { period = BrowsePeriod.All; domain = "" }) { Text("重置") }
                    }
                    if (query.isNotEmpty() || narrowed) LocalLifeOverview(query, vm, state, refresh = false, searchFilter = filter) {
                        DataCaption("连接生活账号后可搜索")
                    } else ShadowRow(Mark.Calendar, "记录月历", "按日期浏览，回看往年同日", open = { launcher.open("calendar") })
                }
            }
            if (query.isEmpty() && !narrowed) item {
                ShadowCard(padding = 16.dp) {
                    Text("常用查找", style = MaterialTheme.typography.titleLarge)
                    for (id in listOf("finance/Prices", "invest/settlement", "agenda")) FeatureRow(launcher, launcher.features.getValue(id), showModule = true)
                }
                DataCaption("输入关键词查找功能、笔记、生活记录、持仓、成交和助手事项。")
            }
            if (query.isNotEmpty() && !narrowed) {
                item { LocalLibraryOverview(query, vm) }
                if (FoliantClient.configured) item { ShadowCard { Text("持仓与成交", style = MaterialTheme.typography.titleLarge)
                    InvestmentOverview(query, vm, refresh = false) } }
                val bot = state.bot
                val directory = bot.projectDirectory
                val gateway = directory?.projects?.firstOrNull { it.id == "foliant" && (it.preview != null || directory.projectActivity) }
                if (!FoliantClient.configured && gateway != null && bot.connected && !state.connecting && !bot.needsLogin &&
                    !bot.offline && bot.syncIssue == null) item {
                    ShadowCard {
                        ShadowRow(Mark.Investment, gateway.preview ?: "投资项目", "当前助手连接支持浏览项目记录",
                            open = { vm.navigate(Destination.Project(gateway.id, origin = Destination.OverviewSearch)) })
                    }
                }
                if (bot.connected && !bot.needsLogin && !bot.offline && bot.syncIssue == null && !state.connecting && "workBrowse" in bot.capabilities)
                    item { ShadowCard { Text("助手事项", style = MaterialTheme.typography.titleLarge)
                        AssistantOverview(query, vm, bot.roles.filterNot { it.archived }.map { it.id }, state) } }
            }
        }
    }
}

@Composable private fun LocalLibraryOverview(query: String, vm: BotViewModel) {
    val context = LocalContext.current
    val library = remember(context) { PersonalLibraryStore(SecureStateStore(context)) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var moreMatches by remember(query, library) { mutableStateOf(false) }
    ShadowCard {
        Text("本机资料库", style = MaterialTheme.typography.titleLarge)
        SourceRows(query, library, "本机资料", "没有匹配的本地笔记", refresh = false, more = {
            if (moreMatches) TextButton(onClick = {
                focus.clearFocus(); keyboard?.hide(); vm.openLocalNotes(query)
            }) { Text("查看全部本机结果") }
        }, render = { note: PersonalNote ->
            ShadowRow(Mark.Library, note.title, note.body.lineSequence().firstOrNull(String::isNotBlank)?.take(120).orEmpty(),
                open = { focus.clearFocus(); keyboard?.hide(); vm.openLocalNote(note.id) })
        }) {
            val matches = withContext(Dispatchers.IO) { library.notes().asSequence().filter { it.matches(query) }.take(6).toList() }
            moreMatches = matches.size > 5
            matches.take(5)
        }
    }
}
