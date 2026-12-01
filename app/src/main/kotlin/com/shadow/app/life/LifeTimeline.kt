package com.shadow.app.life

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class DayEvent(
    val key: String, val domain: String, val title: String,
    val time: String?, val amount: String?, val related: List<String>,
    val detail: DayRecordTarget? = null, val libraryId: String? = null,
)
internal data class DaySlice(
    val date: LocalDate, val asOf: String, val domains: Set<String>, val total: Int,
    val items: List<DayEvent>, val next: String?,
)

private val domainNames = mapOf("meals" to "饮食", "money" to "收支", "health" to "健康", "travel" to "旅行",
    "library" to "资料", "items" to "物品", "plans" to "计划")
private val stableId = Regex("[a-z][a-z0-9_]{7,127}")
private val mealNames = mapOf("breakfast" to "早餐", "lunch" to "午餐", "dinner" to "晚餐", "snack" to "加餐", "other" to "其他餐食")

internal fun dayPath(date: LocalDate, zone: ZoneId, cursor: String?, facts: Boolean = false): String =
    "/api/life/day?view=${if (facts) "facts" else "events"}&date=$date&time_zone=${Uri.encode(zone.id)}&limit=30" +
        (cursor?.let { "&cursor=${Uri.encode(it)}" } ?: "")

internal fun readDaySlice(json: JSONObject, date: LocalDate, zone: ZoneId): DaySlice {
    check(json.getString("date") == date.toString() && json.getString("time_zone") == zone.id) { "返回的记录日期或时区已变化。" }
    val allowed = json.getJSONArray("authorized_domains")
    val domains = (0 until allowed.length()).mapTo(linkedSetOf(), allowed::getString)
    val rows = json.getJSONArray("items")
    val entries = buildList {
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val domain = row.getString("domain")
            if (domain !in domains) continue
            val kind = row.getString("kind")
            val id = row.getString("id")
            val title = row.getString("title")
            val links = row.getJSONArray("related")
            val related = buildList {
                for (j in 0 until links.length()) {
                    val link = links.getJSONObject(j)
                    if (link.getString("domain") in domains) add(link.getString("title"))
                }
            }
            // Other event types can use a synthetic midnight to sort a date-only fact.
            // Display a clock time only for event types backed by a real timestamp.
            val time = when (kind) {
                "activity_capture", "action_completion" -> Instant.parse(row.getString("happened_at"))
                    .atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
                else -> null
            }
            val amount = if (!row.isNull("amount") && !row.isNull("currency"))
                lifeMoneyText(row.getString("amount"), row.getString("currency")) else null
            val recordId = if (row.isNull("record_id")) null else row.getString("record_id")
            val target = DayRecordTarget(domain, kind, id, recordId)
            add(DayEvent("$domain/$kind/$id", domainNames[domain] ?: domain,
                if (kind == "meal") mealNames[title] ?: title else title, time, amount, related,
                detail = target.takeIf { it.path != null },
                libraryId = id.takeIf { kind == "library_item" && domain == "library" && id.startsWith("library_") && stableId.matches(id) }))
        }
    }
    val next = if (json.isNull("next_cursor")) null else json.getString("next_cursor").also {
        require(it.isNotBlank() && it.length <= 1000)
    }
    return DaySlice(date, json.getString("as_of"), domains, json.getInt("total"), entries.distinctBy { it.key }, next)
}

internal fun DaySlice.append(page: DaySlice): DaySlice {
    check(next != null && date == page.date && asOf == page.asOf && domains == page.domains) { "记录或授权已变化，请刷新。" }
    return page.copy(items = (items + page.items).distinctBy { it.key })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LifeTimelineScreen(onExit: () -> Unit, onLogin: () -> Unit, initialDate: LocalDate? = null, open: ((android.content.Intent) -> Unit)? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as ShadowApp
    var owner by remember { mutableStateOf<ProductSession?>(null) }
    var ready by remember { mutableStateOf(false) }
    var identityError by remember { mutableStateOf(false) }
    var epoch by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    var dateText by rememberSaveable { mutableStateOf((initialDate ?: LocalDate.now()).toString()) }
    val date = LocalDate.parse(dateText)
    var facts by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(attempt) {
        epoch++
        ready = false
        val job = scope.launch {
            try {
                owner = withContext(Dispatchers.IO) { app.sessions.active() }
                identityError = false
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                owner = null
                identityError = true
            }
            ready = true
        }
        onPauseOrDispose {
            job.cancel()
            ready = false
            owner = null
        }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("生活时间线") }, navigationIcon = {
            IconButton(onClick = onExit) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
        })
    }) { padding ->
        val session = owner
        Column(Modifier.fillMaxSize().padding(padding)) {
            when {
                !ready -> LinearProgressIndicator(Modifier.fillMaxWidth())
                identityError -> JournalError("无法读取 Life 的本机账号。") { attempt++ }
                session == null -> Button(onClick = onLogin, modifier = Modifier.padding(20.dp)) { Text("登录 Life") }
                else -> key(session.accountId,session.subjectId,session.generation,date,facts,epoch) {
                    val zone=ZoneId.systemDefault()
                    val openEvent:(DayEvent)->Unit = { event ->
                        val intent = when {
                            event.detail != null -> LifeDayDetailActivity.intent(context, session, event.detail)
                            event.libraryId != null -> LifeReferenceActivity.forAccount(context, event.libraryId, session.accountId, session.subjectId)
                            else -> null
                        }
                        intent?.let { if (open != null) open(it) else context.startActivity(it) }
                    }
                    DayEventList(date,{ dateText=it.toString() },openEvent,extras={
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected=!facts,onClick={facts=false},label={Text("生活事件")})
                            FilterChip(selected=facts,onClick={facts=true},label={Text("全部数据")})
                        }
                        LifeMemories(date,zone,openEvent) { path -> readLifeApi(app,session,path) { it.readLifeJson() } }
                    }) { cursor ->
                        val json = readLifeApi(app, session, dayPath(date, zone, cursor,facts)) { it.readLifeJson() }
                        readDaySlice(json, date, zone)
                    }
                }
            }
        }
    }
}

@Composable internal fun DayEventList(date: LocalDate, selectDate: (LocalDate) -> Unit, onOpen: (DayEvent) -> Unit, extras: (@Composable ()->Unit)? = null, load: suspend (String?) -> DaySlice) {
    var content by remember { mutableStateOf<DaySlice?>(null) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var request by remember { mutableIntStateOf(0) }
    val used = remember { mutableSetOf<String>() }
    fun reload() {
        content = null; cursor = null; used.clear(); error = null; loading = true; request++
    }
    LaunchedEffect(request) {
        try {
            val page = load(cursor)
            check(page.next == null || page.next != cursor && page.next !in used) { "分页未能继续，请刷新。" }
            content = if (cursor == null) page else checkNotNull(content).append(page)
            cursor?.let(used::add)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            // A failed continuation can mean that authorization was withdrawn.
            content = null
            error = (failure as? IllegalStateException)?.message ?: "暂时无法读取当日记录。"
        }
        loading = false
    }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            JournalDateSelector(date, selectDate)
            extras?.invoke()
            TextButton(onClick = ::reload, enabled = !loading) { Text("刷新") }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { message -> item { JournalError(message, ::reload) } }
        content?.let { page ->
            item {
                Text("当日记录 · ${page.total}", style = MaterialTheme.typography.titleLarge)
                val labels = page.domains.map { domainNames[it] ?: it }.joinToString("、")
                Text(if (labels.isEmpty()) "当前账号没有已授权的领域。" else "可查看 $labels", style = MaterialTheme.typography.bodySmall)
            }
            if (page.items.isEmpty() && page.domains.isNotEmpty()) item { Text("这一天没有记录。") }
            items(page.items, key = { it.key }) { row ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(listOfNotNull(row.domain, row.time).joinToString(" · "), style = MaterialTheme.typography.labelMedium)
                    Text(row.title, style = MaterialTheme.typography.titleMedium)
                    row.amount?.let { Text(it) }
                    if (row.related.isNotEmpty()) Text("关联记录 · " + row.related.joinToString("、"), style = MaterialTheme.typography.bodySmall)
                    if (row.detail != null || row.libraryId != null) {
                        TextButton(onClick = { onOpen(row) }) {
                            Text(when {
                                row.detail?.domain == "meals" -> "查看这餐"
                                row.libraryId != null -> "查看资料"
                                else -> "查看详情"
                            })
                        }
                    }
                    HorizontalDivider(Modifier.padding(top = 4.dp))
                }
            }
            if (page.next != null) item {
                OutlinedButton(enabled = !loading, onClick = { loading = true; cursor = page.next; request++ }) { Text("加载更多") }
            }
        }
    }
}

internal fun readLifeMemories(json:JSONObject,date:LocalDate,zone:ZoneId):List<Pair<Int,DayEvent>> {
    check(json.getString("date")==date.toString() && json.getString("time_zone")==zone.id) { "返回的往年记录日期或时区已变化。" }
    val allowed=json.getJSONArray("authorized_domains").let { list -> (0 until list.length()).map(list::getString).toSet() }
    val rows=json.getJSONArray("items")
    return buildList {
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i)
            val domain=row.getString("domain")
            if(domain !in allowed) continue
            val kind=row.getString("kind")
            val id=row.getString("id")
            val target=DayRecordTarget(domain,kind,id,row.opt("record_id") as? String)
            val title=row.getString("title")
            add(row.getInt("years_ago") to DayEvent("$domain/$kind/$id",domainNames[domain] ?: domain,
                if(kind=="meal") mealNames[title] ?: title else title,null,null,emptyList(),target.takeIf { it.path!=null }))
        }
    }
}

@Composable private fun LifeMemories(date:LocalDate,zone:ZoneId,open:(DayEvent)->Unit,load:suspend(String)->JSONObject) {
    var attempt by remember { mutableIntStateOf(0) }
    var memories by remember { mutableStateOf<List<Pair<Int,DayEvent>>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(attempt,date,zone) {
        failure=null
        try { memories=readLifeMemories(load("/api/life/memories?date=$date&time_zone=${Uri.encode(zone.id)}"),date,zone) }
        catch(e:CancellationException) { throw e }
        catch(e:Exception) { memories=null; failure=e.message ?: "往年记录读取失败。" }
    }
    failure?.let { JournalError(it) { attempt++ } }
    if(!memories.isNullOrEmpty()) {
        Text("往年今日",style=MaterialTheme.typography.titleMedium)
        for((years,row) in memories.orEmpty()) {
            val label="${years}年前 · ${row.domain} · ${row.title}"
            if(row.detail==null) Text(label) else TextButton(onClick={open(row)}) { Text(label) }
        }
    }
}
