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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shadow.bot.ApiFailure
import com.shadow.app.life.*
import com.shadow.life.ShadowApp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

internal fun Exception.overviewAccessError(): String? {
    val status = when (this) {
        is ApiFailure -> this.status
        is LifeHttpFailure -> this.status
        else -> return null
    }
    return if (status == 401 || status == 403) message?.takeIf { it.isNotBlank() } ?: "当前账号无法读取，请检查登录状态。" else null
}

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
    val pending = LocalModuleRequests.current
    val current = retained ?: remember(query, source) { RecentReading<List<T>>() }
    var refreshed by remember(current) { mutableIntStateOf(revision) }
    LaunchedEffect(current, retry, resumed, revision) {
        if (!resumed) return@LaunchedEffect
        // Retained summaries are invalidated by the view model, even when scrolled off screen.
        if (retained == null && revision != refreshed) {
            current.invalidate()
            refreshed = revision
        }
        if (retained == null && query.isEmpty() && !refresh) current.invalidate()
        current.load(scope ?: this) {
            if (query.isNotEmpty()) delay(300)
            pending.trackModuleRead { read() }
        }
    }
    val result = current.value
    val failure = current.failure
    val grantMessage = failure?.overviewAccessError()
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
@Composable internal fun LocalLifeOverview(
    query: String, vm: BotViewModel, state: ScreenState, ownerResult: OverviewOwner?, retryOwner: () -> Unit,
    day: LocalDate = LocalDate.now(), revision: Int = 0, searchFilter: LifeBrowseFilter? = null,
    fallback: @Composable () -> Unit,
) {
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
    val current = ownerResult?.result?.getOrNull()
    if (current == null) {
        if (ownerResult == null) return
        if (ownerResult.result.isFailure) JournalError("暂时无法读取本机生活账号。", retryOwner)
        else if (com.shadow.life.BuildConfig.SHADOW_OIDC_ISSUER.isNotBlank()) Text("连接生活账号后可查看记录。")
        else fallback()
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
        }, refresh = false, revision = revision, empty = {
            Text(emptyLabel)
            if (searchFilter == null) {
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
                val snapshot = readLifeBrowseJson(app, current, dayPath(date, zone, null))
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

@Composable internal fun InvestmentOverview(query: String, vm: BotViewModel, revision: Int = 0, origin: Destination = Destination.Ecosystem) {
    val context = LocalContext.current
    val identityRevision by FoliantClient.identityChanges.collectAsState()
    val ledgerRevision by FoliantClient.ledgerRevision.collectAsState()
    val source = identityRevision to ledgerRevision
    var retry by remember(query, source) { mutableIntStateOf(0) }
    val retained = if (query.isEmpty() && origin == Destination.Ecosystem) vm.directTradeSummary(source) else null
    SourceRows(query, source to origin, "投资", if (query.isEmpty()) "暂无成交记录" else "没有匹配的持仓或成交",
        retained = retained, scope = if (retained != null) vm.viewModelScope else null,
        refresh = false, revision = revision + retry, inset = query.isEmpty(), render = { row: OverviewRow ->
        if (query.isEmpty() && !row.actionOnly) ShadowRow(Mark.Investment, row.title, listOf(row.subtitle, row.fields.first().second)
            .filter(String::isNotBlank).joinToString(" · "),
            row.fields.last().second, open = row.open)
        else OverviewReading(row)
    }) {
        val grant = FoliantClient.activeGrant(context)
            ?: throw ApiFailure(401, "登录 Shadow 后可查看投资账本。")
        investmentOverviewRows(query, origin, grant, vm::navigate, { retry++ }) { path, filter ->
            FoliantClient.read(context, path, grant.generation, filter)
        }
    }
}

internal suspend fun investmentOverviewRows(query: String, origin: Destination, grant: FoliantGrant,
    navigate: (Destination) -> Unit, retry: () -> Unit, read: FoliantRead): List<OverviewRow> {
    val scope = grant.ledger
    fun more(title: String, section: String) = OverviewRow(title, "", actionOnly = true) {
        navigate(Destination.InvestmentSearch(section, query, scope, origin))
    }
    fun holdings(data: JSONObject, fund: Boolean): List<OverviewRow> {
        val holdings = data.getJSONArray("holdings")
        val matches = (0 until holdings.length()).asSequence().mapNotNull { index ->
            val row = holdings.optJSONObject(index) ?: return@mapNotNull null
            val code = row.folioText("code") ?: return@mapNotNull null
            val name = row.folioText("name") ?: code
            if (!name.contains(query, true) && !code.contains(query, true)) return@mapNotNull null
            OverviewRow(name, "${if (fund) "基金持仓" else "股票持仓"} · $code",
                listOf("持仓数量" to row.folioNumber(if (fund) "shares" else "quantity").investmentText(),
                    "单位成本（${if (fund) row.fundUnit() else "元"}）" to row.folioNumber(if (fund) "cost_nav" else "cost_price").investmentText())) {
                navigate(Destination.InvestmentHolding(code, scope, origin, fund))
            }
        }.take(4).toList()
        return matches.take(3) + listOfNotNull(if (matches.size > 3)
            more(if (fund) "查看全部基金持仓结果" else "查看全部股票持仓结果", if (fund) "funds" else "stocks") else null)
    }
    suspend fun trades(): List<OverviewRow> {
        val page = read.readActive("trades", query)
        val trades = page.getJSONArray("records")
        val limit = if (query.isEmpty()) 1 else 3
        val matches = (0 until trades.length()).asSequence().mapNotNull { i ->
            val row = trades.optJSONObject(i) ?: return@mapNotNull null
            val id = row.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            val target = Destination.InvestmentTrade(id, scope, origin)
            val trade = TradeTime.parse(row.folioText("trade_time"))
            OverviewRow(row.folioText("name") ?: row.folioText("code") ?: "成交记录", listOfNotNull(row.folioText("code"), row.folioText("trade_type")).joinToString(" · "),
                listOf("成交时间" to trade.overviewTime(), "成交金额" to (row.folioNumber("amount")?.let { it.moneyText() + " 元" } ?: "未提供"))) {
                navigate(target)
            }
        }.take(limit + 1).toList()
        val moreTrades = when {
            query.isEmpty() -> more("查看全部成交", "trades")
            matches.size > limit || page.folioText("next_cursor") != null -> more("查看全部成交结果", "trades")
            else -> null
        }
        return matches.take(limit) + listOfNotNull(moreTrades)
    }
    if (query.isEmpty()) return trades()

    // A missing section is not a negative match. A revoked grant invalidates the entire result.
    suspend fun section(label: String, load: suspend () -> List<OverviewRow>): List<OverviewRow> = try {
        load()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        if (error.overviewAccessError() != null) throw error
        listOf(OverviewRow("${label}读取失败，点击重试", "", actionOnly = true, open = retry))
    }
    return coroutineScope {
        val tradeRows = async { section("成交记录") { trades() } }
        val reader = FoliantBrowseReader(grant.mobileViews, read)
        val stocks = section("股票持仓") { holdings(reader.read("portfolio", ""), fund = false) }
        val funds = if (reader.features?.contains("funds") == true)
            section("基金持仓") { holdings(reader.read("funds", ""), fund = true) } else emptyList()
        stocks + funds + tradeRows.await()
    }
}

@Composable internal fun AssistantOverview(query: String, vm: BotViewModel, state: ScreenState, search: Boolean = false, revision: Int = 0) {
    val roles = state.bot.roles.filterNot { it.archived }
    var chosen by rememberSaveable { mutableStateOf("") }
    val partner = if (chosen.isEmpty()) roles.singleOrNull() else roles.find { it.id == chosen }
    if (search && (roles.size > 1 || chosen.isNotEmpty())) {
        BrowseMenu(partner?.name ?: if (chosen.isEmpty()) "全部伙伴" else "重新选择伙伴",
            listOf("全部伙伴") + roles.map { it.name }, partner != null) {
            chosen = roles.getOrNull(it - 1)?.id.orEmpty()
        }
        if (chosen.isNotEmpty() && partner == null) {
            DataCaption("原伙伴已不可用，请重新选择。")
            return
        }
    }
    val source = listOf(vm.overviewSessionKey, roles.map { Triple(it.id, it.conversationId, it.name) },
        partner?.id, state.bot.projectDirectory?.epoch)
    SourceRows(query, source, "助手", if (query.isEmpty()) "暂无助手事项" else "没有找到相关事项",
        refresh = query.isEmpty(), revision = revision, render = { row: OverviewRow -> OverviewReading(row) }) {
        val works = vm.overviewWorks(query, partner)
        val rows = works.map { work ->
            val owner = roles.first { it.id == work.entryId }
            OverviewRow(work.goal, owner.name,
                listOf("进展" to if (work.paused) "已暂停" else workState(work.state))) { vm.openOverviewWorks(owner, query, work) }
        }
        if (!search || works.size < 3) rows
        else if (partner != null) rows + OverviewRow("查看全部事项结果", "", actionOnly = true) {
            vm.openOverviewWorks(partner, query)
        } else {
            val owner = roles.first { it.id == works.last().entryId }
            rows + OverviewRow("查看${owner.name}的全部匹配事项", "", actionOnly = true) {
                vm.openOverviewWorks(owner, query)
            }
        }
    }
}

private enum class SearchScope(val label: String, val hint: String) {
    All("全部", "搜索记录或事项"),
    Functions("功能", "搜索功能或模块"),
    Life("生活", "搜索生活记录"),
    Notes("笔记", "搜索笔记标题或正文"),
    Investment("投资", "搜索证券名称或代码"),
    Work("事项", "搜索助手事项"),
}

@Composable internal fun OverviewSearchScreen(state: ScreenState, vm: BotViewModel) {
    var input by rememberSaveable { mutableStateOf("") }
    val query = input.trim()
    val launcher = moduleLauncher(state, vm) {}
    var scope by rememberSaveable { mutableStateOf(SearchScope.All) }
    var period by rememberSaveable { mutableStateOf(BrowsePeriod.All) }
    var domain by rememberSaveable { mutableStateOf("") }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val day by rememberOverviewDay(resumed)
    val all = scope == SearchScope.All
    // Life filters stay with Life. Other scopes never submit a term to unrelated services.
    val filter = if (scope == SearchScope.Life) LifeBrowseFilter(true, domain, period, day)
        else LifeBrowseFilter(true, "", BrowsePeriod.All, day)
    val list = key(query, scope, filter) { rememberLazyListState() }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        ShadowSearchBar(input, { input = it.take(120) }, scope.hint, Modifier.padding(horizontal = 20.dp), autofocus = input.isEmpty())
        ShadowTabs(remember { SearchScope.entries.associate { it.name to it.label } }, scope.name,
            { scope = SearchScope.valueOf(it) }, Modifier.padding(top = 4.dp))
        LazyColumn(state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (scope == SearchScope.Functions || all && query.isNotEmpty()) item("functions") {
                FunctionResults(query, launcher, vm::navigate, dedicated = !all)
            }
            if (all || scope == SearchScope.Life) item("life") {
                LifeSearchCard(query, filter, state, vm, launcher, resumed) { category, range ->
                    if (category != filter.domain || range != filter.period) {
                        domain = category
                        period = range
                        scope = SearchScope.Life
                    }
                }
            }
            if (query.isEmpty() && all) item("suggestions") {
                ShadowCard(padding = 16.dp) {
                    Text("常用查找", style = MaterialTheme.typography.titleLarge)
                    for (id in listOf("finance/Prices", "invest/settlement", "agenda"))
                        FeatureRow(launcher, launcher.features.getValue(id), showModule = true)
                }
            }
            if (scope == SearchScope.Notes || all && query.isNotEmpty()) item("notes") {
                if (query.isNotEmpty()) LocalLibraryOverview(query, vm)
                else ShadowCard { FeatureRow(launcher, launcher.features.getValue("notes")) }
            }
            if (scope == SearchScope.Investment || all && query.isNotEmpty()) item("investment") {
                val directory = state.bot.projectDirectory
                val gateway = directory?.projects?.firstOrNull { it.id == "foliant" && (it.preview != null || directory.projectActivity) }
                when {
                    FoliantClient.configured -> ShadowCard {
                        Text(if (query.isEmpty()) "最近成交" else "持仓与成交", style = MaterialTheme.typography.titleLarge)
                        InvestmentOverview(query, vm, origin = Destination.OverviewSearch)
                    }
                    gateway != null && state.assistantOnline -> ShadowCard {
                        ShadowRow(Mark.Investment, gateway.preview ?: "投资项目", "当前助手连接支持浏览项目记录",
                            open = { vm.navigate(Destination.Project(gateway.id, origin = Destination.OverviewSearch)) })
                    }
                    !all -> ShadowEmptyState(Mark.Investment, "当前未配置投资搜索。")
                }
            }
            if (scope == SearchScope.Work || all && query.isNotEmpty()) item("works") {
                when {
                    state.assistantOnline && "workBrowse" in state.bot.capabilities -> ShadowCard {
                        Text("助手事项", style = MaterialTheme.typography.titleLarge)
                        AssistantOverview(query, vm, state, search = true)
                    }
                    !all -> ShadowEmptyState(Mark.Assistant, when {
                        state.connecting -> "正在连接助手…"
                        state.assistantOnline -> "当前助手服务未提供事项搜索。"
                        else -> "连接助手后可搜索事项。"
                    }) {
                        if (!state.connecting) TextButton(onClick = { launcher.open("settings") }) { Text("连接设置") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun LifeSearchCard(query: String, filter: LifeBrowseFilter, state: ScreenState, vm: BotViewModel,
    launcher: ModuleLauncher, resumed: Boolean, select: (String, BrowsePeriod) -> Unit) {
    val narrowed = filter.period != BrowsePeriod.All || filter.domain.isNotEmpty()
    ShadowCard(padding = 16.dp) {
        Text(if (query.isBlank() && !narrowed) "按日期和分类查找" else "生活记录", style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BrowseMenu(browseDomains.getValue(filter.domain), browseDomains.values.toList(), filter.domain.isNotEmpty()) {
                select(browseDomains.keys.elementAt(it), filter.period)
            }
            BrowseMenu(filter.period.title, BrowsePeriod.entries.map { it.title }, filter.period != BrowsePeriod.All) {
                select(filter.domain, BrowsePeriod.entries[it])
            }
            if (narrowed) TextButton(onClick = { select("", BrowsePeriod.All) }) { Text("重置") }
        }
        if (query.isNotEmpty() || narrowed) {
            val app = LocalContext.current.applicationContext as? ShadowApp
            var retry by remember { mutableIntStateOf(0) }
            val owner by activeOverviewOwner(app, resumed, retry)
            LocalLifeOverview(query, vm, state, owner, { retry++ }, day = filter.today, searchFilter = filter) {
                DataCaption("连接生活账号后可搜索")
            }
        } else ShadowRow(Mark.Calendar, "记录月历", "按日期浏览，回看往年同日", open = { launcher.open("calendar") })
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
