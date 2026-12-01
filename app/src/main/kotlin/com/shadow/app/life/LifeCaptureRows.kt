package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val captureSections = linkedMapOf(
    "recordings" to "原音", "activities" to "活动", "orders" to "订单与规则", "originals" to "资料与餐食",
    "reviews" to "回顾", "sources" to "采集来源", "search" to "搜索", "archive" to "归档"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun CaptureSectionSelector(section: String, select: (String) -> Unit, allowSearch: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            FilledTonalButton(onClick = { expanded = true }) {
                Text(captureSections.getValue(section))
                Icon(Icons.Outlined.KeyboardArrowDown, "切换采集页面")
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                for ((id, title) in captureSections) DropdownMenuItem(text = { Text(title) }, onClick = {
                    expanded = false
                    select(id)
                }, trailingIcon = { if (id == section) Icon(Icons.Outlined.Check, "已选择") })
            }
        }
        if (section != "sources") TextButton(onClick = { select("sources") }) { Text("采集来源") }
        if (section != "search" && allowSearch) IconButton(onClick = { select("search") }) {
            Icon(Icons.Outlined.Search, "搜索来源")
        }
    }
}

@Composable internal fun CaptureSourceRow(title: String, subtitle: String, icon: ImageVector, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = MaterialTheme.shapes.small, color = colors.primaryContainer) {
                Icon(icon, null, Modifier.padding(8.dp).size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
}
