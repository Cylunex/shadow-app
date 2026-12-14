package com.shadow.app.life

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark
import com.shadow.app.ShadowTone
import com.shadow.app.MarkTile
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
internal fun DayEvent.collectionRow() = CollectionRow(
    id = libraryId ?: detail?.id ?: key,
    title = title,
    subtitle = "",
    target = detail,
    library = libraryId != null,
    previewData = when {
        key.startsWith("money/") -> CollectionPreview.Money(amount, null)
        libraryId != null -> CollectionPreview.Library("资料", null, null)
        else -> CollectionPreview.Event(detail?.domain ?: key.substringBefore('/'))
    },
    date = time,
    kindLabel = detail?.kind?.let(::recordKindTitle) ?: domain,
    supporting = related.takeIf { it.isNotEmpty() }?.joinToString("、"),
    key = key,
)

internal data class DaySlice(
    val date: LocalDate, val asOf: String, val domains: Set<String>, val total: Int,
    val items: List<DayEvent>, val next: String?, val cachedAt: Long? = null,
    val counts: Map<LocalDate, Int>? = null,
)

internal val domainNames = mapOf("meals" to "饮食", "money" to "收支", "health" to "健康", "travel" to "旅行",
    "library" to "资料", "items" to "物品", "plans" to "计划")
private val stableId = Regex("[a-z][a-z0-9_]{7,127}")
private val mealNames = mapOf("breakfast" to "早餐", "lunch" to "午餐", "dinner" to "晚餐", "snack" to "加餐", "other" to "其他餐食")

private fun dayEventTitle(domain: String, kind: String, title: String): String = when {
    kind == "meal" -> mealNames[title] ?: title
    domain == "health" && kind == "observation" -> healthObservationTitle(title)
    else -> title
}

internal fun dayPath(date: LocalDate, zone: ZoneId, cursor: String?, facts: Boolean = false,
    domain: String = "", month: Boolean = false): String =
    "/api/life/day?view=${if (facts) "facts" else "events"}&date=$date&time_zone=${Uri.encode(zone.id)}&limit=30" +
        (if (domain in domainNames) "&domain=$domain" else "") +
        (if (month && cursor == null) "&include_month=true" else "") +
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
            val time = if (row.optBoolean("has_exact_time") || kind in setOf("activity_capture", "action_completion"))
                runCatching {
                    java.time.OffsetDateTime.parse(row.getString("happened_at")).atZoneSameInstant(zone)
                        .format(DateTimeFormatter.ofPattern("HH:mm"))
                }.getOrNull()
            else null
            val amount = if (!row.isNull("amount") && !row.isNull("currency"))
                lifeMoneyText(row.getString("amount"), row.getString("currency")) else null
            val recordId = if (row.isNull("record_id")) null else row.getString("record_id")
            val target = DayRecordTarget(domain, kind, id, recordId)
            add(DayEvent("$domain/$kind/$id", domainNames[domain] ?: domain,
                dayEventTitle(domain, kind, title), time, amount, related,
                detail = target.takeIf { it.path != null },
                libraryId = id.takeIf { kind == "library_item" && domain == "library" && id.startsWith("library_") && stableId.matches(id) }))
        }
    }
    val next = if (json.isNull("next_cursor")) null else json.getString("next_cursor").also {
        require(it.isNotBlank() && it.length <= 1000)
    }
    val counts = if (json.isNull("month_days")) null else json.reviewRows("month_days").associate { item ->
        val day = LocalDate.parse(item.getString("date"))
        check(day.withDayOfMonth(1) == date.withDayOfMonth(1))
        day to item.getInt("total").also { check(it > 0) }
    }
    return DaySlice(date, json.getString("as_of"), domains, json.getInt("total"), entries.distinctBy { it.key }, next, counts = counts)
}

internal fun DaySlice.append(page: DaySlice): DaySlice {
    check(next != null && date == page.date && asOf == page.asOf && domains == page.domains) { "记录或授权已变化，请刷新。" }
    return page.copy(counts = counts, cachedAt = listOfNotNull(cachedAt, page.cachedAt).minOrNull(), items = (items + page.items).distinctBy { it.key })
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable internal fun LifeTimelineScreen(onExit: () -> Unit, onLogin: () -> Unit, initialDate: LocalDate? = null,
    calendar: Boolean = false, upcoming: Boolean = false, open: ((android.content.Intent) -> Unit)? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as ShadowApp
    var owner by remember { mutableStateOf<ProductSession?>(null) }
    var ready by remember { mutableStateOf(false) }
    var identityError by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var epoch by remember { mutableIntStateOf(0) }
    val sync = rememberJournalChanges(app, owner)
    LaunchedEffect(sync.revision) { if (sync.revision > 0) epoch++ }
    WatchLifeBrowseOwner(app) { owner = null; ready = false; attempt++ }
    var dateText by rememberSaveable { mutableStateOf((initialDate ?: LocalDate.now()).toString()) }
    val date = LocalDate.parse(dateText)
    var facts by rememberSaveable { mutableStateOf(false) }
    var showMemories by rememberSaveable { mutableStateOf(false) }
    var showMonth by rememberSaveable { mutableStateOf(calendar) }
    var domain by rememberSaveable { mutableStateOf("") }
    val zone = ZoneId.systemDefault()
    val history = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(attempt) {
        val job = scope.launch {
            try {
                owner = withContext(Dispatchers.IO) { app.sessions.active() }
                identityError = false
                epoch++
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                owner = null
                identityError = true
            }
            ready = true
        }
        onPauseOrDispose {
            job.cancel()
        }
    }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = {
        ShadowTopAppBar(title = { Text(when { upcoming -> "七天安排"; showMonth -> "记录月历"; else -> "生活时间线" }) }, scrollBehavior = scroll, navigationIcon = {
            IconButton(onClick = onExit) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
        }, actions = {
            val current = owner
            if (!upcoming && date != LocalDate.now(zone) && ready && current != null) {
                TextButton(onClick = { dateText = LocalDate.now(zone).toString() }) { Text("今天") }
            }
            if (ready && !identityError && current != null) IconButton(onClick = {
                val destination = LifeCollectionsActivity.intent(context, current.accountId, current.subjectId, LifeCollection.Search, date = date)
                if (open != null) open(destination) else context.startActivity(destination)
            }) { Icon(Icons.Outlined.Search, "搜索生活记录") }
        })
    }) { padding ->
        val session = owner
        Column(Modifier.fillMaxSize().padding(padding)) {
            when {
                !ready -> LinearProgressIndicator(Modifier.fillMaxWidth())
                identityError -> JournalError("无法读取 Life 的本机账号。") { attempt++ }
                session == null -> Button(onClick = onLogin, modifier = Modifier.padding(20.dp)) { Text("登录 Life") }
                upcoming -> LifeUpcoming(app, session, date, open ?: { context.startActivity(it) }, refreshEpoch = epoch)
                else -> history.SaveableStateProvider(libraryOwnerKey(session, "day/$date/$zone/$facts/$domain/$showMonth")) {
                    val openingScope = rememberCoroutineScope()
                    var openingMeal by remember { mutableStateOf(false) }
                    var openError by remember { mutableStateOf<String?>(null) }
                    fun launch(intent: android.content.Intent) {
                        if (open != null) open(intent) else context.startActivity(intent)
                    }
                    val openEvent: (DayEvent) -> Unit = openEvent@{ event ->
                        if (openingMeal) return@openEvent
                        openError = null
                        val target = event.detail
                        if (target?.domain == "meals" && target.kind == "meal") {
                            openingMeal = true
                            openingScope.launch {
                                try {
                                    val snapshot = readLifeBrowseJson(app, session, requireNotNull(target.path))
                                    val mealDate = requireNotNull(target.readDetail(snapshot.value).mealDate)
                                    withContext(Dispatchers.IO) { app.checkLifeAccount(session) }
                                    launch(if (snapshot.cachedAt == null) LifeWorkspaceActivity.mealIntent(context, mealDate, target.id, session)
                                        else LifeDayDetailActivity.intent(context, session, target))
                                } catch (cancel: CancellationException) { throw cancel }
                                catch (_: Exception) { openError = "暂时无法打开这餐，请重新点按餐食记录。" }
                                finally { openingMeal = false }
                            }
                        } else {
                            val intent = when {
                                target != null -> LifeDayDetailActivity.intent(context, session, target)
                                event.libraryId != null -> LifeReferenceActivity.forAccount(context, event.libraryId, session.accountId, session.subjectId)
                                else -> null
                            }
                            intent?.let(::launch)
                        }
                    }
                    if (openingMeal) LinearProgressIndicator(Modifier.fillMaxWidth())
                    openError?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error) }
                    DayEventList(date,{ dateText=it.toString() },openEvent,refreshEpoch = epoch,extras={ page ->
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            ShadowFilterChip(showMonth, { showMonth = !showMonth }, { Text(if (showMonth) "收起月历" else "记录月历") })
                            val domains = listOf("") + domainNames.keys
                            BrowseMenu(domainNames[domain] ?: "全部领域", domains.map { domainNames[it] ?: "全部领域" },
                                domain.isNotEmpty()) { domain = domains[it] }
                            BrowseMenu(if (facts) "全部数据" else "生活事件", listOf("生活事件", "全部数据"), facts) { facts = it == 1 }
                            ShadowFilterChip(showMemories, { showMemories = !showMemories }, { Text(if (showMemories) "收起往年今日" else "往年今日") })
                        }
                        if (showMonth && page != null) {
                            if (page.counts == null) DataCaption("当前生活服务未提供月历统计。")
                            else RecordMonth(date, page.counts) { dateText = it.toString() }
                        }
                        if (showMemories) key(epoch) {
                            LifeMemories(date, zone, domain, facts, openEvent, { day ->
                                dateText = day.toString()
                                showMemories = false
                            }) { path -> readLifeBrowseJson(app, session, path) }
                        }
                        if (!showMonth && domain.isEmpty()) DailyRecordCheck(app, session, date, zone, epoch)
                    }) { cursor ->
                        val result = readLifeBrowseJson(app, session, dayPath(date, zone, cursor, facts, domain, showMonth))
                        readDaySlice(result.value, date, zone).copy(cachedAt = result.cachedAt)
                    }
                }
            }
        }
    }
}

@Composable private fun DailyRecordCheck(app: ShadowApp, session: ProductSession, day: LocalDate, zone: ZoneId, epoch: Int) {
    var open by rememberSaveable(day, zone) { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    TextButton(onClick = { open = !open }) { Text(if (open) "收起当日记录核查" else "核查当日记录") }
    if (!open) return
    val result by produceState<Result<JSONObject>?>(null, day, zone, revision, epoch) {
        value = try {
            val row = assistantPost(app, session, "/api/life/daily-record-check",
                JSONObject().put("date", day.toString()).put("time_zone", zone.id)
                    .put("expectations", JSONObject().put("minimum_meal_records", 0)))
            check(row.optString("date") == day.toString() && row.optString("time_zone") == zone.id)
            Result.success(row)
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { Result.failure(error) }
    }
    ShadowCard(padding = 12.dp) {
        val row = result?.getOrNull()
        when {
            result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            row == null -> JournalError("暂时无法核查当日记录，请确认当前账号有饮食、财务与健康读取权限。") { revision++ }
            else -> {
                val summary = listOf("餐食" to ("meals" to "count"), "购买" to ("purchases" to "records"),
                    "流水" to ("money" to "entries"), "健康记录" to ("health" to "facts")).mapNotNull { (label, path) ->
                    row.optJSONObject(path.first)?.optInt(path.second, -1)?.takeIf { it >= 0 }?.let { label to it.toString() }
                }
                LifeMetricGrid(summary, itemColors = summary.map { (label, _) ->
                    when (label) {
                        "餐食" -> Mark.Meal.ink
                        "购买" -> ShadowTone.Blue.ink
                        "流水" -> Mark.Money.ink
                        "健康记录" -> Mark.Health.ink
                        else -> null
                    }
                })
                if (row.optJSONObject("meals")?.optString("diary_state") == "complete") {
                    DataCaption("当天饮食已确认记全")
                }
                val messages = row.optJSONArray("actionable_messages")
                for (i in 0 until (messages?.length() ?: 0)) messages?.optString(i)?.takeIf { it.isNotBlank() }?.let { DataCaption(it) }
                com.shadow.app.localTimestampLabel(row.optString("as_of"), zone)?.let { DataCaption("核查时间 $it") }
                TextButton(onClick = { revision++ }) { Text("重新核查") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DayEventList(date: LocalDate, selectDate: (LocalDate) -> Unit, onOpen: (DayEvent) -> Unit,
    extras: (@Composable (DaySlice?) -> Unit)? = null, refreshEpoch: Int = 0, load: suspend (String?) -> DaySlice) {
    var content by remember { mutableStateOf<DaySlice?>(null) }
    var targetDepth by rememberSaveable { mutableIntStateOf(1) }
    var loadedDepth by remember { mutableIntStateOf(0) }
    var loadedEpoch by remember { mutableIntStateOf(refreshEpoch) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var request by remember { mutableIntStateOf(0) }
    var anchor by rememberSaveable { mutableIntStateOf(-1) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    var byType by rememberSaveable { mutableStateOf(true) }
    val used = remember { mutableSetOf<String>() }
    fun restart() {
        content = null
        used.clear()
        loadedDepth = 0
        targetDepth = 1
        anchor = 0
        offset = 0
    }
    fun read() {
        error = null
        loading = true
        request++
    }
    LaunchedEffect(request, refreshEpoch) {
        val refreshing = loadedEpoch != refreshEpoch && content != null
        var nextContent = if (refreshing) null else content
        var nextDepth = if (refreshing) 0 else loadedDepth
        val seen = if (refreshing) mutableSetOf() else used
        loading = true
        error = null
        try {
            while (nextDepth < targetDepth && (nextDepth == 0 || nextContent?.next != null)) {
                val previous = nextContent
                val cursor = previous?.next
                val page = load(cursor)
                check(page.next == null || page.next != cursor && page.next !in seen) { "分页未能继续，请刷新。" }
                nextContent = previous?.append(page) ?: page
                cursor?.let(seen::add)
                nextDepth++
                if (!refreshing) { content = nextContent; loadedDepth = nextDepth }
            }
            if (refreshing) {
                content = nextContent
                loadedDepth = nextDepth
                used.clear()
                used.addAll(seen)
            }
            loadedEpoch = refreshEpoch
            if (anchor >= 0) {
                list.requestScrollToItem(anchor, offset)
                anchor = -1
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            val interrupted = failure is LifeConnectionUnavailable || failure is LifeHttpFailure &&
                (failure.status in 500..599 || failure.status == 408 || failure.status == 429)
            if (!interrupted) restart()
            error = (failure as? IllegalStateException)?.message ?: "暂时无法读取当日记录。"
        } finally {
            loading = false
        }
    }
    val dayPage = content
    val loadingPage = loading
    val pageError = error
    LazyColumn(state = list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            JournalDateSelector(date, selectDate, showToday = false)
            extras?.invoke(dayPage)
        }
        item("day-heading") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                LifeSectionTitle(dayPage?.let { "当日记录 · ${it.total}" } ?: "当日记录", Modifier.weight(1f))
                TextButton(onClick = { restart(); read() }, enabled = !loadingPage) { Text("刷新") }
            }
            LifeOfflineLabel(dayPage?.cachedAt)
            dayPage?.let { page ->
                val domains = page.domains.joinToString("、") { domainNames[it] ?: it }
                DataCaption(if (domains.isEmpty()) "当前账号没有已授权的领域。" else "可查看 $domains")
            }
        }
        dayPage?.let { page ->
            if (page.items.isEmpty() && page.domains.isNotEmpty()) item { ShadowEmptyState(Mark.Life, "这一天没有记录。") }
            val groups = page.items.groupBy { it.domain }
            if (groups.size > 1) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShadowFilterChip(byType, onClick = { byType = true }, label = { Text("按类型") })
                    ShadowFilterChip(!byType, onClick = { byType = false }, label = { Text("按时间") })
                }
            }
            val sections = if (byType && groups.size > 1) groups.entries.map { it.key to it.value }
                else listOf(null to page.items)
            for ((heading, entries) in sections) {
                if (heading != null) item(key = "domain/$heading") { Text(heading, style = MaterialTheme.typography.titleMedium) }
                items(entries, key = { it.key }) { row ->
                    val target = row.detail != null || row.libraryId != null
                    val open = if (target) ({
                        anchor = list.firstVisibleItemIndex
                        offset = list.firstVisibleItemScrollOffset
                        onOpen(row)
                    }) else null
                    val mark = lifeDomainMark(row.key.substringBefore('/'))
                    ShadowCard(onClick = open, padding = 12.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MarkTile(mark, 36.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(row.title, style = MaterialTheme.typography.titleMedium)
                                DataCaption(listOfNotNull(row.time, row.detail?.kind?.let(::recordKindTitle) ?: row.domain).joinToString(" · "))
                                row.amount?.let { Text(it, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), color = mark.ink) }
                                if (row.related.isNotEmpty()) DataCaption("关联记录 · " + row.related.joinToString("、"))
                                if (open != null) Text(when {
                                    row.detail?.domain == "meals" -> "查看这餐"
                                    row.libraryId != null -> "查看资料"
                                    else -> "查看详情"
                                }, style = MaterialTheme.typography.labelMedium, color = mark.ink)
                            }
                            if (open != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            }
        }
        item {
            when {
                loadingPage -> LinearProgressIndicator(Modifier.fillMaxWidth())
                pageError != null -> JournalError(pageError, ::read)
                dayPage?.next != null -> OutlinedButton(onClick = { targetDepth = loadedDepth + 1; read() }) { Text("加载更多") }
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
                dayEventTitle(domain, kind, title),null,null,emptyList(),target.takeIf { it.path!=null },
                id.takeIf { domain == "library" && kind == "library_item" && stableId.matches(it) && it.startsWith("library_") }))
        }
    }
}

@Composable private fun LifeMemories(date:LocalDate,zone:ZoneId,domain:String,facts:Boolean,open:(DayEvent)->Unit,
    select:(LocalDate)->Unit,load:suspend(String)->LifeBrowseSnapshot<JSONObject>) {
    var attempt by remember { mutableIntStateOf(0) }
    var cachedAt by remember(date,zone) { mutableStateOf<Long?>(null) }
    var counts by remember { mutableStateOf(emptyMap<LocalDate,Int>()) }
    var memories by remember { mutableStateOf<List<Pair<Int,DayEvent>>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(attempt,date,zone) {
        failure=null
        try {
            val result = load("/api/life/memories?date=$date&time_zone=${Uri.encode(zone.id)}&view=" +
                (if (facts) "facts" else "events") + (if (domain in domainNames) "&domain=$domain" else ""))
            counts = result.value.reviewRows("days").associate { LocalDate.parse(it.getString("date")) to it.getInt("total") }
            memories = readLifeMemories(result.value,date,zone)
            cachedAt = result.cachedAt
        }
        catch(e:CancellationException) { throw e }
        catch(e:Exception) { memories=null; failure=e.message ?: "往年记录读取失败。" }
    }
    when {
        failure != null -> JournalError(requireNotNull(failure)) { attempt++ }
        memories == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> ShadowCard(padding = 12.dp) {
            LifeOfflineLabel(cachedAt)
            val rows = memories.orEmpty()
            if (rows.isEmpty()) DataCaption("往年同日没有可查看的记录。")
            for ((years, entries) in rows.groupBy { it.first }) {
                val day = date.minusYears(years.toLong())
                if (years !in 1..5 || day.dayOfMonth != date.dayOfMonth) continue
                TextButton(onClick = { select(day) }) { Text("$day · 查看当天全部" + (counts[day]?.let { " $it 条" } ?: "")) }
                for ((_, row) in entries.take(3)) {
                    ShadowRow(lifeDomainMark(row.key.substringBefore('/')), row.title, note = "${years}年前 · ${row.domain}",
                        titleMaxLines = 2, open = if (row.detail == null && row.libraryId == null) null else ({ open(row) }))
                }
            }
        }
    }
}
