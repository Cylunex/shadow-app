package com.shadow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** A value and its unit occupy a full row when either cell would wrap at the current font scale. */
@Composable internal fun MetricGrid(values: List<Pair<String, String>>, valueStyle: TextStyle, color: Color, valueColors: Map<String, Color> = emptyMap()) {
    if (values.isEmpty()) return
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.labelMedium
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fullWidth = with(density) { (maxWidth - 26.dp).roundToPx().coerceAtLeast(0) }
        val halfWidth = with(density) { ((maxWidth - 8.dp) / 2 - 24.dp).roundToPx().coerceAtLeast(0) }
        fun fits(text: String, style: TextStyle, width: Int) =
            !measure.measure(text, style, maxLines = 1, constraints = Constraints(maxWidth = width)).hasVisualOverflow
        val groups = values.chunked(2).flatMap { pair ->
            val fits = pair.all { (label, value) ->
                fits(label, labelStyle, halfWidth) && fits(value, valueStyle, halfWidth)
            }
            if (fits) listOf(pair) else pair.map(::listOf)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (group in groups) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, value) in group) Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.medium, color = color) {
                    Column(Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val fittedStyle = if (group.size == 1 && !fits(value, valueStyle, fullWidth)) {
                            val slightlySmaller = valueStyle.copy(fontSize = valueStyle.fontSize * 0.92f)
                            if (fits(value, slightlySmaller, fullWidth)) slightlySmaller
                            else valueStyle.copy(fontSize = valueStyle.fontSize * 0.875f)
                        } else valueStyle
                        SelectionContainer { Text(value, color = valueColors[label] ?: Color.Unspecified, style = fittedStyle.copy(fontFeatureSettings = "tnum")) }
                    }
                }
            }
        }
    }
}
