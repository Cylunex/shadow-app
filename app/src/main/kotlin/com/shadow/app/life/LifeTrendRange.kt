package com.shadow.app.life

import com.shadow.app.MAX_TREND_DAYS
import com.shadow.app.shiftTrendDays
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Keep calendar presets aligned when the journal date moves across February. */
@Composable internal fun rememberTrendDays(end: LocalDate, initial: Int, setEnd: (LocalDate) -> Unit): Pair<Int, (LocalDate, Int) -> Unit> {
    var count by rememberSaveable { mutableIntStateOf(initial) }
    var anchor by rememberSaveable { mutableStateOf(end) }
    return shiftTrendDays(count, anchor, end) to { date, n ->
        anchor = date
        count = n
        setEnd(date)
    }
}

// The API only returns the newest 1000 points per metric. Split on whole days
// so daily ties retain server order and derived measurements keep their partners.
internal suspend fun readTrendRange(
    end: LocalDate, days: Int, keys: List<String>,
    read: suspend (String) -> List<JSONObject>,
): Map<String, JSONObject> {
    require(days in 1..MAX_TREND_DAYS)
    val points = keys.associateWith { JSONArray() }
    val incomplete = mutableSetOf<String>()
    // Reserve space for the newest complete days. Exhaustion must never look like full coverage.
    var requests = 0
    var retained = 0
    val pagesByKey = keys.associateWith { ArrayDeque<List<JSONObject>>() }
    suspend fun collect(from: LocalDate, to: LocalDate) {
        currentCoroutineContext().ensureActive()
        if (requests >= 48 || retained >= 24_000) {
            incomplete += keys
            return
        }
        requests++
        val rows = read("from=$from&to=$to&limit=1000")
        val pages = keys.associateWith { key -> rows.single { it.getString("metric_key") == key } }
        val clipped = pages.filterValues { it.getJSONObject("coverage").getBoolean("truncated") }
        if (from < to && clipped.values.any { it.getJSONArray("points").length() >= 1000 }) {
            val mid = from.plusDays((to.toEpochDay() - from.toEpochDay()) / 2)
            collect(mid.plusDays(1), to)
            collect(from, mid)
            return
        }
        incomplete += clipped.keys
        val count = pages.values.sumOf { it.getJSONArray("points").length() }
        if (count > 24_000 - retained) {
            incomplete += keys
            retained = 24_000
            return
        }
        for ((key, page) in pages) {
            val source = page.getJSONArray("points")
            val rows = ArrayList<JSONObject>(source.length())
            for (i in 0 until source.length()) {
                val row = source.getJSONObject(i)
                if (LocalDate.parse(row.getString("occurred_on")) in from..to) rows.add(row)
            }
            pagesByKey.getValue(key).addFirst(rows)
            retained += rows.size
        }
    }
    collect(end.minusDays(days - 1L), end)
    for ((key, pages) in pagesByKey) for (page in pages) for (row in page) points.getValue(key).put(row)
    return points.mapValues { (key, values) ->
        JSONObject().put("metric_key", key).put("points", values)
            .put("coverage", JSONObject().put("truncated", key in incomplete))
    }
}
