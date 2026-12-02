package com.shadow.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.MathContext

@Composable internal fun investmentChangeColor(value: BigDecimal?): Color {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .4f
    return when (value?.signum()) {
        1 -> if (dark) Color(0xFFFFA497) else Color(0xFFB23E32)
        -1 -> if (dark) Color(0xFF87D5A8) else Color(0xFF24734B)
        else -> colors.onSurfaceVariant
    }
}

@Composable internal fun FolioMetrics(vararg metrics: Pair<String, String>, changes: Map<String, BigDecimal?> = emptyMap()) {
    MetricGrid(metrics.toList(), MaterialTheme.typography.titleMedium, MaterialTheme.colorScheme.surfaceContainerHigh,
        valueColors = changes.mapValues { investmentChangeColor(it.value) })
}

@Composable internal fun FolioBadge(label: String, accent: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.small,
        color = if (accent) colors.primaryContainer else colors.secondaryContainer,
        contentColor = if (accent) colors.onPrimaryContainer else colors.onSecondaryContainer) {
        Text(label, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** Equal distances from the center represent equal absolute changes in the same section. */
@Composable internal fun PercentBar(value: BigDecimal?, maxAbs: BigDecimal?) {
    if (value == null || maxAbs == null) return
    val magnitude = if (maxAbs.signum() == 0) 0f else value.divide(maxAbs, MathContext.DECIMAL64).toFloat().coerceIn(-1f, 1f)
    val colors = MaterialTheme.colorScheme
    val changeColor = investmentChangeColor(value)
    Canvas(Modifier.fillMaxWidth().height(14.dp).padding(horizontal = 3.dp)) {
        val mid = size.width / 2
        val center = Offset(mid, size.height / 2)
        drawLine(colors.outlineVariant, Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx())
        drawLine(colors.outline, Offset(mid, 0f), Offset(mid, size.height), 1.dp.toPx())
        val end = Offset(mid * (1 + magnitude), center.y)
        if (magnitude != 0f) drawLine(changeColor, center, end, 5.dp.toPx(), StrokeCap.Round)
        else drawCircle(colors.outline, 2.dp.toPx(), center)
    }
}
