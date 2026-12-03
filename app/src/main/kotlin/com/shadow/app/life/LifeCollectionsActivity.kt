package com.shadow.app.life

import com.shadow.app.ShadowEmptyState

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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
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
                .putExtra("ledgerGeneration", owner.generation)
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
                intent.getStringExtra("ledgerCategory"), intent.getStringExtra("ledgerDay")?.let(java.time.LocalDate::parse))
        }
        val initialSection = LifeCollection.entries.find { it.name == intent.getStringExtra("section") }
        val date = intent.getStringExtra("refundDate")?.let(java.time.LocalDate::parse) ?: java.time.LocalDate.now()
        setContent { BotTheme {
            WatchLifeBrowseOwner(app) { resumed++ }
            val launchChild = rememberLifeChildLauncher(this@LifeCollectionsActivity)
            val pages = rememberSaveableStateHolder()
            var domain by rememberSaveable { mutableStateOf(initialSection) }
            var owner by remember(resumed) { mutableStateOf<ProductSession?>(null) }
            var failure by remember(resumed) { mutableStateOf<String?>(null) }
            LaunchedEffect(resumed) {
                try {
                    owner = withContext(Dispatchers.IO) { app.sessions.active() }?.takeIf { it.accountId == intent.getStringExtra("account") &&
                        it.subjectId == intent.getStringExtra("subject") && (ledger == null || it.generation == intent.getLongExtra("ledgerGeneration", -1)) }
                    if (owner == null) failure = "生活账号已切换，请从当前账号重新打开记录。"
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { failure = "无法读取本机生活账号，请重试。" }
            }
            val back = { if (domain == null || initialSection != null) finish() else domain = null }
            BackHandler(onBack = back)
            Scaffold(topBar = { TopAppBar(title = { Text(if (selectExpense) "选择原支出" else ledger?.title ?: domain?.title ?: "浏览生活记录") }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            }) }) { padding ->
                val active = owner
                val section = domain
                Box(Modifier.padding(padding)) {
                    when {
                        failure != null -> JournalError(requireNotNull(failure)) { resumed++ }
                        active == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        section == null -> LazyColumn {
                            item { ListItem(headlineContent={Text("全部功能")},supportingContent={Text("查找服务、表单或业务记录")},
                                modifier=Modifier.fillMaxWidth().clickable{launchChild(LifeFeatureDirectoryActivity.intent(this@LifeCollectionsActivity,active,date))}) }
                            items(LifeCollection.entries.toList()) { item ->
                                ListItem(headlineContent = { Text(item.title) }, supportingContent = { Text(item.description) },
                                    modifier = Modifier.fillMaxWidth().clickable { domain = item })
                            }
                        }
                        else -> pages.SaveableStateProvider(active.accountId + "/" + active.subjectId + "/" + section.name) {
                            CollectionList(section, browse = if (section == LifeCollection.Search) { options, term, cursor ->
                                readBrowseCollection(app, active, options.path(term,cursor)) { options.page(it,term) }
                            } else null, actions = {
                                when {
                                    selectExpense || ledger != null -> Unit
                                    section == LifeCollection.Money -> {
                                        TextButton(onClick = { launchChild(LifeMoneyEntryActivity.intent(this@LifeCollectionsActivity, active, date)) }) { Text("记收支") }
                                        TextButton(onClick = { launchChild(LifeFinanceActivity.intent(this@LifeCollectionsActivity, active, date = date)) }) { Text("消费规划") }
                                        TextButton(onClick = { launchChild(LifeImportActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("账单导入") }
                                        DailyEntryButton(DailyEntry.Purchase, active, date = date, open = launchChild)
                                        TextButton(onClick = { launchChild(LifeAfterSaleActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("购买售后") }
                                    }
                                    section == LifeCollection.Items || section == LifeCollection.Plans -> TextButton(onClick = {
                                        launchChild(LifeManagedActivity.intent(this@LifeCollectionsActivity, active, section))
                                    }) { Text(if (section == LifeCollection.Items) "新建物品" else "新建项目") }
                                    section == LifeCollection.Health -> {
                                        TextButton(onClick = { launchChild(LifeHealthInsightsActivity.intent(this@LifeCollectionsActivity, active, day = date)) }) { Text("健康与饮食趋势") }
                                        TextButton(onClick = { launchChild(LifeReviewActivity.intent(this@LifeCollectionsActivity, active, LifeReviewSection.Recovery, date = date)) }) { Text("健康档案") }
                                        DailyEntryButton(DailyEntry.Measurement, active, date = date, open = launchChild)
                                        DailyEntryButton(DailyEntry.Workout, active, date = date, open = launchChild)
                                        TextButton(onClick = { launchChild(LifeTrainingActivity.intent(this@LifeCollectionsActivity, active, date = date)) }) { Text("训练计划") }
                                    }
                                    section == LifeCollection.Library -> DailyEntryButton(DailyEntry.Library, active, date = date, open = launchChild)
                                    section == LifeCollection.Travel -> {
                                        TextButton(onClick = { launchChild(LifeTravelActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("旅行地图") }
                                        DailyEntryButton(DailyEntry.Trip, active, date = date, open = launchChild)
                                        DailyEntryButton(DailyEntry.Visit, active, date = date, open = launchChild)
                                    }
                                    else -> Unit
                                }
                            }, filteredLibrary = if(section==LifeCollection.Library) ({ query, cursor, type ->
                                readBrowseCollection(app,active,section.path(query,cursor,libraryType=type)){section.page(it,query)}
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CollectionList(section: LifeCollection, actions: (@Composable () -> Unit)? = null, browse: (suspend (LifeBrowseFilter,String,String?) -> CollectionPage)? = null, load: suspend (String, String?) -> CollectionPage,
    filteredLibrary:(suspend (String,String?,String?)->CollectionPage)?=null,
    thumbnail:(@Composable (String,Modifier)->Unit)?=null, open: (CollectionRow) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var revision by rememberSaveable { mutableIntStateOf(0) }
    var domain by rememberSaveable { mutableStateOf("") }
    var period by rememberSaveable { mutableStateOf(BrowsePeriod.All) }
    var facts by rememberSaveable { mutableStateOf(false) }
    val filter = LifeBrowseFilter(facts,domain,period)
    var libraryType by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val search: () -> Unit = {
        query = text.trim()
        revision++
        focus.clearFocus()
    }
    val needsQuery = browse == null && section == LifeCollection.Search && query.isBlank()
    key(query, revision, filter, libraryType) {
        var requestedDepth by rememberSaveable { mutableIntStateOf(1) }
        var loadedDepth by remember { mutableIntStateOf(0) }
        var retry by remember { mutableIntStateOf(0) }
        var rows by remember { mutableStateOf(emptyList<CollectionRow>()) }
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

        LaunchedEffect(requestedDepth, retry) {
            if (needsQuery) return@LaunchedEffect
            busy = true
            error = null
            try {
                while (loadedDepth < requestedDepth && (loadedDepth == 0 || next != null)) {
                    val after = next
                    val page = browse?.invoke(filter, query, after)
                        ?: filteredLibrary?.invoke(query, after, libraryType)
                        ?: load(query, after)
                    check(page.next == null || page.next != after && page.next !in visited) { "分页未能继续，请重新查找。" }
                    after?.let(visited::add)
                    rows = (rows + page.rows).distinctBy { it.key }
                    page.cachedAt?.let { cachedAt = minOf(cachedAt ?: it, it) }
                    loadedDepth++
                    limited = page.limited
                    next = page.next
                }
                restore = anchor >= 0
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (problem: Exception) {
                if (problem !is LifeConnectionUnavailable && !(problem is LifeHttpFailure && (problem.status in 500..599 || problem.status in setOf(408,429)))) {
                    cachedAt = null
                    rows = emptyList()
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
        val content = remember(rows, section, columns) { collectionLayout(section, rows, columns == 2) }
        val showTypes = section == LifeCollection.Library && filteredLibrary != null
        val showActions = actions != null && cachedAt == null && !busy && error == null
        val prefix = listOfNotNull("search", "filters".takeIf { browse != null }, "types".takeIf { showTypes },
            "offline".takeIf { cachedAt != null }, "actions".takeIf { showActions })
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
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
            item(key = "search") {
                val hint = when (section) {
                    LifeCollection.Plans -> "筛选最近项目"
                    LifeCollection.Search -> "搜索生活记录"
                    else -> "搜索${section.title}"
                }
                ShadowSearchBar(text, { text = it.take(200) }, hint, onSubmit = search,
                    onClear = { text = ""; search() })
            }
            if (browse != null) item(key = "filters") {
                LifeBrowseControls(facts, domain, period, { facts = it }, { domain = it }, { period = it })
            }
            if (showTypes) item(key = "types") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ShadowFilterChip(libraryType == null, { libraryType = null }, label = { Text("全部") })
                    libraryTypes.forEach { (key, option) ->
                        ShadowFilterChip(libraryType == key, { libraryType = key }, label = { Text(option.first) })
                    }
                }
            }
            if (cachedAt != null) item(key = "offline") {
                Column {
                    LifeOfflineLabel(cachedAt)
                    TextButton(onClick = { revision++ }) { Text("重新联网读取") }
                }
            }
            if (showActions) item(key = "actions") { FlowRow { actions?.invoke() } }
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
                        open = if (row.library || row.target != null) ({ openRecord(row) }) else null)
                }
            }
            item(key = "status") {
                when {
                    needsQuery -> Text("输入关键词查找餐食、收支、健康、行程或资料。", Modifier.padding(12.dp))
                    busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    error != null -> JournalError(requireNotNull(error)) { retry++ }
                    next != null -> TextButton(onClick = { requestedDepth = loadedDepth + 1 }) { Text("更多记录") }
                    limited -> Text(if (section == LifeCollection.Plans) "服务仅提供最近 50 个项目。" else "仅显示本次查询的前 100 项，可缩小搜索范围。")
                    rows.isEmpty() -> ShadowEmptyState(lifeDomainMark(section.domain), if (query.isBlank()) "还没有${section.title}记录。" else "没有找到符合条件的记录。")
                }
            }
        }
    }
}
