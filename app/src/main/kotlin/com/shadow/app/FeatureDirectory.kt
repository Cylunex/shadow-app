package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.life.DataCaption

@Composable internal fun DirectoryButton(open: () -> Unit, module: ShadowModule? = null) {
    val tint = if (module != null && shadowDark) shadowAccent(module.ordinal) else MaterialTheme.colorScheme.primary
    TextButton(onClick = open, colors = ButtonDefaults.textButtonColors(contentColor = tint),
        contentPadding = PaddingValues(start = 10.dp, end = 2.dp)) {
        Text("全部功能")
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FeatureDirectorySheet(module: ShadowModule?, launcher: ModuleLauncher, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background) {
        FeatureDirectory(module, launcher, close)
    }
}

// Only the built-in catalog is searched here. No record, portfolio or assistant requests.
@Composable internal fun FeatureDirectory(module: ShadowModule?, launcher: ModuleLauncher, close: () -> Unit) {
    var query by rememberSaveable(module) { mutableStateOf("") }
    var filter by rememberSaveable(module) { mutableStateOf("") }
    val selected = module ?: ShadowModule.entries.find { it.title == filter }
    val tab = filter.takeIf { module != null && it.isNotEmpty() }
    val groups = if (module != null) moduleLayouts.getValue(module).tabs.map { it.title }
                 else ShadowModule.entries.map { it.title }
    val results = remember(launcher.features, selected, tab, query) {
        launcher.features.values.directoryMatches(query, selected, tab)
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(.91f).imePadding().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text((module?.title ?: "全部") + "功能", style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f).semantics { heading() })
            DataCaption("${results.size} 项")
            IconButton(onClick = close) { Icon(Icons.Outlined.Close, "关闭功能目录") }
        }
        ShadowSearchBar(query, { query = it.take(80) }, "搜索${module?.title.orEmpty()}功能", Modifier.padding(vertical = 6.dp))
        key(query, selected, tab) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                item("filters") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (group in listOf("") + groups) {
                            ShadowFilterChip(filter == group, { filter = group }, { Text(group.ifEmpty { "全部" }) },
                                compact = true)
                        }
                    }
                }
                if (results.isEmpty()) item("empty") {
                    Spacer(Modifier.height(16.dp))
                    DataCaption(if (filter.isNotEmpty()) "「$filter」中没有匹配的功能" else "没有匹配的功能，试试其他关键词。")
                    if (filter.isNotEmpty()) TextButton(onClick = { filter = "" }) { Text("取消分类筛选") }
                }
                val sections = if (query.isNotBlank() || tab != null) mapOf("" to results)
                else results.groupBy { if (selected == null) it.location.module.title else it.location.tab }
                for ((title, list) in sections) {
                    if (title.isNotEmpty()) item("heading-$title") {
                        Text(title, Modifier.padding(top = 14.dp, bottom = 4.dp).semantics { heading() },
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                    }
                    items(list, key = { it.feature.key }) { (feature, location) ->
                        FeatureRow(launcher, feature, showModule = query.isNotBlank() && tab == null,
                            location = location.label, beforeOpen = close)
                    }
                }
            }
        }
    }
}
