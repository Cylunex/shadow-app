package com.shadow.app

import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow

/** The owner controls validation and persistence. Do not save a second copy of secrets in a Bundle. */
@Composable
internal fun rememberBoundTextField(value: String, onValueChange: (String) -> Unit): TextFieldState {
    val field = remember { TextFieldState(value) }
    val change by rememberUpdatedState(onValueChange)
    var submitted by remember { mutableStateOf(value) }

    fun submit(input: String) {
        if (input == submitted) return
        submitted = input
        change(input)
    }
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { submit(it) }
    }
    // An activity can save state before the collector receives the last IME edit.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { submit(field.text.toString()) }

    // Only replace the buffer for an external edit or when the owner rejected/normalized input.
    // Rewriting accepted keystrokes would discard the cursor and the current IME composition.
    if (submitted != value) {
        SideEffect {
            if (!value.contentEquals(field.text)) field.setTextAndPlaceCursorAtEnd(value)
            submitted = value
        }
    }
    return field
}
