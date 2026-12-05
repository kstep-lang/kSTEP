package dev.kstep.viewer.ui

import dev.kstep.render.raster.RasterAlpha

/**
 * The alpha byte the interactive canvas draws a triangle with, from the STEP colour opacity and the manual visibility
 * (ADR-0106). Pure; public so the desktop inspector names the same numbers. Interactive only: `kstep render` and the
 * exports have no floors.
 */
object TriangleAlpha {
    /** Nothing that is drawn is fainter than this: 5 %, the minimum of the opacity slider. */
    const val FLOOR = 13

    /** A selected part is not fainter than this: 25 %. */
    const val SELECT_FLOOR = 64

    /**
     * Effective alpha byte of a triangle with STEP opacity [stepA]; [mode] is [CanvasVisibility.VISIBLE] or
     * [CanvasVisibility.TRANSPARENT] (a hidden triangle is never drawn). A manually transparent triangle takes the
     * lower of its STEP opacity and [sliderByte]; [selected] raises the floor of a visible, STEP translucent one only.
     */
    fun effective(
        stepA: Double,
        mode: Int,
        sliderByte: Int,
        selected: Boolean,
    ): Int {
        val step = RasterAlpha.byteOf(stepA)
        return when {
            mode == CanvasVisibility.TRANSPARENT -> maxOf(minOf(step, sliderByte), FLOOR)
            step == RasterAlpha.OPAQUE -> RasterAlpha.OPAQUE
            else -> maxOf(step, if (selected) SELECT_FLOOR else FLOOR)
        }
    }
}
