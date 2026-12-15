package com.shadow.app.life

import com.shadow.app.MAX_TREND_DAYS
import com.shadow.app.shiftTrendDays
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import java.time.LocalDate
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
    suspend fun collect(from: LocalDate, to: LocalDate) {
        val rows = read("from=$from&to=$to&limit=1000")
        val pages = keys.associateWith { key -> rows.single { it.getString("metric_key") == key } }
        val clipped = pages.filterValues { it.getJSONObject("coverage").getBoolean("truncated") }
        if (from < to && clipped.values.any { it.getJSONArray("points").length() >= 1000 }) {
            val mid = from.plusDays((to.toEpochDay() - from.toEpochDay()) / 2)
            collect(from, mid)
            collect(mid.plusDays(1), to)
            return
        }
        incomplete += clipped.keys
        for ((key, page) in pages) {
            val source = page.getJSONArray("points")
            val dest = points.getValue(key)
            for (i in 0 until source.length()) {
                val row = source.getJSONObject(i)
                if (LocalDate.parse(row.getString("occurred_on")) in from..to) dest.put(row)
            }
        }
    }
    collect(end.minusDays(days - 1L), end)
    return points.mapValues { (key, values) ->
        JSONObject().put("metric_key", key).put("points", values)
            .put("coverage", JSONObject().put("truncated", key in incomplete))
    }
}
