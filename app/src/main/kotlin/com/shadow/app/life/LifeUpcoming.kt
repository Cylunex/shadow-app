package com.shadow.app.life

import com.shadow.app.trackModuleRead
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class UpcomingEntry(
    val key: String, val day: LocalDate, val title: String, val note: String, val mark: Mark,
    val project: DayRecordTarget?, val bill: AgendaBill?,
)

internal data class UpcomingPage(val entries: List<UpcomingEntry>, val next: Int?, val cachedAt: Long? = null)

internal fun upcomingPath(start: LocalDate, zone: ZoneId, offset: Int) =
    "/api/planning/agenda?from_on=$start&to_on_exclusive=${start.plusDays(7)}&time_zone=${Uri.encode(zone.id)}&view=open&limit=20&offset=$offset"

private fun LocalDate.shortDate(relativeTo: LocalDate) =
    (if (year == relativeTo.year) "" else "${year}年") + "${monthValue}月${dayOfMonth}日"

internal fun upcomingPage(data: JSONObject, start: LocalDate, zone: ZoneId, offset: Int): UpcomingPage {
    check(data.getString("from_on") == start.toString() && data.getString("to_on_exclusive") == start.plusDays(7).toString()
        && data.getString("time_zone") == zone.id)
    val rows = data.getJSONArray("items")
    val entries = buildList {
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val day = LocalDate.parse(row.getString("due_on"))
            if (row.getString("state") !in setOf("open", "pending", "reminded", "snoozed")) continue
            check(!day.isBefore(start) && day.isBefore(start.plusDays(7)))
            val (kind, mark) = when (row.getString("source_kind")) {
                "recurring_occurrence" -> "周期事项" to Mark.Money
                "health_habit" -> "习惯" to Mark.Health
                else -> "项目行动" to Mark.CheckList
            }
            val bill = agendaBill(row)
            val time = row.reviewText("due_at")?.let {
                val local = Instant.parse(it).atZone(zone)
                local.format(DateTimeFormatter.ofPattern(if (day == local.toLocalDate()) "HH:mm" else "本地 M月d日 HH:mm"))
            }
            val state = when (row.getString("state")) { "snoozed" -> "已延后"; "reminded" -> "已提醒"; else -> null }
            val original = bill?.day
            val due = original?.takeIf { it != day }?.let { "原定${it.shortDate(day)}" }
            add(UpcomingEntry(row.getString("source_key"), day, row.getString("title"),
                listOfNotNull(time, kind, state, due).joinToString(" · "), mark, agendaProject(row), bill))
        }
    }
    val next = if (data.getBoolean("truncated")) (offset + rows.length()).also { check(it > offset) } else null
    return UpcomingPage(entries, next)
}

@Composable internal fun LifeUpcoming(app: ShadowApp, owner: ProductSession, day: LocalDate, launch: (Intent) -> Unit,
    preview: (() -> Unit)? = null, refreshEpoch: Int = 0) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    key(libraryOwnerKey(owner, "upcoming/$zone/$day")) {
        UpcomingList(day, preview, refreshEpoch = refreshEpoch, load = { start, offset ->
            val result = readLifeBrowseJson(app, owner, upcomingPath(start, zone, offset))
            upcomingPage(result.value, start, zone, offset).copy(cachedAt = result.cachedAt)
        }) { row ->
            when {
                row.bill != null -> launch(LifeFinanceActivity.intent(context, owner, LifeFinanceSection.Occurrences,
                    row.bill.id, row.bill.day))
                row.project != null -> launch(LifeDayDetailActivity.intent(context, owner, row.project))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun UpcomingList(day: LocalDate, preview: (() -> Unit)?,
    load: suspend (LocalDate, Int) -> UpcomingPage, refreshEpoch: Int = 0, open: (UpcomingEntry) -> Unit) {
    var past by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val start = if (past) day.minusDays(7) else day
    var selected by rememberSaveable(start.toString()) { mutableIntStateOf(-1) }
    val focus = if (selected < 0) null else start.plusDays(selected.toLong())
    var depth by rememberSaveable(start.toString()) { mutableIntStateOf(1) }
    var page by remember(start, revision, refreshEpoch) { mutableStateOf<UpcomingPage?>(null) }
    var loaded by remember(start, revision, refreshEpoch) { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember(start, revision, refreshEpoch) { mutableStateOf(true) }
    var error by remember(start, revision, refreshEpoch) { mutableStateOf(false) }
    val pending = com.shadow.app.LocalModuleRequests.current
    LaunchedEffect(start, depth, revision, retry, refreshEpoch) {
        loading = true
        error = false
        try {
            // Reopen the same portion of the list after editing a bill or a project.
            while (loaded < depth) {
                val old = page
                val offset = if (old == null) 0 else old.next ?: break
                val result = pending.trackModuleRead { load(start, offset) }
                val entries = (old?.entries.orEmpty() + result.entries).distinctBy { it.key }.sortedBy { it.day }
                check(offset == 0 || result.next == null || entries.size > old?.entries.orEmpty().size)
                page = result.copy(entries = entries, cachedAt = listOfNotNull(old?.cachedAt, result.cachedAt).minOrNull())
                loaded++
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
        finally { loading = false }
    }
    val rows = page?.entries.orEmpty()
    val groups = rows.groupBy { it.day }
    val more = page?.next != null
    val tone = if (past) ShadowTone.Orange else ShadowTone.Blue
    val heading: @Composable () -> Unit = {
        if (preview != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("未来七天安排", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = preview) { Text("查看全部") }
        } else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowFilterChip(!past, { past = false }, { Text("未来七天") })
            ShadowFilterChip(past, { past = true }, { Text("过去七天") })
            Spacer(Modifier.weight(1f))
            if (focus != null) TextButton(onClick = { selected = -1 }) { Text("看整周") }
            TextButton(onClick = { revision++ }, enabled = !loading) { Text("刷新") }
        }
        val summary = when {
            page == null -> ""
            more -> " · 已加载 ${rows.size} 项"
            else -> " · ${rows.size} 项${if (past) "未完成" else "待办"}"
        }
        DataCaption("${start.shortDate(day)} 至 ${start.plusDays(6).shortDate(day)}$summary")
        LifeOfflineLabel(page?.cachedAt)
        if (preview == null && (rows.isNotEmpty() || focus != null) && page != null) {
            UpcomingWeek(start, groups, more, tone, selected) { selected = if (selected == it) -1 else it }
        }
    }
    val status: @Composable () -> Unit = {
        when {
            error -> JournalError("暂时无法读取安排。") { retry++ }
            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            more && preview == null -> TextButton(onClick = { depth = loaded + 1 }) { Text("加载更多安排") }
            focus != null && focus !in groups -> DataCaption("${focus.shortDate(day)}没有待处理的安排。")
            rows.isEmpty() -> DataCaption("这七天没有待处理的安排。")
        }
    }
    fun dateLabel(date: LocalDate) = when (date) {
        day -> "今天"
        day.plusDays(1) -> "明天"
        day.minusDays(1) -> "昨天"
        else -> "${date.monthValue}月${date.dayOfMonth}日"
    }
    val entry: @Composable (UpcomingEntry) -> Unit = { row ->
        ShadowRow(row.mark, row.title, if (preview != null) "${dateLabel(row.day)} · ${row.note}" else row.note,
            titleMaxLines = 2, open = if (row.project != null || row.bill != null) ({ open(row) }) else null)
    }
    if (preview != null) ShadowCard(padding = 16.dp) {
        heading()
        rows.take(3).forEach { entry(it) }
        status()
    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Column { heading() } }
        for ((date, events) in groups) if (focus == null || date == focus) item(date.toString()) {
            ShadowCard(padding = 16.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(dateLabel(date), Modifier.weight(1f), color = tone.ink, style = MaterialTheme.typography.titleMedium)
                    DataCaption("周${weekDay(date)}")
                }
                events.forEachIndexed { index, row ->
                    if (index > 0) ShadowRowDivider()
                    entry(row)
                }
            }
        }
        item { status() }
    }
}

private fun weekDay(day: LocalDate) = "一二三四五六日"[day.dayOfWeek.value - 1]

@Composable private fun UpcomingWeek(start: LocalDate, groups: Map<LocalDate, List<UpcomingEntry>>, more: Boolean,
    tone: ShadowTone, selected: Int, select: (Int) -> Unit) {
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        val width = maxOf(maxWidth, 270.dp * scale)
        Row(Modifier.horizontalScroll(rememberScrollState()).width(width), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (index in 0..6) {
                val date = start.plusDays(index.toLong())
                val count = groups[date].orEmpty().size
                val active = index == selected
                val label = when {
                    count > 99 -> "99+"
                    more && count == 0 -> "…"
                    more -> "$count+"
                    count == 0 -> "–"
                    else -> "$count"
                }
                Surface(selected = active, onClick = { select(index) }, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = "$date，${if (more) "已加载" else ""}$count 项安排"
                    }, color = if (active) tone.accent else MaterialTheme.colorScheme.surface,
                    contentColor = if (active) tone.onAccent else MaterialTheme.colorScheme.onSurface) {
                    Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(weekDay(date).toString(), style = MaterialTheme.typography.labelMedium,
                            color = if (active) tone.onAccent else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium)
                        Text(label, style = MaterialTheme.typography.labelLarge, color = when {
                            active -> tone.onAccent
                            count > 0 -> tone.ink
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        })
                    }
                }
            }
        }
    }
}
