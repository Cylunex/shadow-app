package com.shadow.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadowToneTest {
    private fun contrast(a: Color, b: Color): Float {
        val left = a.luminance()
        val right = b.luminance()
        return (maxOf(left, right) + .05f) / (minOf(left, right) + .05f)
    }

    @Test fun smallLabelsKeepContrastOnDarkCardsAndColoredTiles() {
        for (tone in ShadowTone.entries) {
            val ink = tone.inkFor(true)
            assertTrue("$tone 角标", contrast(ink, tone.darkContainer) >= 4.5f)
            assertTrue("$tone 读数", contrast(ink, darkRaised) >= 4.5f)
        }
        for (panel in listOf(darkCanvas, darkPanel, darkRaised)) {
            assertTrue(contrast(darkCaption, panel) >= 4.5f)
            assertTrue(contrast(darkText, panel) >= 7f)
        }
    }

    @Test fun labelsBadgesAndChartMarksKeepContrastInBothThemes() {
        for (dark in listOf(false, true)) {
            val panel = if (dark) darkPanel else Color.White
            for (tone in ShadowTone.entries) {
                val ink = tone.inkFor(dark)
                val accent = tone.accentFor(dark)
                assertTrue("$tone ink, dark=$dark", contrast(ink, panel) >= 4.5f)
                assertTrue("$tone badge, dark=$dark", contrast(tone.onAccentFor(dark), accent) >= 4.5f)
                assertTrue("$tone chart, dark=$dark", contrast(accent, panel) >= 3f)
            }
            for (mark in Mark.entries) {
                assertTrue("$mark tile, dark=$dark", contrast(mark.inkFor(dark), mark.washFor(dark)) >= 4.5f)
            }
        }
    }
}
