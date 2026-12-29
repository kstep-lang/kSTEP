package dev.kstep.render.section

import dev.kstep.render.raster.RasterPattern
import kotlin.math.pow

private const val BLACK = 0xFF shl 24
private const val WHITE = -1

/** Below this relative luminance a white contour has the higher contrast; both choices give at least 3:1. */
private const val DARK_FILL_LUMINANCE = 0.18

/**
 * How a section cap is marked (ADR-0155), so that the viewer and the video (ADR-0230) look the same. Sizes are in
 * units of one display pixel. Shared by desktop and video, not a stable API.
 */
object CapStyle {
    /** A cap is drawn darker than the face it was cut out of. */
    const val DARKENING = 0.7
    const val HATCH_PERIOD = 6f
    const val HATCH_STRIPE = 2f
    const val CONTOUR = 1f

    /** The hatch and contour sizes for [unit] raster pixels per display pixel. */
    fun pattern(unit: Float): RasterPattern = RasterPattern(HATCH_PERIOD * unit, HATCH_STRIPE * unit, CONTOUR * unit)

    /** Relative luminance (WCAG 2.2) of an sRGB colour with channels 0..1. */
    fun relativeLuminance(
        r: Double,
        g: Double,
        b: Double,
    ): Double = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)

    /** The contour colour of a cap with this fill: black, or white on a dark fill (opaque ARGB). */
    fun contourArgb(
        r: Double,
        g: Double,
        b: Double,
    ): Int = if (relativeLuminance(r, g, b) < DARK_FILL_LUMINANCE) WHITE else BLACK

    private fun linear(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}
