package com.shadow.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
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
    Overview(0xFF44484A, 0xFFCCCCCC, "M3 4H10V13H3Z M14 4H21V9H14Z M3 17H10V21H3Z M14 13H21V21H14Z"),
    Life(0xFF65577F, 0xFFD1C2E9, "M4 18Q1 6 19 3Q22 17 11 19Q7 20 4 18 M3 21L15 9"),
    Health(0xFF366C4B, 0xFFAFDEAB, "M2 12H7L10 5L14 19L17 12H22"),
    Scale(0xFF546474, 0xFFB8C9D7, "M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3Z M7 8Q12 3 17 8L14 12H10Z M12 10L14 7"),
    Money(0xFF385E86, 0xFFAFCBE7, "M20 8H4V6L17 3V8 M4 8Q3 8 3 10V18Q3 20 5 20H21V8Z M21 12H16V16H21"),
    Investment(0xFF1B6196, 0xFFA3D3FC, "M3 4V20H21 M6 14L11 9L15 12L21 5 M17 5H21V9"),
    Assistant(0xFF333333, 0xFFE5E5E5, "M10 3Q11 10 17 12Q11 13 10 21Q9 14 3 12Q9 10 10 3Z M19 2L20 5L23 6L20 7L19 10L18 7L15 6L18 5Z"),
    Profile(0xFF56595C, 0xFFCECECE, "M16 7A4 4 0 1 1 8 7A4 4 0 1 1 16 7Z M4 21V19Q4 14 12 14Q20 14 20 19V21"),
    Library(0xFF735B43, 0xFFE6C49F, "M3 4H7V20H3Z M10 4H14V20H10Z M16 6L19 5L23 19L20 20Z"),
    Meal(0xFF955022, 0xFFF4BE96, "M5 3V8Q5 12 9 12Q13 12 13 8V3 M9 3V21 M19 21V3Q15 7 16 13H19"),
    Travel(0xFF83582E, 0xFFEBC69D, "M19 10Q19 14 12 21Q5 14 5 10A7 7 0 1 1 19 10Z M14 9A2 2 0 1 1 10 9A2 2 0 1 1 14 9Z"),
    Quick(0xFF84562C, 0xFFEAC093, "M5 16L16 5L20 9L9 20L4 21Z M14 7L18 11"),
    More(0xFF5A5C6B, 0xFFC8C7D4, "M3 3H10V10H3Z M14 3H21V10H14Z M3 14H10V21H3Z M14 14H21V21H14Z");

    val domainColor: Color @Composable get() = Color(if (MaterialTheme.colorScheme.surface.luminance() < .4f) dark else light)

    val ink: Color @Composable get() {
        val color = domainColor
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

@Composable internal fun ShadowCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, padding: Dp = 20.dp, color: Color = MaterialTheme.colorScheme.surface, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = color,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        val action = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
        Column(Modifier.fillMaxWidth().then(action).padding(padding), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable internal fun ShadowRow(mark: Mark, title: String, note: String = "", value: String = "", status: String? = null, titleMaxLines: Int = 1, open: (() -> Unit)? = null) {
    val action = if (open != null) Modifier.clickable(onClick = open) else Modifier
    Row(Modifier.fillMaxWidth().then(action).heightIn(min = 48.dp).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MarkTile(mark)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis)
            if (note.isNotBlank()) DataCaption(note)
        }
        if (status != null) Surface(shape = CircleShape, color = mark.ink.copy(alpha = .10f), contentColor = mark.ink) {
            Text(status, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
        } else if (value.isNotBlank()) {
            Text(value, Modifier.widthIn(max = 140.dp), color = mark.ink, textAlign = TextAlign.End,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
        if (open != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable internal fun ShadowRowDivider() {
    HorizontalDivider(Modifier.padding(start = 48.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable internal fun ShadowSearchBar(
    value: String, change: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
    autofocus: Boolean = false, submitEnabled: Boolean = true, onSubmit: (() -> Unit)? = null, onClear: () -> Unit = { change("") },
) {
    val colors = MaterialTheme.colorScheme
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        if (!submitEnabled) return
        onSubmit?.invoke()
        keyboard?.hide()
    }
    BasicTextField(value, change, modifier.fillMaxWidth().focusRequester(requester)
        .semantics { contentDescription = placeholder }, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.onSurface), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }), decorationBox = { field ->
            Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow, CircleShape).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (onSubmit != null) IconButton(onClick = ::submit, enabled = submitEnabled) { Icon(Icons.Outlined.Search, "搜索", tint = colors.onSurfaceVariant) }
                else Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Search, null, tint = colors.onSurfaceVariant) }
                Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
                if (value.isNotEmpty()) IconButton(onClick = onClear) { Icon(Icons.Outlined.Close, "清除搜索", tint = colors.onSurfaceVariant) }
                else Spacer(Modifier.width(16.dp))
            }
        })
    LaunchedEffect(autofocus) {
        if (autofocus) {
            requester.requestFocus()
            keyboard?.show()
        }
    }
}

@Composable internal fun AssistantActivityRow(title: String, subtitle: String, status: String = "", open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = .55f)).clickable(onClick = open)
        .heightIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = listOf(status, subtitle).filter(String::isNotBlank).joinToString(" · ")
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun recordAmountText(value: String, currency: String?): String {
    val raw = value.trim()
    val suffix = raw.substringAfterLast(' ', "")
    val amount = if (suffix.isEmpty()) raw else raw.substringBeforeLast(' ')
    if (amount.any { it !in "0123456789+-." }) return value
    val number = amount.toBigDecimalOrNull() ?: return value
    val unit = suffix.ifEmpty { currency.orEmpty() }
    val precision = number.scale().coerceAtLeast(2)
    val text = NumberFormat.getNumberInstance(Locale.CHINA).apply {
        minimumFractionDigits = precision
        maximumFractionDigits = precision
    }.format(number)
    return when (unit.uppercase(Locale.ROOT)) {
        "CNY", "RMB", "人民币", "元" -> "¥$text"
        "" -> text
        else -> "$text $unit"
    }
}

@Composable internal fun RecordAmount(label: String, value: String, mark: Mark, currency: String? = null) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(recordAmountText(value, currency), color = mark.ink,
        style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"))
}

@Composable internal fun AskAssistantButton(modifier: Modifier = Modifier, label: String = "问助手",
    enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(16.dp), enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = Mark.Assistant.ink, contentColor = MaterialTheme.colorScheme.onTertiary)) {
        MarkIcon(Mark.Assistant, Modifier.size(19.dp), LocalContentColor.current)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

@Composable internal fun AskAssistantBar(label: String = "问助手", enabled: Boolean = true, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            AskAssistantButton(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), label, enabled, onClick)
        }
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
