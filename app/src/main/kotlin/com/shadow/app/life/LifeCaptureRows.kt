package com.shadow.app.life

import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTabs
import com.shadow.app.Mark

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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val captureSections = linkedMapOf(
    "recordings" to "原音", "activities" to "活动", "orders" to "订单与规则", "originals" to "资料与餐食",
    "reviews" to "回顾", "sources" to "采集来源", "search" to "搜索", "archive" to "归档"
)

@Composable internal fun CaptureSectionSelector(section: String, select: (String) -> Unit) {
    val main = remember { captureSections.filterKeys { it != "sources" && it != "search" } }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (maxWidth < 330.dp || LocalDensity.current.fontScale > 1.3f) {
            var expanded by remember { mutableStateOf(false) }
            val current = captureSections[section] ?: "采集分区"
            OutlinedButton(onClick = { expanded = true }) {
                Text(current)
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Outlined.KeyboardArrowDown, "切换采集分区")
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                main.forEach { (key, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; select(key) },
                        trailingIcon = if (key == section) ({ Icon(Icons.Outlined.Check, "当前分区") }) else null)
                }
            }
        } else ShadowTabs(main, section, select)
    }
}

@Composable internal fun CaptureSourceRow(title: String, subtitle: String, icon: ImageVector, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ShadowCard(onClick = open, padding = 0.dp) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = MaterialTheme.shapes.small, color = Mark.Library.wash, contentColor = Mark.Library.ink) {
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
