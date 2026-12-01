package com.shadow.app.life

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LifeCollectionsActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, account: String, subject: String, initial: LifeCollection? = null, selectExpense: Boolean = false, date: java.time.LocalDate? = null) =
            Intent(context, LifeCollectionsActivity::class.java).putExtra("account", account).putExtra("subject", subject).putExtra("section", initial?.name).putExtra("selectExpense", selectExpense).putExtra("refundDate", date?.toString())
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
        setContent { BotTheme {
            val launchChild = rememberLifeChildLauncher(this@LifeCollectionsActivity)
            val pages = rememberSaveableStateHolder()
            var domain by rememberSaveable { mutableStateOf(LifeCollection.entries.find { it.name == intent.getStringExtra("section") }) }
            var owner by remember(resumed) { mutableStateOf<ProductSession?>(null) }
            var failure by remember(resumed) { mutableStateOf<String?>(null) }
            LaunchedEffect(resumed) {
                try {
                    owner = withContext(Dispatchers.IO) { app.sessions.active() }?.takeIf { it.accountId == intent.getStringExtra("account") &&
                        it.subjectId == intent.getStringExtra("subject") }
                    if (owner == null) failure = "生活账号已切换，请从当前账号重新打开记录。"
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { failure = "无法读取本机生活账号，请重试。" }
            }
            val back = { if (domain == null || selectExpense) finish() else domain = null }
            BackHandler(onBack = back)
            Scaffold(topBar = { TopAppBar(title = { Text(if (selectExpense) "选择原支出" else domain?.title ?: "浏览生活记录") }, navigationIcon = {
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
                                modifier=Modifier.fillMaxWidth().clickable{launchChild(LifeFeatureDirectoryActivity.intent(this@LifeCollectionsActivity,active))}) }
                            items(LifeCollection.entries.toList()) { item ->
                                ListItem(headlineContent = { Text(item.title) }, supportingContent = { Text(item.description) },
                                    modifier = Modifier.fillMaxWidth().clickable { domain = item })
                            }
                        }
                        else -> pages.SaveableStateProvider(active.accountId + "/" + active.subjectId + "/" + section.name) {
                            CollectionList(section, browse = if (section == LifeCollection.Search) { options, term, cursor ->
                                readLifeApi(app, active, options.path(term,cursor)) { options.page(it.readLifeJson(),term) }
                            } else null, actions = {
                                when {
                                    selectExpense -> Unit
                                    section == LifeCollection.Money -> {
                                        TextButton(onClick = { launchChild(LifeMoneyEntryActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("记收支") }
                                        TextButton(onClick = { launchChild(LifeFinanceActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("消费规划") }
                                        TextButton(onClick = { launchChild(LifeImportActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("账单导入") }
                                        DailyEntryButton(DailyEntry.Purchase, active, open = launchChild)
                                        TextButton(onClick = { launchChild(LifeAfterSaleActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("购买售后") }
                                    }
                                    section == LifeCollection.Items || section == LifeCollection.Plans -> TextButton(onClick = {
                                        launchChild(LifeManagedActivity.intent(this@LifeCollectionsActivity, active, section))
                                    }) { Text(if (section == LifeCollection.Items) "新建物品" else "新建项目") }
                                    section == LifeCollection.Health -> {
                                        TextButton(onClick = { launchChild(LifeHealthInsightsActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("健康与饮食趋势") }
                                        TextButton(onClick = { launchChild(LifeReviewActivity.intent(this@LifeCollectionsActivity, active, LifeReviewSection.Recovery)) }) { Text("健康档案") }
                                        DailyEntryButton(DailyEntry.Measurement, active, open = launchChild)
                                        DailyEntryButton(DailyEntry.Workout, active, open = launchChild)
                                        TextButton(onClick = { launchChild(LifeTrainingActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("训练计划") }
                                    }
                                    section == LifeCollection.Library -> DailyEntryButton(DailyEntry.Library, active, open = launchChild)
                                    section == LifeCollection.Travel -> {
                                        TextButton(onClick = { launchChild(LifeTravelActivity.intent(this@LifeCollectionsActivity, active)) }) { Text("旅行地图") }
                                        DailyEntryButton(DailyEntry.Trip, active, open = launchChild)
                                        DailyEntryButton(DailyEntry.Visit, active, open = launchChild)
                                    }
                                    else -> Unit
                                }
                            }, filteredLibrary = if(section==LifeCollection.Library) ({ query, cursor, type ->
                                readLifeApi(app,active,section.path(query,cursor,libraryType=type)){section.page(it.readLifeJson(),query)}
                            }) else null, thumbnail={id -> LibraryThumbnail(app,active,id)}, load = { query, cursor ->
                                readLifeApi(app, active, section.path(query, cursor, expensesOnly = selectExpense)) { section.page(it.readLifeJson(), query) }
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
    thumbnail:(@Composable (String)->Unit)?=null, open: (CollectionRow) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var domain by rememberSaveable { mutableStateOf("") }
    var period by rememberSaveable { mutableStateOf(BrowsePeriod.All) }
    var facts by rememberSaveable { mutableStateOf(false) }
    val filter = LifeBrowseFilter(facts,domain,period)
    var libraryType by rememberSaveable { mutableStateOf<String?>(null) }
    val search: () -> Unit = { query = text.trim(); revision++ }
    Column(Modifier.fillMaxSize()) {
        if (actions != null) FlowRow(Modifier.padding(horizontal = 12.dp)) { actions() }
        OutlinedTextField(value = text, onValueChange = { text = it.take(200) },
            label = { Text(when (section) { LifeCollection.Plans -> "筛选最近项目"; LifeCollection.Search -> "搜索生活记录"; else -> "搜索${section.title}" }) },
            singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            trailingIcon = { TextButton(onClick = search) { Text("查找") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }))
        if (section==LifeCollection.Library && filteredLibrary!=null) FlowRow(Modifier.padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            FilterChip(libraryType==null,{libraryType=null},label={Text("全部")})
            libraryTypes.forEach{(key,option)->FilterChip(libraryType==key,{libraryType=key},label={Text(option.first)})}
        }
        if (browse != null) LifeBrowseControls(facts,domain,period,{ facts=it },{ domain=it },{ period=it })
        if (browse == null && section == LifeCollection.Search && query.isBlank()) {
            Text("输入关键词查找餐食、收支、健康、行程或资料。", Modifier.padding(16.dp))
            return@Column
        }
        key(query, revision, filter, libraryType) {
            var depth by rememberSaveable { mutableIntStateOf(1) }
            var rows by remember { mutableStateOf(emptyList<CollectionRow>()) }
            var cursor by remember { mutableStateOf<String?>(null) }
            var next by remember { mutableStateOf<String?>(null) }
            val visited = remember { mutableSetOf<String>() }
            var busy by remember { mutableStateOf(true) }
            var limited by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(cursor) {
                busy = true
                error = null
                try {
                    suspend fun page(after: String?) = browse?.invoke(filter,query,after) ?: filteredLibrary?.invoke(query,after,libraryType) ?: load(query,after)
                    var loaded = page(cursor)
                    val batch = loaded.rows.toMutableList()
                    if (cursor == null) {
                        var count = 1
                        while (count < depth && loaded.next != null) {
                            val after = requireNotNull(loaded.next)
                            check(visited.add(after)) { "分页未能继续，请刷新记录。" }
                            loaded = page(after)
                            batch.addAll(loaded.rows)
                            count++
                        }
                        depth = count
                    }
                    check(loaded.next == null || loaded.next != cursor && loaded.next !in visited) { "分页未能继续，请刷新记录。" }
                    cursor?.let { visited.add(it); depth++ }
                    rows = (rows + batch).distinctBy { it.key }
                    next = loaded.next
                    limited = loaded.limited
                } catch (cancel: CancellationException) { throw cancel }
                catch (problem: Exception) {
                    if (cursor == null) visited.clear()
                    rows = emptyList()
                    error = (problem as? IllegalStateException)?.message ?: "未能读取记录，请重试。"
                } finally { busy = false }
            }
            LazyColumn(state = rememberLazyListState(), contentPadding = PaddingValues(12.dp)) {
                val batches = rows.mapNotNull { it.batch }.groupingBy { it }.eachCount()
                val shown = mutableSetOf<String>()
                for (row in rows) {
                    val batch = row.batch
                    if (batch != null && (batches[batch] ?: 0)>1 && shown.add(batch)) item(key="batch/$batch") {
                        Text("同批上传 · ${batches[batch]} 条",Modifier.padding(12.dp),style=MaterialTheme.typography.labelLarge)
                    }
                    item(key=row.key) {
                    val modifier = if (row.library || row.target != null) Modifier.clickable { open(row) } else Modifier
                    ListItem(headlineContent = { Text(row.title) },
                        supportingContent = row.subtitle.takeIf(String::isNotEmpty)?.let { { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) } },
                        leadingContent=row.thumbnail?.let{id->thumbnail?.let{draw->{draw(id)}}}, modifier = modifier.fillMaxWidth())
                    }
                }
                item {
                    when {
                        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != null -> JournalError(requireNotNull(error)) { revision++ }
                        next != null -> TextButton(onClick = { cursor = next }) { Text("更多记录") }
                        limited -> Text(if (section == LifeCollection.Plans) "服务仅提供最近 50 个项目。" else "仅显示本次查询的前 100 项，可缩小搜索范围。")
                        rows.isEmpty() -> Text(if (query.isBlank()) "还没有${section.title}记录。" else "没有找到符合条件的记录。", Modifier.padding(12.dp))
                    }
                }
            }
        }
    }
}
