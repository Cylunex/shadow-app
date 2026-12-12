package com.shadow.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** Ink is for reading on a neutral surface. Accent is for solid fills, paired with onAccent. */
internal enum class ShadowTone(private val lightInk: Long, private val lightAccent: Long, private val darkInk: Long, container: Long) {
    Orange(0xFFB74200, 0xFFFF5500, 0xFFFF924F, 0xFF402417),
    Blue(0xFF1644DF, 0xFF325DFF, 0xFF88B2FF, 0xFF172D50),
    Green(0xFF006C45, 0xFF009E65, 0xFF36E7A2, 0xFF10372D),
    Gold(0xFF895000, 0xFFC57500, 0xFFFFCE57, 0xFF3C2F12),
    Purple(0xFF6C2BDE, 0xFF8241FF, 0xFFC298FF, 0xFF32234B),
    Pink(0xFFBA0573, 0xFFD50082, 0xFFFF80C2, 0xFF431E34),
    Cyan(0xFF006578, 0xFF009DBB, 0xFF43D9F5, 0xFF10343E),
    Red(0xFFC6002C, 0xFFDF0047, 0xFFFF798B, 0xFF461F2C),
    Neutral(0xFF101010, 0xFF101010, 0xFFE1E3E9, 0xFF2A2D34);

    val darkContainer = Color(container)
    fun inkFor(dark: Boolean) = Color(if (dark) darkInk else lightInk)
    fun accentFor(dark: Boolean) = Color(if (dark) darkInk else lightAccent)
    fun onAccentFor(dark: Boolean) = if (accentFor(dark).luminance() >= .18f) Color.Black else Color.White

    val ink: Color @Composable get() = inkFor(shadowDark)
    val accent: Color @Composable get() = accentFor(shadowDark)
    val onAccent: Color @Composable get() = onAccentFor(shadowDark)
}

internal val shadowDark: Boolean
    @Composable get() = MaterialTheme.colorScheme.surface.luminance() < .4f
