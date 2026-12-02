package com.shadow.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shadow.app.life.DataCaption
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class Mark(val light: Long, val dark: Long, val path: String) {
    Overview(0xFF474F8D, 0xFFBBC1FF, "M3 4H10V13H3Z M14 4H21V9H14Z M3 17H10V21H3Z M14 13H21V21H14Z"),
    Life(0xFF65577F, 0xFFD1C2E9, "M4 18Q1 6 19 3Q22 17 11 19Q7 20 4 18 M3 21L15 9"),
    Health(0xFF366C4B, 0xFFAFDEAB, "M2 12H7L10 5L14 19L17 12H22"),
    Money(0xFF45578A, 0xFFB5C8F7, "M20 8H4V6L17 3V8 M4 8Q3 8 3 10V18Q3 20 5 20H21V8Z M21 12H16V16H21"),
    Investment(0xFF1B6196, 0xFFA3D3FC, "M3 4V20H21 M6 14L11 9L15 12L21 5 M17 5H21V9"),
    Assistant(0xFF333333, 0xFFE5E5E5, "M10 3Q11 10 17 12Q11 13 10 21Q9 14 3 12Q9 10 10 3Z M19 2L20 5L23 6L20 7L19 10L18 7L15 6L18 5Z"),
    Profile(0xFF635975, 0xFFD2C3E0, "M16 7A4 4 0 1 1 8 7A4 4 0 1 1 16 7Z M4 21V19Q4 14 12 14Q20 14 20 19V21"),
    Library(0xFF735B43, 0xFFE6C49F, "M3 4H7V20H3Z M10 4H14V20H10Z M16 6L19 5L23 19L20 20Z"),
    Meal(0xFF955022, 0xFFF4BE96, "M5 3V8Q5 12 9 12Q13 12 13 8V3 M9 3V21 M19 21V3Q15 7 16 13H19"),
    Travel(0xFF83582E, 0xFFEBC69D, "M19 10Q19 14 12 21Q5 14 5 10A7 7 0 1 1 19 10Z M14 9A2 2 0 1 1 10 9A2 2 0 1 1 14 9Z"),
    Quick(0xFF84562C, 0xFFEAC093, "M5 16L16 5L20 9L9 20L4 21Z M14 7L18 11"),
    More(0xFF5A5C6B, 0xFFC8C7D4, "M3 3H10V10H3Z M14 3H21V10H14Z M3 14H10V21H3Z M14 14H21V21H14Z");

    val ink: Color @Composable get() {
        val color = Color(if (MaterialTheme.colorScheme.surface.luminance() < .4f) dark else light)
        return if (LocalLosnaPalette.current) color.grayTone() else color
    }
}

@Composable internal fun MarkIcon(mark: Mark, modifier: Modifier = Modifier, tint: Color = mark.ink) {
    val path = remember(mark) { PathParser().parsePathString(mark.path).toPath() }
    Canvas(modifier.size(24.dp)) {
        withTransform({ scale(size.width / 24f, size.height / 24f, androidx.compose.ui.geometry.Offset.Zero) }) {
            drawPath(path, tint, style = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable internal fun MarkTile(mark: Mark, size: Dp = 38.dp) {
    Box(Modifier.size(size).background(mark.ink.copy(alpha = .13f), RoundedCornerShape(size * .31f)),
        contentAlignment = Alignment.Center) { MarkIcon(mark, Modifier.size(size * .54f)) }
}

@Composable internal fun ShadowCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        val action = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
        Column(Modifier.fillMaxWidth().then(action).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable internal fun ShadowRow(mark: Mark, title: String, note: String = "", value: String = "", open: (() -> Unit)? = null) {
    val action = if (open != null) Modifier.clickable(onClick = open) else Modifier
    Row(Modifier.fillMaxWidth().then(action).heightIn(min = 48.dp).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MarkTile(mark)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (note.isNotBlank()) DataCaption(note)
        }
        if (value.isNotBlank()) Box(Modifier.weight(.8f), contentAlignment = Alignment.CenterEnd) {
            Text(value, color = mark.ink, textAlign = TextAlign.End, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
        if (open != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable internal fun AssistantActivityRow(title: String, subtitle: String, status: String = "", open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Mark.Assistant.ink.copy(alpha = .07f))
        .clickable(onClick = open).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (status.isNotBlank()) Text(status, color = when (status) {
                "已完成" -> Mark.Life.ink
                "等待继续", "已暂停" -> Mark.Meal.ink
                else -> Mark.Assistant.ink
            }, style = MaterialTheme.typography.labelMedium)
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = Mark.Assistant.ink)
    }
}

@Composable internal fun RecordAmount(label: String, value: String, mark: Mark) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value.toBigDecimalOrNull()?.moneyText() ?: value, color = mark.ink,
        style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"))
}

@Composable internal fun AskAssistantButton(modifier: Modifier = Modifier, label: String = "问助手",
    enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier, enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = Mark.Assistant.ink, contentColor = MaterialTheme.colorScheme.onTertiary)) {
        MarkIcon(Mark.Assistant, Modifier.size(19.dp), LocalContentColor.current)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

internal fun BigDecimal.moneyText(): String = NumberFormat.getNumberInstance(Locale.CHINA).apply {
    minimumFractionDigits = 2
    maximumFractionDigits = 2
}.format(this)

internal fun shortDay(raw: String?, today: LocalDate = LocalDate.now()): String? {
    val date = raw?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return raw
    val pattern = if (date.year == today.year) "M月d日" else "yyyy年M月d日"
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.CHINA))
}
