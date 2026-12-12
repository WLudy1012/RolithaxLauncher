package com.wludy.rolithax.launcher.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetColorSchemeTest {
    @Test
    fun accentAndLabelColorsRemainLegibleAcrossPresetsAndBrightness() {
        val seeds = PresetColors.map { it.argb } + listOf(0xFF000000, 0xFFFFFFFF, 0xFFFF00FF)
        for (seed in seeds) {
            for (dark in listOf(false, true)) {
                val scheme = seedColorScheme(Color(seed), dark)
                val surfaces = listOf(scheme.surface, scheme.surfaceDim, scheme.surfaceBright, scheme.surfaceContainerHighest)
                val labels = listOf(scheme.primary, scheme.secondary, scheme.tertiary, scheme.onSurface, scheme.onSurfaceVariant)
                val pairs = listOf(
                    scheme.primary to scheme.onPrimary,
                    scheme.secondary to scheme.onSecondary,
                    scheme.tertiary to scheme.onTertiary,
                    scheme.primaryContainer to scheme.onPrimaryContainer,
                    scheme.secondaryContainer to scheme.onSecondaryContainer,
                    scheme.tertiaryContainer to scheme.onTertiaryContainer,
                    scheme.inverseSurface to scheme.inverseOnSurface,
                    scheme.inverseSurface to scheme.inversePrimary,
                ) + surfaces.flatMap { surface -> labels.map { surface to it } }
                for ((background, foreground) in pairs) {
                    val a = background.luminance()
                    val b = foreground.luminance()
                    val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
                    assertTrue("seed=${seed.toString(16)} dark=$dark contrast=$ratio ($background, $foreground)", ratio >= 4.5f)
                }
            }
        }
    }
}
