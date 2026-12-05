package com.shadow.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

internal fun BigDecimal.roundedChange() = setScale(2, RoundingMode.HALF_UP)

private val tenThousand = BigDecimal("10000")

internal fun BigDecimal.compactInvestmentAmount(signed: Boolean = false): String {
    val value = roundedChange()
    val magnitude = value.abs()
    val compact = when {
        magnitude < tenThousand -> value.investmentAmount()
        magnitude.movePointLeft(4).roundedChange() >= tenThousand -> value.movePointLeft(8).investmentAmount() + "亿"
        else -> value.movePointLeft(4).investmentAmount() + "万"
    }
    return if (signed && value.signum() > 0) "+$compact" else compact
}

@Composable internal fun investmentChangeColor(value: BigDecimal?): Color = investmentDirectionColor(value?.roundedChange()?.signum())

@Composable internal fun investmentDirectionColor(sign: Int?): Color {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .4f
    return when (sign) {
        1 -> Color(if (dark) 0xFFE88276 else 0xFFB84233)
        -1 -> Color(if (dark) 0xFF6BC29E else 0xFF246B53)
        else -> colors.onSurfaceVariant
    }
}

@Composable internal fun FolioTableCell(
    primary: String, secondary: String?, modifier: Modifier, endAligned: Boolean = false,
    secondaryColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    primaryColor: Color = MaterialTheme.colorScheme.onSurface, singleLine: Boolean = false,
) {
    val align = if (endAligned) TextAlign.End else TextAlign.Start
    Column(modifier, horizontalAlignment = if (endAligned) Alignment.End else Alignment.Start) {
        Text(primary, textAlign = align, color = primaryColor,
            maxLines = if (singleLine) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
        if (secondary != null) Text(secondary, textAlign = align, color = secondaryColor,
            maxLines = if (singleLine) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable internal fun FolioTableHeader(vararg columns: Pair<String, Float>) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        columns.forEachIndexed { index, (label, width) ->
            Text(label, Modifier.weight(width), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium, textAlign = if (index == 0) TextAlign.Start else TextAlign.End)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable internal fun FolioMetrics(vararg metrics: Pair<String, String>, changes: Map<String, BigDecimal?> = emptyMap()) {
    MetricGrid(metrics.toList(), MaterialTheme.typography.titleMedium,
        valueColors = changes.mapValues { investmentChangeColor(it.value) })
}

@Composable internal fun FolioBadge(label: String, accent: Boolean = false, mark: Mark = Mark.Investment) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.small,
        color = if (accent) mark.wash else colors.surfaceContainerHigh,
        contentColor = if (accent) mark.ink else colors.onSurfaceVariant) {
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
        if (magnitude != 0f) drawRoundRect(changeColor, topLeft = Offset(minOf(mid, end.x), center.y - 2.5.dp.toPx()),
            size = Size(kotlin.math.abs(end.x - mid), 5.dp.toPx()), cornerRadius = CornerRadius(2.dp.toPx()))
        else drawCircle(colors.outline, 2.dp.toPx(), center)
    }
}
