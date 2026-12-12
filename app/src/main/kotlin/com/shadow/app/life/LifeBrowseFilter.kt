package com.shadow.app.life

import com.shadow.app.ShadowFilterChip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class BrowsePeriod(val title: String) { All("全部日期"), Today("今天"), Week("近七天"), Month("本月") }
internal val browseDomains=mapOf("" to "全部分类","meals" to "饮食","money" to "收支","health" to "健康","travel" to "旅行","library" to "资料")

internal data class LifeBrowseFilter(val facts: Boolean, val domain: String, val period: BrowsePeriod,
    val today: LocalDate = LocalDate.now(), val zone: ZoneId = ZoneId.systemDefault()) {
    init { require(domain in browseDomains) }
    private val dates: ClosedRange<LocalDate>? = when (period) {
        BrowsePeriod.Today -> today..today
        BrowsePeriod.Week -> today.minusDays(6)..today
        BrowsePeriod.Month -> today.withDayOfMonth(1)..today.withDayOfMonth(today.lengthOfMonth())
        BrowsePeriod.All -> null
    }

    fun path(term:String,cursor:String?):String {
        require(term.length <= 200)
        val timeline = term.isBlank() && dates == null
        val builder=(if(timeline) "/api/timeline" else "/api/search").toUri().buildUpon()
            .appendQueryParameter("view",if(facts) "facts" else "events")
            .appendQueryParameter("limit","50")
        if(domain.isNotEmpty()) builder.appendQueryParameter(if(timeline) "domains" else "types",domain)
        if(timeline) builder.appendQueryParameter("time_zone",zone.id)
        else {
            if (term.isNotBlank()) builder.appendQueryParameter("q",term)
            dates?.let {
                builder.appendQueryParameter("from_on", it.start.toString())
                    .appendQueryParameter("to_on_exclusive", it.endInclusive.plusDays(1).toString())
            }
        }
        cursor?.let { builder.appendQueryParameter("cursor",it) }
        return builder.build().toString()
    }

    fun page(json: JSONObject,term:String):CollectionPage {
        val selected=JSONArray()
        val rows=json.getJSONArray("items")
        val blankTerm = term.isBlank()
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i)
            if(domain.isNotBlank() && row.getString("domain")!=domain) continue
            val suppliedDate=row.opt("happened_on") as? String
            // Servers predating time_zone return UTC days for captured instants. Diary and document
            // dates can be recorded without a clock time and must retain their original calendar day.
            val timed=blankTerm && !row.isNull("happened_at") && when(row.getString("kind")) {
                "activity_capture","action_completion" -> true
                "reservation","trip_segment" -> suppliedDate != null  // chronological fallback may be the creation time
                else -> row.optBoolean("has_exact_time")
            }
            val date=when {
                timed -> Instant.parse(row.getString("happened_at")).atZone(zone).toLocalDate()
                suppliedDate != null -> LocalDate.parse(suppliedDate)
                !row.isNull("happened_at") -> Instant.parse(row.getString("happened_at")).atZone(zone).toLocalDate()
                else -> null
            }
            if (dates != null && (date == null || date !in dates)) continue
            val localDate = date?.toString()
            if (localDate != null && localDate != suppliedDate) {
                selected.put(JSONObject().apply {
                    for (key in row.keys()) put(key, row.get(key))
                    put("happened_on", localDate)
                })
            } else selected.put(row)
        }
        return LifeCollection.Search.page(JSONObject().put("items", selected)
            .put("next_cursor", json.opt("next_cursor")).put("truncated", json.optBoolean("truncated")), term)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable internal fun LifeBrowseControls(facts:Boolean,domain:String,period:BrowsePeriod,
    view:(Boolean)->Unit,category:(String)->Unit,range:(BrowsePeriod)->Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        BrowseMenu(if(facts) "全部数据" else "生活事件",listOf("生活事件","全部数据"), facts) { view(it==1) }
        BrowseMenu(browseDomains.getValue(domain),browseDomains.values.toList(), domain.isNotEmpty()) { category(browseDomains.keys.elementAt(it)) }
        BrowseMenu(period.title,BrowsePeriod.entries.map { it.title }, period != BrowsePeriod.All) { range(BrowsePeriod.entries[it]) }
    }
}

@Composable internal fun BrowseMenu(label: String, options: List<String>, active: Boolean, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        ShadowFilterChip(selected = active, onClick = { expanded = true }, label = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label)
                Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp))
            }
        })
        DropdownMenu(expanded=expanded,onDismissRequest={ expanded=false }) {
            options.forEachIndexed { index,title -> DropdownMenuItem(text={ Text(title) }, onClick={ select(index); expanded=false }) }
        }
    }
}
