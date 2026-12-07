package com.shadow.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shadow.app.life.DataCaption
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class DomainTone(val lightInk: Long, val lightWash: Long, val darkInk: Long, val darkWash: Long) {
    Neutral(0xFF504B43, 0xFFEEECE7, 0xFFCFC9BE, 0xFF262523),
    Money(0xFF92622A, 0xFFF5ECDD, 0xFFD8B07A, 0xFF2E2619),
    Health(0xFF3A745D, 0xFFE3F0E9, 0xFF8CC3A8, 0xFF1C2B24),
    Investment(0xFF3F5C8C, 0xFFE5EBF4, 0xFF9DB4DA, 0xFF1D2433),
    Meal(0xFF9C563A, 0xFFF6E6DE, 0xFFDE9E80, 0xFF2F211B),
    Assistant(0xFF6A5B9A, 0xFFECE8F4, 0xFFB6A9DE, 0xFF26223A);

    fun ink(dark: Boolean) = Color(if (dark) darkInk else lightInk)
    fun wash(dark: Boolean) = Color(if (dark) darkWash else lightWash)
}

internal val warningInk: Color
    @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() < .4f) Color(0xFFE3B262) else Color(0xFF875817)

@Composable internal fun shadowCardBorder(): BorderStroke = BorderStroke(.5.dp,
    if (MaterialTheme.colorScheme.surface.luminance() < .4f) Color.White.copy(alpha = .07f) else Color(0xFFEAE6DD))

internal enum class Mark(private val tone: DomainTone, val path: String) {
    Overview(DomainTone.Neutral, "M3 4H10V13H3Z M14 4H21V9H14Z M3 17H10V21H3Z M14 13H21V21H14Z"),
    Life(DomainTone.Neutral, "M4 18Q1 6 19 3Q22 17 11 19Q7 20 4 18 M3 21L15 9"),
    Health(DomainTone.Health, "M2 12H7L10 5L14 19L17 12H22"),
    Scale(DomainTone.Health, "M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3Z M7 8Q12 3 17 8L14 12H10Z M12 10L14 7"),
    Money(DomainTone.Money, "M20 8H4V6L17 3V8 M4 8Q3 8 3 10V18Q3 20 5 20H21V8Z M21 12H16V16H21"),
    Exchange(DomainTone.Money, "M3 7H20L16 3 M20 7L16 11 M21 17H4L8 13 M4 17L8 21"),
    Investment(DomainTone.Investment, "M3 4V20H21 M6 14L11 9L15 12L21 5 M17 5H21V9"),
    Assistant(DomainTone.Assistant, "M10 3Q11 10 17 12Q11 13 10 21Q9 14 3 12Q9 10 10 3Z M19 2L20 5L23 6L20 7L19 10L18 7L15 6L18 5Z"),
    Microphone(DomainTone.Assistant, "M9 5A3 3 0 0 1 15 5V11A3 3 0 0 1 9 11Z M6 11A6 6 0 0 0 18 11 M12 17V21 M9 21H15"),
    Profile(DomainTone.Neutral, "M16 7A4 4 0 1 1 8 7A4 4 0 1 1 16 7Z M4 21V19Q4 14 12 14Q20 14 20 19V21"),
    Accessibility(DomainTone.Neutral, "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z M12 7H12.1 M7.5 10L12 11L16.5 10 M12 11V13.5L9.5 17 M12 13.5L14.5 17"),
    Library(DomainTone.Neutral, "M3 4H7V20H3Z M10 4H14V20H10Z M16 6L19 5L23 19L20 20Z"),
    Document(DomainTone.Neutral, "M6 3H14L19 8V21H5V4Q5 3 6 3Z M14 3V8H19 M8 12H16 M8 16H16"),
    Photo(DomainTone.Neutral, "M5 4H19Q21 4 21 6V18Q21 20 19 20H5Q3 20 3 18V6Q3 4 5 4Z M3 17L9 11L13 15L16 12L21 17 M17 8H17.1"),
    Meal(DomainTone.Meal, "M5 3V8Q5 12 9 12Q13 12 13 8V3 M9 3V21 M19 21V3Q15 7 16 13H19"),
    Travel(DomainTone.Investment, "M19 10Q19 14 12 21Q5 14 5 10A7 7 0 1 1 19 10Z M14 9A2 2 0 1 1 10 9A2 2 0 1 1 14 9Z"),
    Quick(DomainTone.Neutral, "M5 16L16 5L20 9L9 20L4 21Z M14 7L18 11"),
    More(DomainTone.Neutral, "M3 3H10V10H3Z M14 3H21V10H14Z M3 14H10V21H3Z M14 14H21V21H14Z"),
    Clock(DomainTone.Neutral, "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z M12 7V12L15 14"),
    Archive(DomainTone.Neutral, "M3 4H21V8H3Z M5 8V20H19V8 M10 12H14"),
    Calendar(DomainTone.Neutral, "M5 4H19Q21 4 21 6V19Q21 21 19 21H5Q3 21 3 19V6Q3 4 5 4Z M7.5 2V6 M16.5 2V6 M3 9H21 M8 14H16"),
    List(DomainTone.Neutral, "M8 5H21 M8 12H21 M8 19H21 M3 5H3.4 M3 12H3.4 M3 19H3.4"),
    Settings(DomainTone.Neutral, "M10 3H14L14.7 5.6L16.3 6.6L19 5.9L21 9.4L19.1 11.3V12.7L21 14.6L19 18.1L16.3 17.4L14.7 18.4L14 21H10L9.3 18.4L7.7 17.4L5 18.1L3 14.6L4.9 12.7V11.3L3 9.4L5 5.9L7.7 6.6L9.3 5.6Z M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12Z");

    fun inkFor(dark: Boolean): Color = tone.ink(dark)
    fun washFor(dark: Boolean): Color = tone.wash(dark)
    val ink: Color @Composable get() = inkFor(MaterialTheme.colorScheme.surface.luminance() < .4f)
    val wash: Color @Composable get() = washFor(MaterialTheme.colorScheme.surface.luminance() < .4f)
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
    Box(Modifier.size(size).background(mark.wash, RoundedCornerShape(size * .31f)),
        contentAlignment = Alignment.Center) { MarkIcon(mark, Modifier.size(size * .54f)) }
}

@Composable internal fun BusyMark(mark: Mark, size: Dp) {
    Box(Modifier.size(size).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = if (size < 24.dp) 1.5.dp else 2.dp,
            color = mark.ink, trackColor = mark.wash)
        MarkIcon(mark, Modifier.size(size * .56f))
    }
}

internal fun Modifier.shadowExpansion() = animateContentSize(
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow))

@Composable internal fun ShadowCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, padding: Dp = 20.dp,
    color: Color = MaterialTheme.colorScheme.surface, onClickLabel: String? = null, highlight: Mark? = null,
    content: @Composable ColumnScope.() -> Unit) {
    val source = if (onClick != null) remember { MutableInteractionSource() } else null
    val feedback = if (source != null) {
        val pressed by source.collectIsPressedAsState()
        val scale by animateFloatAsState(if (pressed) .98f else 1f, tween(150), label = "卡片按压")
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
    } else Modifier
    Surface(modifier.fillMaxWidth().then(feedback), shape = MaterialTheme.shapes.extraLarge, color = color,
        border = shadowCardBorder()) {
        val action = if (onClick != null) Modifier.clickable(interactionSource = source, indication = LocalIndication.current,
            role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier
        val panel = if (highlight != null) Modifier.background(shadowCardHighlight(highlight)) else Modifier
        Column(Modifier.fillMaxWidth().then(panel).then(action).padding(padding),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable internal fun shadowCardHighlight(mark: Mark): Brush {
    val ink = mark.ink
    val opacity = if (MaterialTheme.colorScheme.surface.luminance() < .4f) .06f else .07f
    return Brush.verticalGradient(0f to ink.copy(alpha = opacity), .8f to ink.copy(alpha = 0f))
}

@Composable internal fun amountWithFraction(value: String): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    val dot = value.lastIndexOf('.')
    return buildAnnotatedString {
        if (dot > 0 && dot < value.lastIndex && value.substring(dot + 1).all(Char::isDigit)) {
            append(value.substring(0, dot))
            withStyle(SpanStyle(fontSize = 0.64.em, color = colors.onSurfaceVariant)) { append(value.substring(dot)) }
        } else append(value)
    }
}

@Composable internal fun ShadowSplitRow(
    leading: @Composable ColumnScope.() -> Unit,
    trailing: (@Composable ColumnScope.() -> Unit)?,
) {
    if (trailing == null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp), content = leading)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 236.dp && LocalDensity.current.fontScale <= 1.55f) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1.2f), verticalArrangement = Arrangement.spacedBy(4.dp), content = leading)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp), content = trailing)
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            leading()
            trailing()
        }
    }
}

@Composable internal fun ShadowRow(mark: Mark, title: String, note: String = "", value: String = "", status: String? = null,
    titleMaxLines: Int = 1, statusActive: Boolean = true, disclose: Boolean = true,
    expanded: Boolean? = null, leading: (@Composable () -> Unit)? = null, open: (() -> Unit)? = null) {
    val action = if (open != null) Modifier.clip(MaterialTheme.shapes.medium)
        .clickable(role = Role.Button, onClick = open) else Modifier
    Row(Modifier.fillMaxWidth().then(action).heightIn(min = 48.dp).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (leading == null) MarkTile(mark) else leading()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis)
            if (note.isNotBlank()) DataCaption(note)
        }
        if (status != null) Surface(shape = CircleShape,
            color = if (statusActive) mark.wash else MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = if (statusActive) mark.ink else MaterialTheme.colorScheme.onSurfaceVariant) {
            Text(status, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else if (value.isNotBlank()) {
            Text(value, Modifier.widthIn(max = 140.dp), color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.End,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
        if (open != null && disclose) {
            if (expanded == null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
            else {
                val angle by androidx.compose.animation.core.animateFloatAsState(if (expanded) 180f else 0f, label = "展开箭头")
                Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(18.dp).graphicsLayer { rotationZ = angle }, tint = MaterialTheme.colorScheme.outline)
            }
        }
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
    var focused by remember { mutableStateOf(false) }
    val borderColor by androidx.compose.animation.animateColorAsState(if (focused) colors.primary else Color.Transparent, label = "搜索框描边")
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        if (!submitEnabled) return
        onSubmit?.invoke()
        keyboard?.hide()
    }
    BasicTextField(value, change, modifier.fillMaxWidth().focusRequester(requester).onFocusChanged { focused = it.isFocused }
        .semantics { contentDescription = placeholder }, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }), decorationBox = { field ->
            Row(Modifier.fillMaxWidth().background(colors.surfaceContainerHigh, CircleShape)
                .border(1.dp, borderColor, CircleShape).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (onSubmit != null) IconButton(onClick = ::submit, enabled = submitEnabled) { Icon(Icons.Outlined.Search, "搜索") }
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

internal fun yuanText(value: String): String =
    if (value.startsWith('-')) "-¥" + value.drop(1) else "¥$value"

internal fun recordAmountText(value: String, currency: String?): String {
    val raw = value.trim()
    val suffix = raw.substringAfterLast(' ', "")
    val amount = if (suffix.isEmpty()) raw else raw.substringBeforeLast(' ')
    if (amount.any { it !in "0123456789+-." }) return value
    val number = amount.toBigDecimalOrNull() ?: return value
    val unit = suffix.ifEmpty { currency.orEmpty() }
    val text = number.investmentText()
    return when (unit.uppercase(Locale.ROOT)) {
        "CNY", "RMB", "人民币", "元" -> yuanText(text)
        "" -> text
        else -> "$text $unit"
    }
}

@Composable internal fun RecordAmount(label: String, value: String, mark: Mark, currency: String? = null) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = mark.ink)
    Text(recordAmountText(value, currency), color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.displaySmall)
}

@Composable internal fun AskAssistantButton(modifier: Modifier = Modifier, label: String = "问助手",
    enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(16.dp), enabled = enabled) {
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
    minimumFractionDigits = 0
    maximumFractionDigits = 2
}.format(this)

internal fun shortDay(raw: String?, today: LocalDate = LocalDate.now()): String? {
    val date = raw?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return raw
    val pattern = if (date.year == today.year) "M月d日" else "yyyy年M月d日"
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.CHINA))
}
