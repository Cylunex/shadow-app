package com.shadow.app.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.Mark
import com.shadow.app.MarkTile
import com.shadow.app.MarkIcon
import com.shadow.app.ShadowCard
import com.shadow.app.shadowCardBorder
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider

internal data class LifeShortcut(val mark: Mark, val title: String, val open: () -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun LifeActionPanel(primary: LifeShortcut, secondary: List<LifeShortcut>, modifier: Modifier = Modifier) {
    ShadowCard(modifier, padding = 12.dp) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = primary.open) {
                MarkIcon(primary.mark, Modifier.size(17.dp), LocalContentColor.current)
                Spacer(Modifier.width(6.dp))
                Text(primary.title)
            }
            for (action in secondary) FilledTonalButton(onClick = action.open) { Text(action.title) }
        }
    }
}

@Composable internal fun LifeSectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable internal fun LifeShortcutGrid(entries: List<LifeShortcut>, columns: Int = 3) {
    if (entries.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val available = (maxWidth.value / (78 * fontScale)).toInt().coerceAtLeast(1)
        val count = minOf(columns, available, entries.size).let {
            when {
                entries.size == 4 && it == 3 -> 2
                entries.size == 3 && it == 2 -> 1
                else -> it
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in entries.chunked(count)) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (entry in row) {
                        Surface(entry.open, Modifier.weight(1f).fillMaxHeight(), shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface, border = shadowCardBorder()) {
                            if (count == 1) {
                                Row(Modifier.heightIn(min = 56.dp).padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    MarkTile(entry.mark, 34.dp)
                                    Text(entry.title, style = MaterialTheme.typography.titleSmall)
                                }
                            } else {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    MarkTile(entry.mark, 36.dp)
                                    Text(entry.title, style = MaterialTheme.typography.labelLarge,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                }
                            }
                        }
                    }
                    repeat(count - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable internal fun LifeShortcutGroup(title: String, entries: List<LifeShortcut>) {
    if (entries.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LifeSectionTitle(title)
        ShadowCard(padding = 12.dp) {
            entries.forEachIndexed { index, entry ->
                if (index > 0) ShadowRowDivider()
                ShadowRow(entry.mark, entry.title, titleMaxLines = 2, open = entry.open)
            }
        }
    }
}
