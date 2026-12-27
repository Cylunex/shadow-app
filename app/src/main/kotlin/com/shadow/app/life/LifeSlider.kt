package com.shadow.app.life

import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/** Keep the gesture state while playback, score or chart selection changes externally. */
@Composable
internal fun rememberLifeSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
): SliderState {
    val state = remember(range, steps) { SliderState(value, steps, range) }
    state.value = value
    return state
}
