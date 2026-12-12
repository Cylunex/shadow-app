package com.shadow.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** Ink is for reading on a neutral surface. Accent is for solid fills, paired with onAccent. */
internal enum class ShadowTone(private val lightInk: Long, private val lightAccent: Long, private val darkInk: Long) {
    Orange(0xFFB74200, 0xFFFF5500, 0xFFFF8F47),
    Blue(0xFF1644DF, 0xFF325DFF, 0xFF92B3FF),
    Green(0xFF006C45, 0xFF009E65, 0xFF29E9A5),
    Gold(0xFF895000, 0xFFC57500, 0xFFFFD159),
    Purple(0xFF6C2BDE, 0xFF8241FF, 0xFFCA99FF),
    Pink(0xFFBA0573, 0xFFD50082, 0xFFFF81CC),
    Cyan(0xFF006578, 0xFF009DBB, 0xFF4CDEFD),
    Red(0xFFC6002C, 0xFFDF0047, 0xFFFF758B),
    Neutral(0xFF101010, 0xFF101010, 0xFFFFFFFF);

    fun inkFor(dark: Boolean) = Color(if (dark) darkInk else lightInk)
    fun accentFor(dark: Boolean) = Color(if (dark) darkInk else lightAccent)
    fun onAccentFor(dark: Boolean) = if (accentFor(dark).luminance() >= .18f) Color.Black else Color.White

    val ink: Color @Composable get() = inkFor(shadowDark)
    val accent: Color @Composable get() = accentFor(shadowDark)
    val onAccent: Color @Composable get() = onAccentFor(shadowDark)
}

internal val shadowDark: Boolean
    @Composable get() = MaterialTheme.colorScheme.surface.luminance() < .4f
