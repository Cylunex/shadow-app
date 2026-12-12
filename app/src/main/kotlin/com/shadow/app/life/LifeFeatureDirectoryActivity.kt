package com.shadow.app.life

import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.shadow.app.ShadowTopAppBar
import com.shadow.app.ShadowEmptyState

import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowSearchBar

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LifeFeatureDirectoryActivity:ComponentActivity(){
    companion object {
        internal fun intent(context:Context,owner:ProductSession,date:LocalDate=LocalDate.now())=Intent(context,LifeFeatureDirectoryActivity::class.java)
            .putExtra("date",date.toString()).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId).putExtra("generation",owner.generation)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app=application as ShadowApp
        val date=intent.getStringExtra("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        val expected=Triple(intent.getStringExtra("owner"),intent.getStringExtra("subject"),intent.getLongExtra("generation",-1))
        setContent { BotTheme {
            LifeFeatureDirectoryScreen(app,expected,date,::finish,rememberLifeChildLauncher(this))
        } }
    }
}

@Composable internal fun LifeFeatureDirectoryScreen(app:ShadowApp,expected:Triple<String?,String?,Long?>,
    date:LocalDate,back:()->Unit,launch:(Intent)->Unit) {
    val services=remember(app) {
        app.assets.open("life-personal-records.json").bufferedReader().use { lifeFeatures(personalGroups(it.readText())) }
    }
    val retained=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var owner by remember(expected) { mutableStateOf<ProductSession?>(null) }
    var authError by remember(expected) { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    WatchLifeBrowseOwner(app) { owner=null; attempt++ }
    val scope=rememberCoroutineScope()
    androidx.lifecycle.compose.LifecycleResumeEffect(expected,attempt) {
        val job=scope.launch {
            try {
                authError=null
                val active=withContext(Dispatchers.IO) { app.sessions.active() }
                check(active!=null && expected==Triple(active.accountId,active.subjectId,active.generation)) {
                    "生活账号已经切换，请从当前账号打开全部功能。"
                }
                owner=active
            } catch(c:CancellationException){throw c}
            catch(e:Exception){owner=null;authError=e.message}
        }
        onPauseOrDispose { job.cancel() }
    }
    Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
        val session=owner
        if(session==null)Column(Modifier.safeDrawingPadding().padding(16.dp)) {
            TextButton(onClick=back){Text("返回生活")}
            if(authError!=null)Text(authError.orEmpty()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        } else retained.SaveableStateProvider(libraryOwnerKey(session,"features")) {
            FeatureSearch(services,session,back,date,load={term,cursor->
                readBrowseCollection(app,session,LifeCollection.Search.path(term,cursor)){LifeCollection.Search.page(it,term)}
            },open={route->
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { app.checkLifeAccount(session) }
                        launch(route)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: IllegalStateException) {
                        authError = "生活账号已经切换。"
                        owner = null
                    }
                }
            })
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FeatureSearch(services:List<LifeFeature>,session:ProductSession,back:()->Unit,
    date:LocalDate=LocalDate.now(),load:suspend (String,String?)->CollectionPage,open:(Intent)->Unit){
    val context=androidx.compose.ui.platform.LocalContext.current
    var input by rememberSaveable {mutableStateOf("")}
    var expanded by rememberSaveable {mutableStateOf("")}
    val query=input.trim()
    val matching = remember(services, query) { services.matchingLifeFeatures(query) }
    val featured = remember(matching, query) {
        query.takeIf(String::isNotEmpty)?.let { term ->
            matching.firstOrNull { it.title.equals(term, ignoreCase = true) }
                ?: matching.firstOrNull { it.title.startsWith(term, ignoreCase = true) }
        }
    }
    var rows by remember(session,query){mutableStateOf(emptyList<CollectionRow>())}
    var after by remember(session,query){mutableStateOf<String?>(null)}
    var next by remember(session,query){mutableStateOf<String?>(null)}
    var cachedAt by remember(session,query){mutableStateOf<Long?>(null)}
    var error by remember(session,query){mutableStateOf<String?>(null)}
    var busy by remember(session,query){mutableStateOf(query.isNotBlank())}
    var retry by remember(session,query){mutableIntStateOf(0)}
    var depth by rememberSaveable(query) { mutableIntStateOf(1) }
    val visited = remember(session, query) { mutableSetOf<String>() }
    LaunchedEffect(session, query, after, retry) {
        if (query.isEmpty()) return@LaunchedEffect
        busy = true
        error = null
        try {
            val firstCursor = after
            if (firstCursor == null) delay(250)
            val pages = if (firstCursor == null) depth else 1
            var oldest = if (firstCursor == null) null else cachedAt
            val cursors = if (firstCursor == null) mutableSetOf<String>() else visited.toMutableSet()
            val loaded = mutableListOf<CollectionRow>()
            var cursor = firstCursor
            var count = 0
            do {
                cursor?.let { check(cursors.add(it)) { "记录分页未能继续。" } }
                val page = load(query, cursor)
                page.cachedAt?.let { oldest = minOf(oldest ?: it, it) }
                loaded.addAll(page.rows)
                cursor = page.next
                check(cursor == null || cursor !in cursors) { "记录分页未能继续。" }
                count++
            } while (cursor != null && count < pages)
            rows = (if (firstCursor == null) loaded else rows + loaded).distinctBy { it.key }
            cachedAt = oldest
            visited.clear()
            visited.addAll(cursors)
            depth = if (firstCursor == null) count else depth + count
            next = cursor
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (problem: Exception) {
            if (problem !is LifeConnectionUnavailable) {
                rows = emptyList()
                cachedAt = null
                next = null
                visited.clear()
            }
            error = problem.message ?: "记录搜索暂时不可用。"
        } finally {
            busy = false
        }
    }
    val colors = MaterialTheme.colorScheme
    val groups = remember(matching, featured) { matching.filterNot { it.key == featured?.key }.groupBy { it.group } }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).imePadding()) {
        ShadowTopAppBar(title = { Text("全部功能", Modifier.semantics { heading() }) }, navigationIcon = {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回生活") }
        }, scrollBehavior = scroll)
        ShadowSearchBar(input, { input = it.take(200) }, "搜索功能或记录", Modifier.padding(horizontal = 16.dp))
        key(query) {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (query.isNotEmpty()) {
                    val noResults = !busy && error == null && next == null && rows.isEmpty() && matching.isEmpty()
                    if (featured != null) item(key = "featured/${featured.key}") {
                        ShadowCard(padding = 12.dp) {
                            ShadowRow(lifeFeatureMark(featured.group), featured.title, note = featured.group, titleMaxLines = 3,
                                open = { open(featured.route(context, session, date)) })
                        }
                    }
                    if (!noResults) item { Text("业务记录", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium) }
                    if (cachedAt != null) item {
                        LifeOfflineLabel(cachedAt)
                        TextButton(onClick = { after = null; retry++ }) { Text("重新联网读取") }
                    }
                    items(rows, key = { "record/${it.key}" }) { row ->
                        val navigable = row.library || row.target != null
                        CollectionRecord(row, preview = null, open = if (!navigable) null else ({
                            if (row.library) open(LifeReferenceActivity.forAccount(context, row.id, session.accountId, session.subjectId))
                            else row.target?.let { open(LifeDayDetailActivity.intent(context, session, it)) }
                        }))
                    }
                    item {
                        when {
                            error != null -> JournalError(error.orEmpty()) { if (rows.isEmpty()) after = null; retry++ }
                            busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            next != null -> TextButton(onClick = { after = next }) { Text("更多业务记录") }
                            noResults -> ShadowEmptyState(Mark.Life, "没有匹配的功能或记录。")
                            rows.isEmpty() -> ShadowEmptyState(Mark.Life, "没有匹配的记录。")
                        }
                    }
                    if (!noResults) {
                        if (groups.isNotEmpty() || matching.isEmpty()) {
                            item { Text("功能入口", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium) }
                        }
                        if (matching.isEmpty()) item { ShadowEmptyState(Mark.Life, "没有匹配的功能。") }
                    }
                }
                for ((group, entries) in groups) {
                    item(key = "group/$group") {
                        if (query.isNotEmpty()) Text(group, Modifier.padding(top = 8.dp).semantics { heading() },
                            style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        else {
                            val isOpen = expanded == group
                            val mark = lifeFeatureMark(group)
                            Surface(onClick = { expanded = if (isOpen) "" else group },
                                modifier = Modifier.fillMaxWidth().semantics { stateDescription = if (isOpen) "已展开" else "已收起" },
                                shape = MaterialTheme.shapes.medium,
                                color = if (isOpen) colors.primaryContainer else colors.surface) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    MarkTile(mark, 34.dp)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(group, style = MaterialTheme.typography.titleMedium)
                                        if (!isOpen) Text(entries.take(3).joinToString(" · ") { it.title },
                                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text("${entries.size} 项", style = MaterialTheme.typography.labelMedium)
                                    Icon(if (isOpen) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown, null)
                                }
                            }
                        }
                    }
                    if (query.isNotEmpty() || expanded == group) items(entries, key = { it.key }) { feature ->
                        ShadowCard(padding = 12.dp) {
                            ShadowRow(lifeFeatureMark(group), feature.title, titleMaxLines = 3,
                                open = { open(feature.route(context, session, date)) })
                        }
                    }
                }
            }
        }
    }
}

internal fun lifeFeatureMark(group: String): Mark = when (group) {
    "饮食", "厨房", "门店食品库" -> Mark.Meal
    "健康", "健康与复盘", "健康与饮食", "体检项目对照", "不适发作", "路线与训练复盘" -> Mark.Health
    "财务", "通知", "售后与消费来源" -> Mark.Money
    "设备" -> Mark.Scale
    "旅行", "旅行小记与票据" -> Mark.Travel
    "快速记录" -> Mark.Quick
    "生活助手" -> Mark.Assistant
    "采集", "浏览", "资料筛选", "精选录音" -> Mark.Library
    else -> Mark.Life
}
