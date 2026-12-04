package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** A value and its unit occupy a full row when either cell would wrap at the current font scale. */
@Composable internal fun MetricGrid(values: List<Pair<String, String>>, valueStyle: TextStyle, valueColors: Map<String, Color> = emptyMap(),
    preferThreeColumns: Boolean = false) {
    if (values.isEmpty()) return
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val edge = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelMedium
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fullWidth = with(density) { (maxWidth - 24.dp).roundToPx().coerceAtLeast(0) }
        val halfWidth = with(density) { (maxWidth / 2 - 24.dp).roundToPx().coerceAtLeast(0) }
        fun fits(text: String, style: TextStyle, width: Int) =
            !measure.measure(text, style, maxLines = 1, constraints = Constraints(maxWidth = width)).hasVisualOverflow
        val thirdWidth = with(density) { (maxWidth / 3 - 24.dp).roundToPx().coerceAtLeast(0) }
        val groups = if (preferThreeColumns && values.size == 3 && values.all { (label, value) ->
            fits(label, labelStyle, thirdWidth) && fits(value, valueStyle, thirdWidth)
        }) listOf(values) else values.chunked(2).flatMap { pair ->
            val fits = pair.all { (label, value) ->
                fits(label, labelStyle, halfWidth) && fits(value, valueStyle, halfWidth)
            }
            if (fits) listOf(pair) else pair.map(::listOf)
        }
        Column {
            groups.forEachIndexed { index, group ->
                if (index > 0) HorizontalDivider(thickness = .5.dp, color = edge)
                Row(Modifier.fillMaxWidth().drawBehind {
                    for (index in 1 until group.size) {
                        val x = size.width * index / group.size
                        drawLine(edge, Offset(x, 0f), Offset(x, size.height), strokeWidth = .5.dp.toPx())
                    }
                }) {
                    for ((label, value) in group) {
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val fittedStyle = if (group.size == 1 && !fits(value, valueStyle, fullWidth)) {
                                val smaller = valueStyle.copy(fontSize = valueStyle.fontSize * .92f)
                                if (fits(value, smaller, fullWidth)) smaller
                                else valueStyle.copy(fontSize = valueStyle.fontSize * .875f)
                            } else valueStyle
                            SelectionContainer {
                                Text(value, color = valueColors[label] ?: MaterialTheme.colorScheme.onSurface,
                                    style = fittedStyle.copy(fontFeatureSettings = "tnum"))
                            }
                        }
                    }
                }
            }
        }
    }
}
