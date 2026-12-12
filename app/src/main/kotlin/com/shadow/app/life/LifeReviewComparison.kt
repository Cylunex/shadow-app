package com.shadow.app.life

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowDateField
import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowTone
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate

internal data class ReviewPeriod(val start: LocalDate, val end: LocalDate) {
    constructor(row: JSONObject) : this(LocalDate.parse(row.getString("from_on")), LocalDate.parse(row.getString("to_on")))

    fun previous(): ReviewPeriod? {
        val last = start.minusDays(1)
        val first = if (start.dayOfMonth == 1 && end == start.withDayOfMonth(start.lengthOfMonth()))
            last.withDayOfMonth(1) else start.minusDays(end.toEpochDay() - start.toEpochDay() + 1)
        return if (first.year < 1) null else ReviewPeriod(first, last)
    }

    fun fill(draft: JSONObject) = draft.put("from_on", start.toString()).put("to_on", end.toString())
}

internal fun reviewPresets(today: LocalDate): Map<String, ReviewPeriod> {
    val monday = reviewMonday(today)
    val month = today.withDayOfMonth(1)
    return linkedMapOf(
        "今天" to ReviewPeriod(today, today), "近七天" to ReviewPeriod(today.minusDays(6), today),
        "本周" to ReviewPeriod(monday, today), "上周" to ReviewPeriod(monday.minusWeeks(1), monday.minusDays(1)),
        "本月" to ReviewPeriod(month, today), "上月" to ReviewPeriod(month.minusMonths(1), month.minusDays(1))
    )
}

internal fun reviewListPath(domain: String?, on: String?, offset: Int) = buildString {
    require(offset in 0..1_000_000)
    append("/api/life/reviews?limit=20&offset=$offset")
    if (domain != null) {
        require(domain in reviewDomains)
        append("&domain=$domain")
    }
    if (on != null) append("&on=${LocalDate.parse(on)}")
}

private fun reviewScope(row: JSONObject) = row.getJSONArray("domains").let { values ->
    List(values.length(), values::getString).sorted()
}

internal fun reviewMatchPath(row: JSONObject, period: ReviewPeriod, revision: Int?): String {
    val path = "/api/life/reviews?limit=1"
    if (revision != null) {
        require(revision in 1 until row.getInt("revision"))
        return "$path&id=${reviewId(row.getString("id"))}&revision=$revision"
    }
    return "$path&from_on=${period.start}&to_on=${period.end}&time_zone=${Uri.encode(row.getString("time_zone"))}" +
        "&domains=${Uri.encode(reviewScope(row).joinToString(","))}"
}

// Older Life servers may ignore the comparison filters. Never display an unrelated snapshot.
internal fun requireReviewMatch(row: JSONObject, period: ReviewPeriod, revision: Int?, other: JSONObject) {
    check(ReviewPeriod(other) == period && row.getString("time_zone") == other.getString("time_zone") &&
        reviewScope(row) == reviewScope(other) &&
        (row.isNull("algorithm_version") || row.getString("algorithm_version") == other.getString("algorithm_version")) &&
        (revision == null || other.getInt("revision") == revision && other.getString("id") == row.getString("id"))) {
        "返回的复盘与所选条件不一致，请检查服务版本后重试。"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ReviewFilters(domain: String?, on: String?, change: (String?, String?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ShadowFilterChip(domain == null, { change(null, on) }, { Text("全部") })
        for ((key, label) in reviewDomains) {
            ShadowFilterChip(domain == key, { change(key, on) }, { Text(label) })
        }
    }
    ShadowDateField(on.orEmpty(), "包含日期") { change(domain, it.ifBlank { null }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ReviewComparison(
    row: JSONObject, localZone: String, read: suspend (ReviewPeriod, Int?) -> JSONObject?,
    prepare: (JSONObject) -> Unit, open: (DayRecordTarget) -> Unit,
) {
    val version = row.getInt("revision")
    val period = ReviewPeriod(row)
    val previous = period.previous()
    val zone = row.getString("time_zone")
    var typed by rememberSaveable(row.getString("id"), version) { mutableStateOf((version - 1).toString()) }
    val revision = typed.toIntOrNull()?.takeIf { it in 1 until version }
    // Zero denotes the previous period. Revisions start at one.
    var selection by rememberSaveable(row.getString("id"), version) { mutableStateOf<Int?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    Text("${period.start} 至 ${period.end}", style = MaterialTheme.typography.titleLarge)
    DataCaption("${domainLabels(row)} · 第 $version 版 · $zone")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (previous != null) ShadowFilterChip(selection == 0, { selection = if (selection == 0) null else 0 }, { Text("对照上一期") })
        if (version > 1) ShadowFilterChip((selection ?: 0) > 0, {
            selection = if ((selection ?: 0) > 0) null else revision ?: version - 1
        }, { Text("历史修订") })
    }
    val target = selection
    if (target != null && target > 0) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowTextField(typed, { typed = it.filter(Char::isDigit).take(10) }, Modifier.weight(1f),
                label = { Text("修订号 1 至 ${version - 1}") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedButton(enabled = revision != null && revision != selection, onClick = { selection = revision }) { Text("对照修订") }
        }
    }
    var baseline by remember(row, selection, retry) { mutableStateOf<JSONObject?>(null) }
    var busy by remember(row, selection, retry) { mutableStateOf(target != null) }
    var error by remember(row, selection, retry) { mutableStateOf<String?>(null) }
    if (target != null) {
        val range = if (target == 0) requireNotNull(previous) else period
        LaunchedEffect(row, target, retry) {
            try { baseline = read(range, target.takeIf { it > 0 }) }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { error = e.message ?: "未能读取对照。" }
            finally { busy = false }
        }
        val other = baseline
        when {
            busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
            error != null -> JournalError(requireNotNull(error)) { retry++ }
            other != null -> Text("对照 ${range.start} 至 ${range.end} · 第 ${other.getInt("revision")} 版",
                color = ShadowTone.Blue.ink, style = MaterialTheme.typography.titleSmall)
            target > 0 -> DataCaption("未找到第 $target 版。")
            else -> ShadowCard(padding = 14.dp) {
                DataCaption("尚无 ${range.start} 至 ${range.end} 同时区、同领域的复盘。")
                if (zone == localZone) Button(onClick = {
                    prepare(range.fill(JSONObject()).put("domains",row.getJSONArray("domains")).put("time_zone", zone))
                }) { Text("填入上一期日期和领域") }
            }
        }
    }
    ReviewFacts(row, baseline)
    val other = baseline
    if (other != null) {
        var showPrevious by rememberSaveable(selection) { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowFilterChip(!showPrevious, { showPrevious = false }, { Text("本期来源") })
            ShadowFilterChip(showPrevious, { showPrevious = true }, { Text("对照来源") })
        }
        if (showPrevious) limitations(other).forEach { DataCaption(it) }
        ReviewEvidence(if (showPrevious) other else row, open)
    } else ReviewEvidence(row, open)
}
