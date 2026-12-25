package dev.kstep.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.pow

/**
 * The colour of secondary text (ADR-0189 D3): at least 4.5:1 against every surface the app draws it on, in the light
 * and the dark theme (WCAG 2.2 1.4.3). The former grey #8A8A8A reached only 2.7:1 to 3.3:1 on light surfaces and
 * 3.55:1 on the lightest dark surface.
 */
internal val SECONDARY_TEXT_LIGHT = Color(0xFF5E5E5E)
internal val SECONDARY_TEXT_DARK = Color(0xFFA3A3A3)

/** The secondary text colour of the given theme. */
internal fun secondaryText(dark: Boolean): Color = if (dark) SECONDARY_TEXT_DARK else SECONDARY_TEXT_LIGHT

/** The smallest size of an interactive target (WCAG 2.2 2.5.8, level AA). */
internal val MIN_TARGET = 24.dp

/** Secondary text in the current theme: use instead of a fixed grey. */
internal val DIM: Color
    @Composable get() = secondaryText(isSystemInDarkTheme())

/** WCAG contrast ratio of two opaque colours (relative luminance, sRGB). */
internal object Wcag {
    private const val LOW_CUTOFF = 0.04045f
    private const val LOW_DIVISOR = 12.92f
    private const val OFFSET = 0.055f
    private const val SCALE = 1.055f
    private const val GAMMA = 2.4
    private const val RED_WEIGHT = 0.2126f
    private const val GREEN_WEIGHT = 0.7152f
    private const val BLUE_WEIGHT = 0.0722f
    private const val FLARE = 0.05f

    private fun linear(channel: Float): Float =
        if (channel <= LOW_CUTOFF) {
            channel / LOW_DIVISOR
        } else {
            ((channel + OFFSET) / SCALE).toDouble().pow(GAMMA).toFloat()
        }

    fun luminance(color: Color): Float =
        RED_WEIGHT * linear(color.red) + GREEN_WEIGHT * linear(color.green) + BLUE_WEIGHT * linear(color.blue)

    /** Contrast of [a] and [b], from 1.0 (equal) to 21.0 (black on white); both are taken as opaque. */
    fun contrast(
        a: Color,
        b: Color,
    ): Float {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + FLARE) / (minOf(la, lb) + FLARE)
    }
}
