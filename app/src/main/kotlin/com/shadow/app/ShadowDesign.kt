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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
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

@Composable internal fun shadowCardBorder(): BorderStroke =
    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

internal enum class Mark(private val tone: ShadowTone, val path: String) {
    Overview(ShadowTone.Neutral, "M3 4H10V13H3Z M14 4H21V9H14Z M3 17H10V21H3Z M14 13H21V21H14Z"),
    Life(ShadowTone.Green, "M4 18Q1 6 19 3Q22 17 11 19Q7 20 4 18 M3 21L15 9"),
    Health(ShadowTone.Green, "M2 12H7L10 5L14 19L17 12H22"),
    Sleep(ShadowTone.Purple, "M20.6 14.7A9.2 9.2 0 0 1 9.3 3.4A9.1 9.1 0 1 0 20.6 14.7Z M17 3V9 M14 6H20"),
    Workout(ShadowTone.Orange, "M3 8V16 M6 5V19 M6 12H18 M18 5V19 M21 8V16"),
    Sync(ShadowTone.Blue, "M4 10A8 8 0 0 1 18 7L20 9 M20 4V9H15 M20 14A8 8 0 0 1 6 17L4 15 M4 20V15H9"),
    Upload(ShadowTone.Blue, "M12 3V15 M7 8L12 3L17 8 M4 14V19Q4 21 6 21H18Q20 21 20 19V14"),
    Tag(ShadowTone.Pink, "M3 4L12 3L21 12L12 21L3 12Z M9 8A1 1 0 1 0 7 8A1 1 0 1 0 9 8"),
    Pin(ShadowTone.Gold, "M12 2L15 8.5L22 9.5L17 14.5L18 21.5L12 18L6 21.5L7 14.5L2 9.5L9 8.5Z"),
    Map(ShadowTone.Green, "M3 6L9 3L15 6L21 3V18L15 21L9 18L3 21Z M9 3V18 M15 6V21"),
    Trip(ShadowTone.Orange, "M4 7H20Q22 7 22 9V18Q22 20 20 20H4Q2 20 2 18V9Q2 7 4 7Z M9 7V4H15V7 M7 7V20 M17 7V20"),
    Parcel(ShadowTone.Orange, "M3 7L12 2L21 7V17L12 22L3 17Z M3 7L12 12L21 7 M12 12V22 M7.5 4.5L16.5 9.5"),
    Find(ShadowTone.Blue, "M18 10.5A7.5 7.5 0 1 1 3 10.5A7.5 7.5 0 1 1 18 10.5 M16 16L21 21"),
    Inbox(ShadowTone.Green, "M2 14L6 4H18L22 14V20H2Z M2 14H8L10 17H14L16 14H22"),
    Cart(ShadowTone.Gold, "M2 4H5L8 16H19L22 7H6 M10 20A1 1 0 1 0 8 20A1 1 0 1 0 10 20 M19 20A1 1 0 1 0 17 20A1 1 0 1 0 19 20"),
    CheckList(ShadowTone.Blue, "M4 6L6 8L9 4 M4 16L6 18L9 14 M13 6H21 M13 16H21"),
    Book(ShadowTone.Purple, "M5 5Q5 3 8 3H20V21H8Q5 21 5 18Z M5 18Q5 15 8 15H20 M10 7H16 M10 10H14"),
    Stack(ShadowTone.Cyan, "M12 3L22 8L12 13L2 8Z M2 12L12 17L22 12 M2 16L12 21L22 16"),
    Scale(ShadowTone.Green, "M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3Z M7 8Q12 3 17 8L14 12H10Z M12 10L14 7"),
    Money(ShadowTone.Gold, "M20 8H4V6L17 3V8 M4 8Q3 8 3 10V18Q3 20 5 20H21V8Z M21 12H16V16H21"),
    Exchange(ShadowTone.Gold, "M3 7H20L16 3 M20 7L16 11 M21 17H4L8 13 M4 17L8 21"),
    Investment(ShadowTone.Blue, "M3 4V20H21 M6 14L11 9L15 12L21 5 M17 5H21V9"),
    Assistant(ShadowTone.Purple, "M10 3Q11 10 17 12Q11 13 10 21Q9 14 3 12Q9 10 10 3Z M19 2L20 5L23 6L20 7L19 10L18 7L15 6L18 5Z"),
    Microphone(ShadowTone.Pink, "M9 5A3 3 0 0 1 15 5V11A3 3 0 0 1 9 11Z M6 11A6 6 0 0 0 18 11 M12 17V21 M9 21H15"),
    Profile(ShadowTone.Neutral, "M16 7A4 4 0 1 1 8 7A4 4 0 1 1 16 7Z M4 21V19Q4 14 12 14Q20 14 20 19V21"),
    Accessibility(ShadowTone.Neutral, "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z M12 7H12.1 M7.5 10L12 11L16.5 10 M12 11V13.5L9.5 17 M12 13.5L14.5 17"),
    Library(ShadowTone.Purple, "M3 4H7V20H3Z M10 4H14V20H10Z M16 6L19 5L23 19L20 20Z"),
    Document(ShadowTone.Neutral, "M6 3H14L19 8V21H5V4Q5 3 6 3Z M14 3V8H19 M8 12H16 M8 16H16"),
    Photo(ShadowTone.Pink, "M5 4H19Q21 4 21 6V18Q21 20 19 20H5Q3 20 3 18V6Q3 4 5 4Z M3 17L9 11L13 15L16 12L21 17 M17 8H17.1"),
    Meal(ShadowTone.Orange, "M5 3V8Q5 12 9 12Q13 12 13 8V3 M9 3V21 M19 21V3Q15 7 16 13H19"),
    Travel(ShadowTone.Cyan, "M19 10Q19 14 12 21Q5 14 5 10A7 7 0 1 1 19 10Z M14 9A2 2 0 1 1 10 9A2 2 0 1 1 14 9Z"),
    Quick(ShadowTone.Blue, "M5 16L16 5L20 9L9 20L4 21Z M14 7L18 11"),
    More(ShadowTone.Neutral, "M3 3H10V10H3Z M14 3H21V10H14Z M3 14H10V21H3Z M14 14H21V21H14Z"),
    Clock(ShadowTone.Neutral, "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z M12 7V12L15 14"),
    Archive(ShadowTone.Neutral, "M3 4H21V8H3Z M5 8V20H19V8 M10 12H14"),
    Calendar(ShadowTone.Pink, "M5 4H19Q21 4 21 6V19Q21 21 19 21H5Q3 21 3 19V6Q3 4 5 4Z M7.5 2V6 M16.5 2V6 M3 9H21 M8 14H16"),
    List(ShadowTone.Neutral, "M8 5H21 M8 12H21 M8 19H21 M3 5H3.4 M3 12H3.4 M3 19H3.4"),
    Settings(ShadowTone.Neutral, "M10 3H14L14.7 5.6L16.3 6.6L19 5.9L21 9.4L19.1 11.3V12.7L21 14.6L19 18.1L16.3 17.4L14.7 18.4L14 21H10L9.3 18.4L7.7 17.4L5 18.1L3 14.6L4.9 12.7V11.3L3 9.4L5 5.9L7.7 6.6L9.3 5.6Z M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12Z");

    fun inkFor(dark: Boolean): Color = tone.inkFor(dark)
    fun washFor(dark: Boolean): Color = if (dark) ShadowTone.Neutral.darkContainer else Color(0xFFEBEBEB)
    val tileColor: Color @Composable get() = if (shadowDark) tone.darkContainer else accent
    val tileInk: Color @Composable get() = if (shadowDark) ink else onAccent
    val ink: Color @Composable get() = tone.ink
    val accent: Color @Composable get() = tone.accent
    val onAccent: Color @Composable get() = tone.onAccent
    val wash: Color @Composable get() = washFor(shadowDark)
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
    val tile = if (shadowDark) Modifier.background(mark.tileColor, RoundedCornerShape(size * .34f))
        else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
    Box(Modifier.size(size).then(tile), contentAlignment = Alignment.Center) { MarkIcon(mark, Modifier.size(size * .55f)) }
}

@Composable internal fun ShadowGoalBar(progress: Float, color: Color, modifier: Modifier = Modifier,
    track: Color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().height(5.dp), color = color,
        trackColor = track, gapSize = 0.dp, drawStopIndicator = {})
}

@Composable internal fun RowScope.ShadowNavigationItem(
    selected: Boolean, title: String, mark: Mark, accent: Color, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val indicator = if (shadowDark) accent.copy(alpha = .14f).compositeOver(colors.surface) else colors.primaryContainer
    NavigationBarItem(selected = selected, onClick = onClick,
        colors = NavigationBarItemDefaults.colors(indicatorColor = indicator,
            selectedIconColor = accent, selectedTextColor = accent, unselectedIconColor = colors.onSurfaceVariant,
            unselectedTextColor = colors.onSurfaceVariant),
        icon = { MarkIcon(mark, Modifier.size(23.dp), LocalContentColor.current) },
        label = { Text(title, fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold else null) })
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
    val dark = shadowDark
    val panel = if (dark && color == MaterialTheme.colorScheme.surface && highlight != null) darkRaised else color
    val edge = when {
        highlight != null -> BorderStroke(1.dp, if (dark) highlight.ink.copy(alpha = .28f) else highlight.accent)
        dark -> null
        else -> shadowCardBorder()
    }
    Surface(modifier.fillMaxWidth().then(feedback), shape = MaterialTheme.shapes.extraLarge, color = panel,
        border = edge) {
        val action = if (onClick != null) Modifier.clickable(interactionSource = source, indication = LocalIndication.current,
            role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier
        Column(Modifier.fillMaxWidth().then(action).padding(padding),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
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
            color = if (statusActive) mark.tileColor else MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = if (statusActive) mark.tileInk else MaterialTheme.colorScheme.onSurfaceVariant) {
            Text(status, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else if (value.isNotBlank()) {
            Text(value, Modifier.widthIn(max = 140.dp), color = mark.ink, textAlign = TextAlign.End,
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
    val borderColor by androidx.compose.animation.animateColorAsState(if (focused) colors.primary else colors.outlineVariant, label = "搜索框描边")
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
            Row(Modifier.fillMaxWidth().background(colors.surface, CircleShape)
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
    Text(recordAmountText(value, currency), color = mark.ink,
        style = MaterialTheme.typography.displaySmall)
}

@Composable internal fun AskAssistantButton(modifier: Modifier = Modifier, label: String = "问助手",
    enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(16.dp), enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = Mark.Assistant.accent, contentColor = Mark.Assistant.onAccent)) {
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
