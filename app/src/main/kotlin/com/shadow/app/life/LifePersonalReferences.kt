package com.shadow.app.life

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowSearchBar
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** Use the same account-scoped read and cursor contract as the group's browse action. */
internal fun PersonalGroup.referenceSource(key: String): PersonalAction? {
    val browse = actions.filter { it.path != null }
    return when (key) {
        "left_id", "right_id" -> browse.firstOrNull { it.capability == "health.lab_results" && "id" in it.pick }
        "container_id", "parent_id" -> browse.firstOrNull { it.rows == "containers" }
        "workout_id", "report_id", "library_item_id", "trip_id", "purchase_item_id", "record_id", "segment_id", "food_ref_id", "item_id" ->
            browse.firstOrNull { key in it.pick }
        else -> null
    }
}

internal fun PersonalAction.referenceValues(key: String, row: JSONObject): Map<String, String> {
    val column = if (key in setOf("left_id", "right_id", "parent_id", "container_id")) "id" else pick[key] ?: return emptyMap()
    val id = row.reviewText(column) ?: return emptyMap()
    if (key == "workout_id" && capability == "health.records" && row.reviewText("kind") != "workout_session") return emptyMap()
    return buildMap {
        put(key, id)
        if (key == "report_id") row.reviewText("revision")?.let { put("report_revision", it) }
        if (key == "item_id") row.reviewText("revision")?.let { put("expected_revision", it) }
        if (key == "food_ref_id") row.reviewText("dish")?.let { put("dish", it) }
    }
}

@Composable internal fun PersonalReferencePicker(
    field: PersonalField, source: PersonalAction, owner: ProductSession, day: LocalDate,
    select: (Map<String, String>, String) -> Unit,
) {
    val app = LocalContext.current.applicationContext as ShadowApp
    val zone = ZoneId.systemDefault()
    var search by rememberSaveable { mutableStateOf("") }
    var cursor by remember { mutableStateOf(emptyMap<String,String>()) }
    var next by remember { mutableStateOf(emptyMap<String,String>()) }
    var result by remember { mutableStateOf(emptyList<JSONObject>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    val visited = remember { mutableSetOf<Map<String,String>>() }
    LaunchedEffect(owner, source, cursor, retry) {
        loading = true
        error = null
        try {
            val defaults = source.fields.associate { it.key to it.default(day, zone) }
            val page = readLifeApi(app, owner, source.uri(source.input(defaults, zone), cursor)) {
                source.page(it.readLifeJson(), cursor["offset"]?.toIntOrNull() ?: result.size)
            }
            check(page.next.isEmpty() || page.next != cursor && page.next !in visited) { "分页未能继续，请重新选择。" }
            visited += cursor
            result = if (cursor.isEmpty()) page.rows else result + page.rows
            next = page.next
        } catch (c: CancellationException) { throw c }
        catch (e: Exception) { error = e.message ?: "暂时无法读取记录。" }
        finally { loading = false }
    }
    Column(Modifier.fillMaxSize().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShadowSearchBar(search, { search = it }, "筛选已载入的记录")
        val options = result.mapNotNull { row ->
            val values = source.referenceValues(field.key, row)
            val name = personalRowTitle(row)
            val info = listOfNotNull(row.reviewText("occurred_on") ?: row.reviewText("tested_on"), row.reviewText("unit"),
                row.reviewText("merchant"), row.reviewText("source_name")).distinct().filter { it != name }.joinToString(" · ")
            if (values.isEmpty() || !(name + " " + info).contains(search.trim(), true)) null else Triple(values, name, info)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(options) { (values, title, info) ->
                ListItem(headlineContent = { Text(title) }, supportingContent = if (info.isEmpty()) null else ({ Text(info) }),
                    modifier = Modifier.clickable { select(values, title) })
            }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else if (error != null) item { JournalError(requireNotNull(error)) { retry++ } }
            else {
                if (options.isEmpty()) item { Text("已载入的记录中没有匹配项。") }
                if (next.isNotEmpty()) item { TextButton(onClick = { cursor = next }) { Text("加载更多记录") } }
            }
        }
    }
}
