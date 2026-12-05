package dev.kstep.render.raster

import kotlin.math.roundToInt

/**
 * The one rounding of a colour's opacity (0..1) to an alpha byte, shared by PNG output and the interactive canvas so
 * both draw a STEP colour transparency with the same value (ADR-0106).
 */
object RasterAlpha {
    const val OPAQUE = 255

    /** Alpha byte exactly as PNG output rounds it; `a >= 1` (and NaN) gives [OPAQUE]. */
    fun byteOf(a: Double): Int = if (a < 1.0) (a * 255.0).roundToInt().coerceIn(0, 255) else OPAQUE

    /** Whether [a] is blended instead of written opaquely, even when [byteOf] rounds up to [OPAQUE]. */
    fun isTranslucent(a: Double): Boolean = a < 1.0
}
