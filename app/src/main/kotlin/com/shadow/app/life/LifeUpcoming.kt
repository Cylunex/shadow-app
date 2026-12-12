package com.shadow.app.life

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    val project: DayRecordTarget?, val bill: String?, val originalDay: LocalDate?,
)

internal data class UpcomingPage(val entries: List<UpcomingEntry>, val next: Int?, val cachedAt: Long? = null)

internal fun upcomingPath(start: LocalDate, zone: ZoneId, offset: Int) =
    "/api/planning/agenda?from_on=$start&to_on_exclusive=${start.plusDays(7)}&time_zone=${Uri.encode(zone.id)}&view=open&limit=20&offset=$offset"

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
            val target = row.getJSONObject("target")
            val (kind, mark) = when (row.getString("source_kind")) {
                "recurring_occurrence" -> "周期事项" to Mark.Money
                "health_habit" -> "习惯" to Mark.Health
                else -> "项目行动" to Mark.CheckList
            }
            val bill = target.reviewText("id")?.takeIf {
                target.optString("kind") == "money_occurrence" && it.matches(Regex("[a-z][a-z0-9_]{7,127}"))
            }
            val time = row.reviewText("due_at")?.let {
                val local = Instant.parse(it).atZone(zone)
                local.format(DateTimeFormatter.ofPattern(if (day == local.toLocalDate()) "HH:mm" else "本地 M月d日 HH:mm"))
            }
            val state = when (row.getString("state")) { "snoozed" -> "已延后"; "reminded" -> "已提醒"; else -> null }
            add(UpcomingEntry(row.getString("source_key"), day, row.getString("title"),
                listOfNotNull(time, kind, state).joinToString(" · "), mark, agendaProject(row), bill,
                target.reviewText("original_due_on")?.let(LocalDate::parse)))
        }
    }
    val next = if (data.getBoolean("truncated")) (offset + rows.length()).also { check(it > offset) } else null
    return UpcomingPage(entries, next)
}

@Composable internal fun LifeUpcoming(app: ShadowApp, owner: ProductSession, day: LocalDate, launch: (Intent) -> Unit,
    preview: (() -> Unit)? = null) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    key(libraryOwnerKey(owner, "upcoming/$zone/$day")) {
        UpcomingList(day, preview, load = { start, offset ->
            val result = readLifeBrowseJson(app, owner, upcomingPath(start, zone, offset))
            upcomingPage(result.value, start, zone, offset).copy(cachedAt = result.cachedAt)
        }) { row ->
            when {
                row.bill != null -> launch(LifeFinanceActivity.intent(context, owner, LifeFinanceSection.Occurrences,
                    row.bill, row.originalDay ?: row.day))
                row.project != null -> launch(LifeDayDetailActivity.intent(context, owner, row.project))
            }
        }
    }
}

@Composable internal fun UpcomingList(day: LocalDate, preview: (() -> Unit)?,
    load: suspend (LocalDate, Int) -> UpcomingPage, open: (UpcomingEntry) -> Unit) {
    var past by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val start = if (past) day.minusDays(7) else day
    var page by remember(start, revision) { mutableStateOf<UpcomingPage?>(null) }
    var offset by remember(start, revision) { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(start, offset, revision, retry) {
        loading = true
        error = false
        try {
            val result = load(start, offset)
            val old = page
            val entries = (old?.entries.orEmpty() + result.entries).distinctBy { it.key }.sortedBy { it.day }
            check(offset == 0 || result.next == null || entries.size > old?.entries.orEmpty().size)
            page = result.copy(entries = entries, cachedAt = listOfNotNull(old?.cachedAt, result.cachedAt).minOrNull())
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
        finally { loading = false }
    }
    val rows = page?.entries.orEmpty()
    val heading: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (past) "过去七天未完成" else "未来七天安排", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (preview != null) TextButton(onClick = preview) { Text("查看全部") }
            else TextButton(onClick = { revision++ }, enabled = !loading) { Text("刷新") }
        }
        if (preview == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowFilterChip(!past, { past = false }, { Text("未来七天") })
            ShadowFilterChip(past, { past = true }, { Text("过去七天") })
        }
        DataCaption("$start 至 ${start.plusDays(6)}")
        LifeOfflineLabel(page?.cachedAt)
    }
    val status: @Composable () -> Unit = {
        when {
            error -> JournalError("暂时无法读取安排。") { retry++ }
            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            page?.next != null && preview == null -> TextButton(onClick = { offset = requireNotNull(page?.next) }) { Text("加载更多安排") }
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
        for ((date, events) in rows.groupBy { it.day }) item(date.toString()) {
            ShadowCard(padding = 16.dp) {
                Text(dateLabel(date), color = if (past) ShadowTone.Orange.ink else ShadowTone.Blue.ink,
                    style = MaterialTheme.typography.titleMedium)
                events.forEachIndexed { index, row ->
                    if (index > 0) ShadowRowDivider()
                    entry(row)
                }
            }
        }
        item { status() }
    }
}
