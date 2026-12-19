package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.*
import org.json.JSONObject

internal fun LazyListScope.travelBagList(
    model: LifeTravelModel, data: TravelData, writable: Boolean, filter: String, onFilter: (String) -> Unit,
    search: String, onSearch: (String) -> Unit, open: ((JSONObject) -> Unit)? = null,
) {
    val checklist = data.bagList
    val rows = checklist?.travelRows("items").orEmpty()
    val enabled = writable && model.inlineItem == null && !model.busy
    val pending = model.inlineItem
    val pendingState = model.inlineState
    fun form() = travelForm(data, TravelEdit.Check)
    item("bag-summary") {
        ShadowCard(padding = 16.dp) {
            if (rows.isNotEmpty()) {
                val counts = rows.groupingBy { row ->
                    pendingState?.takeIf { row.getString("id") == pending } ?: row.getString("state")
                }.eachCount()
                val packed = counts["packed"] ?: 0
                val needed = counts["needed"] ?: 0
                val skipped = counts["skipped"] ?: 0
                val total = needed + packed
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MarkTile(Mark.Trip)
                    Column(Modifier.weight(1f)) {
                        Text(if (total == 0) "本次无需准备" else "已备好 $packed / $total 项",
                            style = MaterialTheme.typography.titleLarge)
                        DataCaption("待准备 $needed · 无需准备 $skipped")
                    }
                }
                if (total > 0) ShadowGoalBar(packed.toFloat() / total, if (needed == 0) Mark.Health.ink else Mark.Trip.ink,
                    Modifier.semantics { contentDescription = "行李准备进度" })
            } else Text("清单里还没有物品", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (writable) Button(enabled = enabled, onClick = { onFilter(""); onSearch(""); model.start(TravelEdit.Check, form()) }) {
                    Text("添加行李")
                }
                if (open != null && checklist != null) TextButton(enabled = pending == null, onClick = { open(checklist) }) {
                    Text("打开行李清单")
                }
            }
        }
    }
    if (rows.isEmpty()) return
    item("bag-filters") {
        ShadowChipRow {
            for ((key, label) in mapOf("" to "全部") + bagStates) {
                ShadowFilterChip(filter == key, { onFilter(key) }, enabled = pending == null, compact = true,
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) })
            }
        }
    }
    val query = listSearchKey(search)
    val shown = rows.filter {
        (filter.isEmpty() || it.getString("state") == filter) &&
            (query.isEmpty() || query in listSearchKey(it.getString("title")) || query in listSearchKey(it.travelText("note").orEmpty()))
    }
    item("bag-search") {
        Column {
            OutlinedTextField(search, onSearch, Modifier.fillMaxWidth(), singleLine = true, label = { Text("查找行李名称或备注") })
            CopyListButton("复制待准备名称", shown.filter { it.getString("state") == "needed" }.map { it.getString("title") }, pending == null)
        }
    }
    if (shown.isEmpty()) item { ShadowEmptyState(Mark.Trip, if (query.isEmpty()) "当前状态下没有物品。" else "没有符合搜索和准备状态的物品。") }
    items(shown, key = { "bag-" + it.getString("id") }) { row ->
        val id = row.getString("id")
        val updating = pending == id
        fun fields() = form().put("item", id)
        TravelBagRow(row, writable, enabled, pendingState.takeIf { updating },
            edit = { model.start(TravelEdit.Check, fields().put("title", row.getString("title")).put("note", row.travelText("note"))) },
            remove = { model.startAndSubmit(TravelEdit.Check, fields().put("remove", true)) },
            choose = { model.startAndSubmit(TravelEdit.Check, fields().put("state", it)) })
        if (updating) TravelInlineStatus(model)
    }
}

@Composable private fun TravelBagRow(
    row: JSONObject, writable: Boolean, enabled: Boolean, pendingState: String?,
    edit: () -> Unit, remove: () -> Unit, choose: (String) -> Unit,
) {
    val title = row.getString("title")
    val state = pendingState ?: row.getString("state")
    val skipped = state == "skipped"
    val packed = state == "packed"
    var menu by remember { mutableStateOf(false) }
    var confirm by rememberSaveable(row.getString("id")) { mutableStateOf(false) }
    ShadowCard(padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Checkbox(checked = packed, enabled = enabled && !skipped,
                onCheckedChange = { choose(if (it) "packed" else "needed") },
                modifier = Modifier.semantics { contentDescription = "备好$title" },
                colors = CheckboxDefaults.colors(checkedColor = Mark.Health.accent, checkmarkColor = Mark.Health.onAccent))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(bagStates.getValue(state), style = MaterialTheme.typography.labelMedium,
                    color = when { skipped -> MaterialTheme.colorScheme.onSurfaceVariant; packed -> Mark.Health.ink; else -> Mark.Trip.ink })
            }
            if (writable) Box {
                IconButton(enabled = enabled, onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, "$title 的操作")
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text(if (skipped) "恢复待准备" else "无需准备") },
                        onClick = { menu = false; choose(if (skipped) "needed" else "skipped") })
                    DropdownMenuItem(text = { Text("编辑事项") }, onClick = { menu = false; edit() })
                    DropdownMenuItem(text = { Text("移除此项") }, onClick = { menu = false; confirm = true })
                }
            }
        }
        row.travelText("note")?.let { DataCaption(it) }
        if (confirm && enabled) FlowRow {
            TextButton(onClick = { confirm = false; remove() }) { Text("确认移除此项", color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { confirm = false }) { Text("取消") }
        }
    }
}

@Composable internal fun TravelBagEditor(model: LifeTravelModel, data: TravelData) {
    val editing = model.form.has("item")
    val title = model.form.optString("title")
    val note = model.form.optString("note")
    val rows = data.bagList?.travelRows("items").orEmpty()
    val additions = remember(data, title) { bagAdditions(rows, title) }
    val choices = data.rows("trips").filterNot { it.getString("id") == data.target.tripId }
    var menu by remember { mutableStateOf(false) }
    var tooLong by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(if (editing) "编辑行李" else "添加行李", style = MaterialTheme.typography.headlineSmall)
        data.trip?.travelText("title")?.let { DataCaption(it) }
        if (!editing && choices.isNotEmpty()) {
            ShadowCard(padding = 14.dp) {
                Box {
                    ShadowRow(Mark.Trip, "复用旅程清单", open = if (model.busy) null else ({ menu = true }))
                    DropdownMenu(menu, { menu = false }) {
                        choices.forEach { trip ->
                            DropdownMenuItem(text = { Text(trip.getString("title") + " · " + trip.getString("starts_on")) },
                                onClick = { menu = false; model.reuseBags(trip.getString("id")) })
                        }
                    }
                }
                DataCaption("只填入需准备的物品名称。备注和勾选状态保留在原旅程。")
            }
        }
        ShadowTextField(title, {
            tooLong = it.length > if (editing) 200 else 60_000
            if (!tooLong) model.field("title", it)
        }, Modifier.fillMaxWidth(), enabled = !model.busy, singleLine = editing, minLines = if (editing) 1 else 5,
            maxLines = if (editing) 1 else 12, isError = tooLong || !editing && additions.error != null,
            label = { Text(if (editing) "行李名称" else "准备事项") },
            placeholder = { if (!editing) Text("每行一项，可直接粘贴多行") })
        if (tooLong) Text(if (editing) "名称最多 200 个字符。" else "内容过长，请分批加入。", color = MaterialTheme.colorScheme.error)
        if (editing) {
            ShadowTextField(note, { model.field("note", it.take(1000)) }, Modifier.fillMaxWidth(),
                enabled = !model.busy, label = { Text("清单备注（选填）") }, minLines = 2, maxLines = 6)
        } else if (title.isNotBlank()) {
            if (additions.error != null) Text(additions.error, color = MaterialTheme.colorScheme.error)
            else Text("将加入 ${additions.titles.size} 项，略过 ${additions.duplicates} 项重复名称。",
                color = Mark.Health.ink, style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = model::submit, modifier = Modifier.fillMaxWidth(),
            enabled = !model.busy && !tooLong && if (editing) title.isNotBlank() else additions.titles.isNotEmpty() && additions.error == null) {
            Text(if (editing) "保存事项" else "加入清单")
        }
    }
}
