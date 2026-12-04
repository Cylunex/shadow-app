package com.shadow.app

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun AssistantAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    primary: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    FilledTonalButton(
        onClick = onClick, enabled = enabled, modifier = modifier,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = when { destructive -> colors.errorContainer; primary -> colors.primary; else -> colors.surfaceContainerHigh },
            contentColor = when { destructive -> colors.onErrorContainer; primary -> colors.onPrimary; else -> colors.onSurface },
        ),
    ) { Text(label) }
}
