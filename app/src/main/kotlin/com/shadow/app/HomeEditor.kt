package com.shadow.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.shadow.app.life.DataCaption

private val editorTabs = linkedMapOf("cards" to "首页卡片", "pins" to "快捷操作")

@Composable internal fun HomeEditor(
    order: List<Indicator>, showPins: Boolean, setOrder: (List<Indicator>) -> Unit, launcher: ModuleLauncher,
    lifeLayout: (() -> Unit)?, close: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(if (showPins) "pins" else "cards") }
    var selecting by rememberSaveable { mutableStateOf(showPins) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(.84f).navigationBarsPadding().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selecting) IconButton(onClick = { selecting = false }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回排序")
            }
            Text(if (selecting) "选择快捷操作" else "首页布局", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = close) { Text("完成") }
        }
        if (selecting) {
            PinPicker(launcher)
        } else {
            ShadowTabs(editorTabs, tab, { tab = it })
            if (tab == "cards") {
                LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
                    itemsIndexed(order, key = { _, kind -> kind.name }) { index, kind ->
                        EditorRow(kind.label, kind.mark, index, order.size, move = { next ->
                            setOrder(order.toMutableList().apply { add(next, removeAt(index)) })
                        }, removeLabel = "隐藏", remove = { setOrder(order - kind) })
                    }
                    val hidden = Indicator.entries - order.toSet()
                    if (hidden.isNotEmpty()) {
                        item { Text("更多卡片", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium) }
                        items(hidden, key = { "hidden-" + it.name }) { kind ->
                            AddRow(kind.label, kind.mark, selected = false) { setOrder(order + kind) }
                        }
                    }
                    if (lifeLayout != null) item {
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        ShadowRow(Mark.Life, "生活首页布局", "管理生活页面的内容与顺序", open = lifeLayout)
                    }
                }
            } else {
                FilledTonalButton(onClick = { selecting = true }, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Text("添加快捷操作")
                }
                if (launcher.pins.isEmpty()) DataCaption("选择常用功能后，可以在首页直接打开。")
                LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                    itemsIndexed(launcher.pins, key = { _, id -> id }) { index, id ->
                        val feature = launcher.features.getValue(id)
                        EditorRow(feature.title, feature.mark, index, launcher.pins.size, move = { next ->
                            launcher.savePins(launcher.pins.toMutableList().apply { add(next, removeAt(index)) })
                        }, removeLabel = "移除", remove = { launcher.toggle(id) })
                    }
                }
            }
        }
    }
}

@Composable private fun EditorRow(
    title: String, mark: Mark, index: Int, size: Int, move: (Int) -> Unit, removeLabel: String, remove: () -> Unit,
) {
    if (index > 0) ShadowRowDivider()
    Row(Modifier.heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        MarkTile(mark, 34.dp)
        Text(title, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = { move(index - 1) }, enabled = index > 0) {
            Icon(Icons.Outlined.KeyboardArrowUp, "上移$title")
        }
        IconButton(onClick = { move(index + 1) }, enabled = index < size - 1) {
            Icon(Icons.Outlined.KeyboardArrowDown, "下移$title")
        }
        IconButton(onClick = remove) {
            Icon(Icons.Outlined.Close, "$removeLabel$title", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable private fun PinPicker(launcher: ModuleLauncher) {
    var query by rememberSaveable { mutableStateOf("") }
    var module by rememberSaveable { mutableStateOf<ShadowModule?>(null) }
    ShadowSearchBar(query, { query = it.take(80) }, "搜索快捷操作", Modifier.padding(top = 8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ShadowFilterChip(module == null, { module = null }, { Text("全部") })
        ShadowModule.entries.forEach { option ->
            ShadowFilterChip(module == option, { module = option }, { Text(option.title) })
        }
    }
    val results = remember(launcher.features, query, module) {
        val all = launcher.features.values
        (if (query.isBlank()) all else all.matchingFunctions(query)).filter { module == null || module == it.module }
    }
    key(query, module) {
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            if (results.isEmpty()) item { DataCaption("没有匹配的功能，试试其他关键词或模块。") }
            items(results, key = { it.key }) { feature ->
                AddRow(feature.title, feature.mark, feature.key in launcher.pins, feature.location) {
                    launcher.toggle(feature.key)
                }
            }
        }
    }
}

@Composable private fun AddRow(title: String, mark: Mark, selected: Boolean, caption: String? = null, toggle: () -> Unit) {
    val verb = if (selected) "移除" else "添加"
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = verb + title, onClick = toggle)
        .heightIn(min = 52.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        MarkTile(mark, 34.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (caption != null) DataCaption(caption)
        }
        Icon(if (selected) Icons.Outlined.Check else Icons.Outlined.Add, verb + title, Modifier.padding(horizontal = 12.dp),
            tint = if (selected) ShadowTone.Green.ink else MaterialTheme.colorScheme.primary)
    }
}
