package com.shadow.app

import androidx.compose.material3.SheetState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.SheetValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShadowTabs(tabs: Map<String, String>, selected: String?, onSelect: (String) -> Unit,
    modifier: Modifier = Modifier) {
    if (tabs.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.titleSmall
    val haptics = LocalHapticFeedback.current
    val index = tabs.keys.indexOf(selected).coerceAtLeast(0)
    val measurer = rememberTextMeasurer()
    val labels: @Composable () -> Unit = {
        for ((key, label) in tabs) {
            Tab(selected = key == selected, onClick = {
                if (key != selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onSelect(key)
            },
                selectedContentColor = colors.primary, unselectedContentColor = colors.onSurfaceVariant) {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widest = with(LocalDensity.current) {
            tabs.values.maxOf { measurer.measure(AnnotatedString(it), style, maxLines = 1).size.width }.toDp()
        }
        if (maxWidth / tabs.size >= maxOf(48.dp, widest + 16.dp)) {
            PrimaryTabRow(index, containerColor = colors.background, contentColor = colors.primary, tabs = labels)
        } else {
            val scroll = rememberScrollState()
            Box {
                PrimaryScrollableTabRow(index, edgePadding = 4.dp, containerColor = colors.background,
                    contentColor = colors.primary, minTabWidth = 76.dp, scrollState = scroll, tabs = labels)
                ScrollEdges(scroll, width = 28.dp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShadowRefresh(
    refreshing: Boolean, refresh: () -> Unit, label: String, modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val request = { if (enabled && !refreshing) refresh() }
    val state = rememberPullToRefreshState()
    Box(modifier.pullToRefresh(isRefreshing = refreshing, state = state, enabled = enabled, onRefresh = request).semantics {
        if (enabled && !refreshing) customActions = listOf(CustomAccessibilityAction(label) { request(); true })
    }) {
        content()
        if (enabled || refreshing) PullToRefreshDefaults.Indicator(state = state, isRefreshing = refreshing,
            modifier = Modifier.align(Alignment.TopCenter))
    }
}

@Composable internal fun ShadowRefreshButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(Icons.Outlined.Refresh, contentDescription = label) }
}

@Composable internal fun ShadowChipRow(modifier: Modifier = Modifier,
    edgeColor: Color = MaterialTheme.colorScheme.background, content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
        ScrollEdges(scroll, edgeColor = edgeColor)
    }
}

@Composable internal fun BoxScope.ScrollEdges(scroll: ScrollState, width: androidx.compose.ui.unit.Dp = 16.dp,
    edgeColor: Color = MaterialTheme.colorScheme.background) {
    Box(Modifier.matchParentSize()) {
        val arrow = Modifier.size(width.coerceAtMost(20.dp)).background(edgeColor, CircleShape)
        if (scroll.canScrollBackward) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, null, arrow.align(Alignment.CenterStart),
                tint = MaterialTheme.colorScheme.primary)
        }
        if (scroll.canScrollForward) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, arrow.align(Alignment.CenterEnd),
                tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShadowTopAppBar(
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    val colors = MaterialTheme.colorScheme
    TopAppBar(title = title, navigationIcon = navigationIcon, actions = actions, windowInsets = windowInsets,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background,
            scrolledContainerColor = colors.surfaceContainer), scrollBehavior = scrollBehavior)
}

@Composable internal fun ShadowFilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, compact: Boolean = false, leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val choose = {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        onClick()
    }
    val selectedFill = if (shadowDark) colors.primaryContainer else colors.primary
    val selectedInk = if (shadowDark) colors.onPrimaryContainer else colors.onPrimary
    if (compact) {
        val active = selected && enabled
        val edge = if (active) selectedFill else colors.outlineVariant
        val fill = if (active) selectedFill else Color.Transparent
        val ink = if (active) selectedInk else colors.onSurface
        Surface(selected, choose, modifier = modifier, enabled = enabled, shape = CircleShape,
            color = fill, contentColor = if (enabled) ink else ink.copy(alpha = .38f), border = BorderStroke(1.dp, edge)) {
            Row(Modifier.heightIn(min = 32.dp).padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                leadingIcon?.invoke()
                label()
            }
        }
        return
    }
    FilterChip(selected, choose, label, modifier = modifier, enabled = enabled, leadingIcon = leadingIcon,
        shape = CircleShape,
        border = FilterChipDefaults.filterChipBorder(enabled, selected,
            borderColor = colors.outlineVariant, selectedBorderColor = selectedFill),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.Transparent, labelColor = colors.onSurface, selectedContainerColor = selectedFill,
            selectedLabelColor = selectedInk, selectedLeadingIconColor = selectedInk,
        ))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun rememberExpandedSheetState(canDismiss: Boolean = true): SheetState {
    val allowDismiss by rememberUpdatedState(canDismiss)
    return rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = { it != SheetValue.Hidden || allowDismiss },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShadowTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, readOnly: Boolean = false, label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null, isError: Boolean = false,
    password: Boolean = false, revealPassword: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, onKeyboardAction: (() -> Unit)? = null,
    singleLine: Boolean = false, minLines: Int = 1, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    imeAction: ImeAction = ImeAction.Unspecified,
) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = MaterialTheme.shapes.small
    val fill = if (isError) colors.errorContainer else colors.surface
    val edge by animateColorAsState(when {
        isError -> colors.error
        focused -> colors.primary
        else -> colors.outlineVariant
    }, tween(150), label = "输入框边缘")
    val semantics = if (isError) Modifier.semantics { error("输入内容有误") } else Modifier
    val action = when {
        imeAction != ImeAction.Unspecified -> imeAction
        keyboardOptions.imeAction != ImeAction.Unspecified -> keyboardOptions.imeAction
        singleLine -> ImeAction.Done
        else -> ImeAction.Default
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun finishEditing() { focus.clearFocus(); keyboard?.hide() }
    val handler = KeyboardActionHandler { defaultAction ->
        when {
            onKeyboardAction != null -> onKeyboardAction()
            action == ImeAction.Done -> finishEditing()
            action == ImeAction.Next -> if (!focus.moveFocus(FocusDirection.Next)) finishEditing()
            else -> defaultAction()
        }
    }
    val state = rememberBoundTextField(value, onValueChange)
    val limits = if (singleLine || password) TextFieldLineLimits.SingleLine
        else TextFieldLineLimits.MultiLine(minLines, maxLines)
    val fieldModifier = modifier.then(semantics)
        .defaultMinSize(minWidth = TextFieldDefaults.MinWidth, minHeight = TextFieldDefaults.MinHeight)
    val style = LocalTextStyle.current.copy(color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .38f))
    val cursor = SolidColor(if (isError) colors.error else colors.primary)
    val decoration = TextFieldDefaults.decorator(
        state = state, enabled = enabled, lineLimits = limits, outputTransformation = null,
        interactionSource = interactions, isError = isError, label = label?.let { content -> { content() } },
        placeholder = placeholder, trailingIcon = trailingIcon, supportingText = supportingText,
        container = {
            Box(Modifier.background(fill, shape)
                .border(if (focused) 1.5.dp else .7.dp, if (enabled) edge else edge.copy(alpha = .5f), shape))
        },
    )
    if (password) {
        BasicSecureTextField(
            state = state, modifier = fieldModifier, enabled = enabled, readOnly = readOnly,
            interactionSource = interactions, textStyle = style, cursorBrush = cursor,
            keyboardOptions = keyboardOptions.copy(imeAction = action, keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            onKeyboardAction = handler, decorator = decoration,
            textObfuscationMode = if (revealPassword) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        )
    } else {
        BasicTextField(
            state = state, modifier = fieldModifier, enabled = enabled, readOnly = readOnly,
            interactionSource = interactions, textStyle = style, cursorBrush = cursor,
            keyboardOptions = keyboardOptions.copy(imeAction = action), onKeyboardAction = handler,
            lineLimits = limits, decorator = decoration,
        )
    }
}

private class PageFrames(private val first: GraphicsLayer, private val second: GraphicsLayer, page: Any) {
    private var currentPage = page
    var current = first
        private set
    var outgoing: GraphicsLayer? = null
        private set
    var captured = false

    fun show(page: Any) {
        if (currentPage == page) return
        outgoing = current.takeIf { captured }
        current = if (current === first) second else first
        current.alpha = 1f
        current.translationX = 0f
        currentPage = page
        captured = false
    }

    fun owns(page: Any, layer: GraphicsLayer): Boolean = page == currentPage && layer === current

    fun releaseOutgoing(scope: DrawScope) {
        // Replace the display list so an inactive layer no longer retains draw resources.
        outgoing?.record(scope, scope.layoutDirection, IntSize(1, 1)) {}
        outgoing = null
    }
}

@Composable internal fun ShadowPageTransition(
    page: Any, direction: Int?, modifier: Modifier = Modifier, frameScope: Any? = null,
    content: @Composable () -> Unit,
) {
    val initialDirection = remember(page) { direction }
    val progress = remember(page) { Animatable(if (initialDirection == null) 1f else 0f) }
    val layoutSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val sign = (initialDirection ?: 0) * layoutSign
    val background = MaterialTheme.colorScheme.background
    val frames = key(frameScope) {
        val first = rememberGraphicsLayer()
        val second = rememberGraphicsLayer()
        remember { PageFrames(first, second, page) }
    }
    LaunchedEffect(progress) {
        if (progress.value < 1f) progress.animateTo(1f, tween(if (initialDirection == 0) 180 else 220))
    }
    Box(modifier.clipToBounds().drawWithContent {
        if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            frames.show(page)
            val previous = frames.outgoing
            val fraction = progress.value
            if (previous != null && fraction < 1f) {
                previous.alpha = if (sign == 0) 1f else 1f - fraction
                previous.translationX = -size.width * sign * fraction / 6f
                drawLayer(previous)
            } else if (previous != null) frames.releaseOutgoing(this)
        }
        drawContent()
    }) {
        // Only the active page keeps its composition, input handlers and lifecycle effects.
        key(page) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                alpha = progress.value
                translationX = size.width * sign * (1f - progress.value) / 6f
            }.drawWithContent {
                if (drawContext.canvas.nativeCanvas.isHardwareAccelerated && size.width > 0f && size.height > 0f) {
                    frames.show(page)
                    val layer = frames.current
                    layer.record {
                        if (frames.owns(page, layer)) {
                            drawRect(background)
                            this@drawWithContent.drawContent()
                        }
                    }
                    frames.captured = true
                    drawLayer(layer)
                } else drawContent()
            }) { content() }
        }
    }
}

@Composable internal fun ShadowCheckRow(label: String, checked: Boolean, change: (Boolean) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).heightIn(min = 48.dp)
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change)
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun ShadowSwitchRow(label: String, checked: Boolean, change: (Boolean) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).heightIn(min = 48.dp)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(1f), color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun InlineConfirmation(
    label: String, confirmLabel: String, enabled: Boolean = true, run: () -> Unit,
) {
    var confirming by remember(enabled) { mutableStateOf(false) }
    if (!confirming) TextButton(onClick = { confirming = true }, enabled = enabled) {
        Text(label, color = if (enabled) MaterialTheme.colorScheme.error else LocalContentColor.current)
    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { confirming = false }) { Text("取消") }
        TextButton(onClick = { confirming = false; run() }, enabled = enabled) {
            Text(confirmLabel, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable internal fun rememberDraftBack(dirty: Boolean, busy: Boolean = false, leave: () -> Unit): () -> Unit {
    var confirm by remember(dirty) { mutableStateOf(false) }
    if (confirm && dirty) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("放弃未保存的更改？") },
        confirmButton = {
            TextButton(onClick = { confirm = false; leave() }, enabled = !busy) {
                Text("放弃更改", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("继续编辑") } },
    )
    return {
        if (!busy) {
            if (dirty) confirm = true else leave()
        }
    }
}
