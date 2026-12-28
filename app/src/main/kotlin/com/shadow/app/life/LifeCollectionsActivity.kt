package com.shadow.app.life

import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

class LifeCollectionsActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, account: String, subject: String, initial: LifeCollection? = null, selectExpense: Boolean = false, date: java.time.LocalDate? = null) =
            Intent(context, LifeCollectionsActivity::class.java).putExtra("account", account).putExtra("subject", subject).putExtra("section", initial?.name).putExtra("selectExpense", selectExpense).putExtra("refundDate", date?.toString())

        internal fun ledgerIntent(context: Context, owner: ProductSession, filter: LedgerFilter) =
            intent(context, owner.accountId, owner.subjectId, LifeCollection.Money)
                .putExtra("ledgerMonth", filter.month.toString()).putExtra("ledgerCurrency", filter.currency)
                .putExtra("ledgerDay", filter.day?.toString()).putExtra("ledgerCategory", filter.category)
                .putExtra("ledgerGeneration", owner.generation).putExtra("ledgerExpenses", filter.expensesOnly)

        internal fun searchIntent(context: Context, owner: ProductSession, query: String, filter: LifeBrowseFilter) =
            intent(context, owner.accountId, owner.subjectId, LifeCollection.Search).putExtra("query", query)
                .putExtra("searchDomain", filter.domain).putExtra("period", filter.period.name)
                .putExtra("searchFacts", filter.facts).putExtra("searchDay", filter.today.toString())
    }

    private var resumed by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); resumed++ }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as ShadowApp
        val selectExpense = intent.getBooleanExtra("selectExpense", false)
        val ledger = intent.getStringExtra("ledgerMonth")?.let {
            LedgerFilter(java.time.YearMonth.parse(it), intent.getStringExtra("ledgerCurrency"),
                intent.getStringExtra("ledgerCategory"), intent.getStringExtra("ledgerDay")?.let(java.time.LocalDate::parse),
                intent.getBooleanExtra("ledgerExpenses", false))
        }
        val initialSection = LifeCollection.entries.find { it.name == intent.getStringExtra("section") }
        val date = intent.getStringExtra("refundDate")?.let(java.time.LocalDate::parse) ?: java.time.LocalDate.now()
        setContent { BotTheme {
            WatchLifeBrowseOwner(app) { resumed++ }
            val launchChild = rememberLifeChildLauncher(this@LifeCollectionsActivity)
            val pages = rememberSaveableStateHolder()
            var domain by rememberSaveable { mutableStateOf(initialSection) }
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var failure by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(resumed) {
                try {
                    failure = null
                    owner = withContext(Dispatchers.IO) { app.sessions.active() }?.takeIf { it.accountId == intent.getStringExtra("account") &&
                        it.subjectId == intent.getStringExtra("subject") && (ledger == null || it.generation == intent.getLongExtra("ledgerGeneration", -1)) }
                    if (owner == null) failure = "生活账号已切换，请从当前账号重新打开记录。"
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { owner = null; failure = "无法读取本机生活账号，请重试。" }
            }
            val back = { if (domain == null || initialSection != null) finish() else domain = null }
            BackHandler(onBack = back)
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = { ShadowTopAppBar(title = { Text(if (selectExpense) "选择原支出" else ledger?.title ?: domain?.title ?: "浏览生活记录") }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            }, actions = { if (!selectExpense) LifeShellNavigation(this@LifeCollectionsActivity) }, scrollBehavior = scroll) }) { padding ->
                val active = owner
                val section = domain
                Box(Modifier.padding(padding)) {
                    when {
                        failure != null -> JournalError(requireNotNull(failure)) { resumed++ }
                        active == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        section == null -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item {
                                ShadowCard(padding = 12.dp) {
                                    ShadowRow(Mark.More, "全部功能", "查找服务、表单或业务记录", open = {
                                        launchChild(LifeFeatureDirectoryActivity.intent(this@LifeCollectionsActivity, active, date))
                                    })
                                    ShadowRowDivider()
                                    ShadowRow(Mark.Life, LifeCollection.Search.title, LifeCollection.Search.description,
                                        open = { domain = LifeCollection.Search })
                                }
                            }
                            item {
                                LifeSectionTitle("按领域查阅", Modifier.padding(bottom = 8.dp))
                                ShadowCard(padding = 12.dp) {
                                    LifeCollection.entries.filterNot { it == LifeCollection.Search }.forEachIndexed { index, entry ->
                                        if (index > 0) ShadowRowDivider()
                                        ShadowRow(lifeDomainMark(entry.domain), entry.title, entry.description, open = { domain = entry })
                                    }
                                }
                            }
                        }
                        else -> pages.SaveableStateProvider(active.accountId + "/" + active.subjectId + "/" + section.name) {
                            val sync = rememberJournalChanges(app, active)
                            CollectionList(section, refreshVersion = resumed to sync.revision,
                                initialAttention=if(section==LifeCollection.Items)CollectionFocus.entries.firstOrNull {
                                    it.deadline!=null && it.deadline==intent.getStringExtra("itemDeadline")
                                } ?: CollectionFocus.All else CollectionFocus.All,
                                offlineActions = if (selectExpense || ledger != null || section == LifeCollection.Search) null else ({
                                    CollectionActions(this@LifeCollectionsActivity, section, active, date, launchChild, offline = true)
                                }), initialQuery = intent.getStringExtra("query").orEmpty(),
                                initialFilter = intent.getStringExtra("searchDay")?.let { day ->
                                    LifeBrowseFilter(intent.getBooleanExtra("searchFacts", true), intent.getStringExtra("searchDomain").orEmpty(),
                                        BrowsePeriod.entries.firstOrNull { it.name == intent.getStringExtra("period") } ?: BrowsePeriod.All,
                                        java.time.LocalDate.parse(day))
                                }, browse = if (section == LifeCollection.Search) { options, term, cursor ->
                                readBrowseCollection(app, active, options.path(term,cursor)) { options.page(it,term) }
                            } else null, actions = if (selectExpense || ledger != null || section == LifeCollection.Search) null else ({
                                CollectionActions(this@LifeCollectionsActivity, section, active, date, launchChild)
                            }), filtered = if (section in setOf(LifeCollection.Library, LifeCollection.Plans, LifeCollection.Items)) ({ query, cursor, options ->
                                readBrowseCollection(app, active, section.path(query, cursor, options = options)) {
                                    section.page(it, query, cursor)
                                }
                            }) else null, thumbnail={id, size -> LibraryThumbnail(app,active,id,size)}, load = { query, cursor ->
                                val path = section.path(query, cursor, expensesOnly = selectExpense, ledger = ledger)
                                if (selectExpense) readLifeApi(app, active, path) { section.page(it.readLifeJson(), query) }
                                else readBrowseCollection(app, active, path) { section.page(it, query) }
                            }) { row ->
                                val target = row.target
                                val route = if (row.library) LifeReferenceActivity.forAccount(this@LifeCollectionsActivity, row.id, active.accountId, active.subjectId)
                                    else target?.let { LifeDayDetailActivity.intent(this@LifeCollectionsActivity, active, it).putExtra("selectExpense", selectExpense).putExtra("refundDate", intent.getStringExtra("refundDate")) }
                                route?.let(launchChild)
                            }
                        }
                    }
                }
            }
        } }
    }
}

@Composable private fun CollectionActions(host: Context, section: LifeCollection, owner: ProductSession,
    date: java.time.LocalDate, open: (Intent) -> Unit, offline: Boolean = false) {
    val mark = lifeDomainMark(section.domain)
    fun shortcut(title: String, route: () -> Intent) = LifeShortcut(mark, title) { open(route()) }
    fun entry(form: DailyEntry) = shortcut(form.label) { LifeDailyEntryActivity.intent(host, owner, form, date = date) }
    fun review(title: String, page: LifeReviewSection) = shortcut(title) { LifeReviewActivity.intent(host, owner, page, date = date) }
    val actions = if (offline) when (section) {
        LifeCollection.Money -> listOf(shortcut("记收支") { LifeMoneyEntryActivity.intent(host, owner, date) }, entry(DailyEntry.Purchase))
        LifeCollection.Health -> listOf(entry(DailyEntry.Measurement), entry(DailyEntry.Workout))
        LifeCollection.Travel -> listOf(entry(DailyEntry.Trip), entry(DailyEntry.Visit))
        LifeCollection.Library -> listOf(entry(DailyEntry.Library))
        LifeCollection.Items -> listOf(shortcut("新建物品") { LifeManagedActivity.intent(host, owner, section) })
        LifeCollection.Plans -> listOf(shortcut("新建项目") { LifeManagedActivity.intent(host, owner, section) })
        LifeCollection.Search -> return
    } else when (section) {
        LifeCollection.Money -> listOf(shortcut("记收支") { LifeMoneyEntryActivity.intent(host, owner, date) },
            shortcut("消费规划") { LifeFinanceActivity.intent(host, owner, date = date) },
            shortcut("账单导入") { LifeImportActivity.intent(host, owner) }, entry(DailyEntry.Purchase),
            shortcut("购买售后") { LifeAfterSaleActivity.intent(host, owner) })
        LifeCollection.Health -> listOf(shortcut("健康与饮食趋势") { LifeHealthInsightsActivity.intent(host, owner, day = date) },
            review("健康档案", LifeReviewSection.Recovery), entry(DailyEntry.Measurement), entry(DailyEntry.Workout),
            shortcut("训练计划") { LifeTrainingActivity.intent(host, owner, date = date) })
        LifeCollection.Travel -> listOf(shortcut("旅行地图") { LifeTravelActivity.intent(host, owner).putExtra("mapTab", true) },
            entry(DailyEntry.Trip), entry(DailyEntry.Visit))
        LifeCollection.Library -> listOf(entry(DailyEntry.Library))
        LifeCollection.Items -> listOf(shortcut("新建物品") { LifeManagedActivity.intent(host, owner, section) })
        LifeCollection.Plans -> listOf(shortcut("新建项目") { LifeManagedActivity.intent(host, owner, section) },
            review("每周行动", LifeReviewSection.Weekly), review("生活复盘", LifeReviewSection.Reviews))
        LifeCollection.Search -> return
    }
    LifeActionPanel(actions.first(), actions.drop(1), Modifier.padding(vertical = 8.dp))
}

/** Keep the first appearance of each record without re-indexing earlier pages. */
internal class CollectionRows {
    private val keys = mutableSetOf<String>()
    private val entries = mutableStateListOf<CollectionRow>()
    val rows: List<CollectionRow> get() = entries.toList()

    fun append(page: List<CollectionRow>) {
        entries.addAll(page.filter { keys.add(it.key) })
    }

    fun clear() {
        keys.clear()
        entries.clear()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CollectionList(section: LifeCollection, refreshVersion: Any? = null, offlineActions: (@Composable () -> Unit)? = null, actions: (@Composable () -> Unit)? = null, browse: (suspend (LifeBrowseFilter,String,String?) -> CollectionPage)? = null, load: suspend (String, String?) -> CollectionPage,
    filtered: (suspend (String, String?, RecordOptions) -> CollectionPage)? = null,
    thumbnail:(@Composable (String,Modifier)->Unit)?=null, initialQuery: String = "", initialFilter: LifeBrowseFilter? = null, initialAttention: CollectionFocus = CollectionFocus.All, open: (CollectionRow) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initialQuery) }
    var query by rememberSaveable { mutableStateOf(initialQuery.trim()) }
    var revision by rememberSaveable { mutableIntStateOf(0) }
    var domain by rememberSaveable { mutableStateOf(initialFilter?.domain.orEmpty()) }
    var period by rememberSaveable { mutableStateOf(initialFilter?.period ?: BrowsePeriod.All) }
    var facts by rememberSaveable { mutableStateOf(initialFilter?.facts ?: (section == LifeCollection.Search && initialQuery.isNotBlank())) }
    var attention by rememberSaveable(section) { mutableStateOf(initialAttention) }
    val filter = initialFilter?.copy(facts = facts, domain = domain, period = period) ?: LifeBrowseFilter(facts,domain,period)
    var libraryType by rememberSaveable { mutableStateOf<String?>(null) }
    var due by rememberSaveable { mutableStateOf(ActionDue.All) }
    var reading by rememberSaveable { mutableStateOf(ReadingStatus.All) }
    var documentKind by rememberSaveable { mutableStateOf<String?>(null) }
    var tag by rememberSaveable { mutableStateOf("") }
    var datedFrom by rememberSaveable { mutableStateOf("") }
    var datedTo by rememberSaveable { mutableStateOf("") }
    val options = RecordOptions(libraryType, attention, due, reading, documentKind = documentKind, tag = tag,
        documentFrom = datedFrom, documentTo = datedTo)
    val typeScroll = rememberScrollState()
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val search: () -> Unit = {
        query = text.trim()
        revision++
        focus.clearFocus()
    }
    val needsQuery = browse == null && section == LifeCollection.Search && query.isBlank()
    key(query, revision, filter, options.takeIf { filtered != null }) {
        var requestedDepth by rememberSaveable { mutableIntStateOf(1) }
        var loadedDepth by remember { mutableIntStateOf(0) }
        var retry by remember { mutableIntStateOf(0) }
        var records by remember { mutableStateOf(CollectionRows()) }
        var loadedVersion by remember { mutableStateOf(refreshVersion) }
        var temporary by remember { mutableStateOf(false) }
        var next by remember { mutableStateOf<String?>(null) }
        val visited = remember { mutableSetOf<String>() }
        var busy by remember { mutableStateOf(!needsQuery) }
        var cachedAt by remember { mutableStateOf<Long?>(null) }
        var limited by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var anchor by rememberSaveable { mutableIntStateOf(-1) }
        var offset by rememberSaveable { mutableIntStateOf(0) }
        var firstKey by rememberSaveable { mutableStateOf<String?>(null) }
        var openedKey by rememberSaveable { mutableStateOf<String?>(null) }
        var openedWidth by rememberSaveable { mutableIntStateOf(0) }
        var openedScale by rememberSaveable { mutableFloatStateOf(1f) }
        var restore by remember { mutableStateOf(false) }
        val list = rememberLazyListState()

        LaunchedEffect(requestedDepth, retry, refreshVersion) {
            if (needsQuery) return@LaunchedEffect
            busy = true
            error = null
            try {
                val replacing = loadedVersion != refreshVersion
                val result = if (replacing) CollectionRows() else records
                val cursors = if (replacing) mutableSetOf() else visited
                var depth = if (replacing) 0 else loadedDepth
                var cursor = if (replacing) null else next
                var oldest = if (replacing) null else cachedAt
                while (depth < requestedDepth && (depth == 0 || cursor != null)) {
                    val after = cursor
                    val page = browse?.invoke(filter, query, after)
                        ?: filtered?.invoke(query, after, options)
                        ?: load(query, after)
                    check(page.next == null || page.next != after && page.next !in cursors) { "分页未能继续，请重新查找。" }
                    after?.let(cursors::add)
                    result.append(page.rows)
                    page.cachedAt?.let { oldest = minOf(oldest ?: it, it) }
                    depth++
                    limited = page.limited
                    cursor = page.next
                    if (!replacing) {
                        next = cursor
                        loadedDepth = depth
                        cachedAt = oldest
                    }
                }
                if (replacing) {
                    records = result
                    visited.clear()
                    visited.addAll(cursors)
                    loadedDepth = depth
                    next = cursor
                    cachedAt = oldest
                    loadedVersion = refreshVersion
                }
                temporary = false
                restore = anchor >= 0
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (problem: Exception) {
                temporary = problem.isTemporaryLifeReadFailure()
                if (!temporary) {
                    cachedAt = null
                    records.clear()
                    next = null
                    loadedDepth = 0
                    visited.clear()
                }
                error = (problem as? IllegalStateException)?.message ?: "未能读取记录，请重试。"
            } finally {
                busy = false
            }
        }

        val density = androidx.compose.ui.platform.LocalDensity.current
        val width = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
        val galleryColumns = if (with(density) { width.toDp() } >= 320.dp && density.fontScale <= 1.4f) 2 else 1
        val imageOnly = section == LifeCollection.Library && libraryType == "image"
        val columns = if (imageOnly) galleryColumns else 1
        val rows = records.rows
        val visibleRows = remember(rows, attention, filtered != null) {
            if (filtered != null || attention == CollectionFocus.All) rows else rows.filter(attention::includes)
        }
        val content = remember(visibleRows, section, columns) { collectionLayout(section, visibleRows, columns == 2) }
        val filters = when (section) {
            LifeCollection.Items -> listOf(CollectionFocus.All, CollectionFocus.Owned, CollectionFocus.Return,
                CollectionFocus.Warranty, CollectionFocus.Past)
            LifeCollection.Plans -> listOf(CollectionFocus.All, CollectionFocus.Active)
            else -> emptyList()
        }
        val showAttention = filters.isNotEmpty()
        val showTypes = section == LifeCollection.Library && filtered != null
        val availableActions = when {
            cachedAt != null || temporary -> offlineActions
            error == null && loadedDepth > 0 -> actions
            else -> null
        }
        val showActions = availableActions != null
        val prefix = listOfNotNull("search", "documents".takeIf { showTypes }, "filters".takeIf { browse != null },
            "offline".takeIf { cachedAt != null }, "actions".takeIf { showActions }, "attention".takeIf { showAttention })
        if (restore && !busy && anchor >= 0) LaunchedEffect(content, columns) {
            val changed = width != openedWidth || density.fontScale != openedScale
            val key = if (changed) openedKey else firstKey
            val band = content.indexOfFirst { it.key == key || it.rows.any { record -> record.key == key } }
            val index = if (band >= 0) prefix.size + band else prefix.indexOf(key).takeIf { it >= 0 } ?: anchor
            val expectedSize = prefix.size + content.size + 1
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == expectedSize }
            list.scrollToItem(index.coerceIn(0, expectedSize - 1), if (changed) 0 else offset)
            anchor = -1
            restore = false
        }
        fun openRecord(row: CollectionRow) {
            anchor = list.firstVisibleItemIndex
            firstKey = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchor }?.key as? String
            openedKey = row.key
            openedWidth = width
            openedScale = density.fontScale
            offset = list.firstVisibleItemScrollOffset
            open(row)
        }
        val searchField: @Composable () -> Unit = {
            val hint = when (section) {
                LifeCollection.Plans -> "搜索项目、目标或行动"
                LifeCollection.Items -> "搜索物品或位置"
                LifeCollection.Search -> "搜索生活记录"
                else -> "搜索${section.title}"
            }
            ShadowSearchBar(text, { text = it.take(200) }, hint, onSubmit = search,
                onClear = { text = ""; search() })
        }
        ShadowRefresh(busy && loadedDepth == 0, { revision++ }, "刷新记录", Modifier.fillMaxSize(), enabled = !needsQuery && !busy) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(12.dp)) {
                if (showTypes) stickyHeader(key = "search") {
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                        searchField()
                        Row(Modifier.horizontalScroll(typeScroll), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            BrowseMenu(reading.title, ReadingStatus.entries.map { it.title }, reading != ReadingStatus.All) {
                                reading = ReadingStatus.entries[it]
                            }
                            ShadowFilterChip(libraryType == null, { libraryType = null }, label = { Text("全部") })
                            libraryTypes.forEach { (key, option) ->
                                ShadowFilterChip(libraryType == key, { libraryType = key }, label = { Text(option.first) })
                            }
                        }
                    }
                } else item(key = "search") { searchField() }
                if (showTypes) item(key = "documents") {
                    val kinds = listOf("发票","合同","体检报告","说明书")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        kinds.forEach { label ->
                            ShadowFilterChip(documentKind == label, { documentKind = label.takeUnless { it == documentKind } }, label = { Text(label) })
                        }
                    }
                    LibraryDocumentFilter(options) { selectedTag, from, to ->
                        tag = selectedTag
                        datedFrom = from
                        datedTo = to
                    }
                }
                if (browse != null) item(key = "filters") {
                    LifeBrowseControls(facts, domain, period, { facts = it }, { domain = it }, { period = it })
                }
                if (cachedAt != null) item(key = "offline") {
                    Column {
                        LifeOfflineLabel(cachedAt)
                        TextButton(onClick = { revision++ }) { Text("重新联网读取") }
                    }
                }
                if (showActions) item(key = "actions") { availableActions() }
                if (showAttention) item(key = "attention") {
                    Column {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (section == LifeCollection.Plans) BrowseMenu(due.title, ActionDue.entries.map { it.title }, due != ActionDue.All) {
                                due = ActionDue.entries[it]
                            }
                            for (filter in filters) ShadowFilterChip(attention == filter, {
                                attention = filter
                                list.requestScrollToItem(0)
                            }, { Text(filter.title) })
                        }
                    }
                }
                items(content, key = { it.key }) { band ->
                    if (band.heading != null) {
                        Text(band.heading, Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
                    } else if (imageOnly) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (photo in band.rows) Box(Modifier.weight(1f)) {
                            LibraryImageTile(photo, if (cachedAt == null) thumbnail else null,
                                if (photo.library || photo.target != null) ({ openRecord(photo) }) else null)
                        }
                        if (band.rows.size < columns) Spacer(Modifier.weight(1f))
                    } else {
                        val row = band.rows.single()
                        CollectionRecord(row,
                            preview = row.thumbnail?.takeIf { cachedAt == null }?.let { id -> thumbnail?.let { draw -> { draw(id, Modifier.size(56.dp)) } } },
                            open = if (row.library || row.target != null) ({ openRecord(row) }) else null,
                            showProjectState = section != LifeCollection.Plans,
                            searchQuery = if (section == LifeCollection.Search) query else "")
                    }
                }
                item(key = "status") {
                    when {
                        needsQuery -> Text("输入关键词查找餐食、收支、健康、行程或资料。", Modifier.padding(12.dp))
                        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != null -> JournalError(requireNotNull(error)) { retry++ }
                        next != null -> TextButton(onClick = { requestedDepth = loadedDepth + 1 }) { Text("更多记录") }
                        visibleRows.isEmpty() && rows.isNotEmpty() -> ShadowEmptyState(lifeDomainMark(section.domain), "已加载的记录中没有符合此筛选条件的结果。")
                        limited -> Text("查询结果不完整，请缩小搜索范围。")
                        rows.isEmpty() -> ShadowEmptyState(lifeDomainMark(section.domain), if (query.isBlank()) "还没有${section.title}记录。" else "没有找到符合条件的记录。")
                    }
                }
            }
        }
    }
}

@Composable private fun LibraryDocumentFilter(options: RecordOptions, apply: (String, String, String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var tag by rememberSaveable { mutableStateOf(options.tag) }
    var start by rememberSaveable { mutableStateOf(options.documentFrom) }
    var end by rememberSaveable { mutableStateOf(options.documentTo) }
    val active = listOf(options.tag,options.documentFrom,options.documentTo).any { it.isNotBlank() }
    Column {
        androidx.compose.material3.TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起筛选" else if (active) "已筛选 · ${options.tag} ${options.documentFrom} 至 ${options.documentTo}" else "按标签或资料日期筛选")
        }
        if (expanded) {
            androidx.compose.material3.OutlinedTextField(tag,{ tag = it.take(64) },label={Text("精确标签")},singleLine=true)
            androidx.compose.material3.OutlinedTextField(start,{ start = it.take(10) },label={Text("资料日期从 YYYY-MM-DD")},singleLine=true)
            androidx.compose.material3.OutlinedTextField(end,{ end = it.take(10) },label={Text("资料日期至 YYYY-MM-DD")},singleLine=true)
            val valid = listOf(start,end).all { it.isBlank() || runCatching { java.time.LocalDate.parse(it) }.isSuccess } &&
                (start.isBlank() || end.isBlank() || start <= end)
            if (!valid) Text("请核对起止日期")
            Row {
                androidx.compose.material3.TextButton(enabled=valid,onClick={expanded=false;apply(tag.trim(),start.trim(),end.trim())}){Text("应用筛选")}
                androidx.compose.material3.TextButton(onClick={tag="";start="";end="";expanded=false;apply("","","")}){Text("清除标签和日期")}
            }
        }
    }
}
