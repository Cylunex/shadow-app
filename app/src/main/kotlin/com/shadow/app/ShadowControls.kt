package com.shadow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.VisualTransformation

@Composable internal fun ShadowFilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    FilterChip(selected, onClick, label, modifier = modifier, enabled = enabled, leadingIcon = leadingIcon,
        shape = CircleShape, border = null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = colors.surfaceContainerHigh, labelColor = colors.onSurfaceVariant,
            selectedContainerColor = colors.primary, selectedLabelColor = colors.onPrimary,
            selectedLeadingIconColor = colors.onPrimary,
        ))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShadowTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, readOnly: Boolean = false, label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null, isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false, minLines: Int = 1, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = MaterialTheme.shapes.small
    val fill = if (isError) colors.errorContainer else colors.surfaceContainerLow
    val edge = when {
        isError -> colors.error
        focused -> colors.primary
        else -> colors.outlineVariant
    }
    val semantics = if (isError) Modifier.semantics { error("输入内容有误") } else Modifier
    BasicTextField(value, onValueChange, modifier = modifier.then(semantics)
        .defaultMinSize(minWidth = TextFieldDefaults.MinWidth, minHeight = TextFieldDefaults.MinHeight),
        enabled = enabled, readOnly = readOnly, interactionSource = interactions,
        textStyle = LocalTextStyle.current.copy(color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .38f)),
        cursorBrush = SolidColor(if (isError) colors.error else colors.primary),
        visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        singleLine = singleLine, minLines = minLines, maxLines = maxLines,
        decorationBox = { field ->
            TextFieldDefaults.DecorationBox(value = value, innerTextField = field, enabled = enabled, singleLine = singleLine,
                visualTransformation = visualTransformation, interactionSource = interactions, isError = isError,
                label = label, placeholder = placeholder, trailingIcon = trailingIcon, supportingText = supportingText,
                container = {
                    Box(Modifier.background(fill, shape)
                        .border(if (focused) 1.5.dp else .7.dp, if (enabled) edge else edge.copy(alpha = .5f), shape))
                })
        })
}
