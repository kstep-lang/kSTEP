package dev.kstep.viewer.ui

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import dev.kstep.render.mesh.ProjectedTriangle
import dev.kstep.render.raster.DepthRasterizer
import dev.kstep.render.raster.RasterAlpha
import dev.kstep.render.raster.RasterBatch
import dev.kstep.render.raster.RasterPattern
import dev.kstep.render.raster.RasterScratch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.BufferUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.pow

private const val OPAQUE = 255

// Marking of section caps (ADR-0155), in dp so it stays visible on any display scale.
private const val HATCH_PERIOD_DP = 6f
private const val HATCH_STRIPE_DP = 2f
private const val CONTOUR_DP = 1f

/** A cap is drawn darker than the face it was cut out of. */
internal const val CAP_DARKENING = 0.7

private const val CAP_BIT = 1
private const val BLACK = 0xFF shl 24
private const val WHITE = -1

/** Below this relative luminance a white contour has the higher contrast; both choices give at least 3:1. */
private const val DARK_FILL_LUMINANCE = 0.18

private fun linear(channel: Double): Double =
    if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

/** Relative luminance (WCAG 2.2) of an sRGB colour with channels 0..1. */
internal fun relativeLuminance(
    r: Double,
    g: Double,
    b: Double,
): Double = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)

/** The contour colour of a cap with this fill: black, or white on a dark fill (opaque ARGB). */
internal fun contourArgb(
    r: Double,
    g: Double,
    b: Double,
): Int = if (relativeLuminance(r, g, b) < DARK_FILL_LUMINANCE) WHITE else BLACK

/**
 * Rasterizes the projected triangles with [DepthRasterizer] and draws the result as one image (ADR-0105). All buffers
 * are reused between frames. Used from the draw phase only.
 */
internal class RasterImage : AutoCloseable {
    private val batch = RasterBatch()
    private val scratch = RasterScratch()
    private var pixels = IntArray(0)
    private var bitmap: Bitmap? = null

    fun render(
        scope: DrawScope,
        triangles: List<ProjectedTriangle>,
        width: Int,
        height: Int,
        factor: Float,
        samples: Int,
        highlight: CanvasHighlight?,
        selectFactor: Double,
        visibility: CanvasVisibility?,
        capFlags: ByteArray? = null,
    ) {
        val w = ceil(width * factor).toInt().coerceAtLeast(1)
        val h = ceil(height * factor).toInt().coerceAtLeast(1)
        fill(triangles, factor, highlight, selectFactor, visibility, capFlags)
        if (pixels.size < w * h) pixels = IntArray(w * h)
        // Transparent background: whatever lies behind the canvas stays visible.
        val marking =
            if (capFlags == null) {
                RasterPattern.NONE
            } else {
                val unit = scope.density * factor
                RasterPattern(HATCH_PERIOD_DP * unit, HATCH_STRIPE_DP * unit, CONTOUR_DP * unit)
            }
        DepthRasterizer.render(batch, w, h, samples, 0, pixels, scratch = scratch, pattern = marking)
        val target = bitmapOf(w, h)
        copy(pixels, target, w, h)
        val image = Image.makeFromBitmap(target)
        try {
            scope.drawIntoCanvas { canvas ->
                val paint = Paint()
                try {
                    canvas.skiaCanvas.drawImageRect(
                        image,
                        Rect.makeWH(w.toFloat(), h.toFloat()),
                        Rect.makeWH(w / factor, h / factor),
                        SamplingMode.LINEAR,
                        paint,
                        true,
                    )
                } finally {
                    paint.close()
                }
            }
        } finally {
            image.close()
        }
    }

    private fun fill(
        triangles: List<ProjectedTriangle>,
        factor: Float,
        highlight: CanvasHighlight?,
        selectFactor: Double,
        visibility: CanvasVisibility?,
        capFlags: ByteArray?,
    ) {
        val accent = highlight?.accentRgb
        val colours = IntArray(3)
        batch.clear()
        for (t in triangles) {
            val mode = visibility?.modeOf(t.sourceIndex) ?: CanvasVisibility.VISIBLE
            if (mode == CanvasVisibility.HIDDEN) continue
            val a = t.color.a
            val alpha =
                if (mode == CanvasVisibility.VISIBLE && !RasterAlpha.isTranslucent(a)) {
                    OPAQUE // the opaque fast path
                } else {
                    TriangleAlpha.effective(
                        a,
                        mode,
                        visibility?.alphaByte ?: OPAQUE,
                        selected = mode == CanvasVisibility.VISIBLE && highlight?.isSelected(t.sourceIndex) == true,
                    )
                }
            val tint = highlight?.tintFor(t.sourceIndex, selectFactor) ?: 0.0
            val source = t.sourceIndex
            val bits = if (capFlags != null && source >= 0 && source < capFlags.size) capFlags[source].toInt() else 0
            val cap = bits and CAP_BIT != 0
            var contour = 0
            for (corner in 0..2) {
                if (corner > 0 && t.vertexShades == null) {
                    colours[corner] = colours[0]
                    continue
                }
                val rgb = t.litRgbAt(corner)
                if (cap) for (k in 0..2) rgb[k] *= CAP_DARKENING
                if (tint > 0.0 && accent != null) {
                    for (k in 0..2) rgb[k] = rgb[k] + (accent[k] - rgb[k]) * tint
                }
                if (cap && corner == 0) {
                    contour =
                        contourArgb(rgb[0].coerceIn(0.0, 1.0), rgb[1].coerceIn(0.0, 1.0), rgb[2].coerceIn(0.0, 1.0))
                }
                colours[corner] =
                    (alpha shl 24) or
                    ((rgb[0].coerceIn(0.0, 1.0) * 255.0).toInt() shl 16) or
                    ((rgb[1].coerceIn(0.0, 1.0) * 255.0).toInt() shl 8) or
                    (rgb[2].coerceIn(0.0, 1.0) * 255.0).toInt()
            }
            batch.add(
                t.ax.toFloat() * factor,
                t.ay.toFloat() * factor,
                t.bx.toFloat() * factor,
                t.by.toFloat() * factor,
                t.cx.toFloat() * factor,
                t.cy.toFloat() * factor,
                t.az,
                t.bz,
                t.cz,
                colours[0],
                colours[1],
                colours[2],
                translucent = alpha < OPAQUE || RasterAlpha.isTranslucent(a),
                id = t.sourceIndex,
                // the bits of CanvasSection and of RasterBatch.pattern are the same: hatch, edge a-b, b-c, c-a
                pattern = bits,
                lineArgb = contour,
            )
        }
        batch.finish()
    }

    private fun bitmapOf(
        width: Int,
        height: Int,
    ): Bitmap {
        bitmap?.let { if (it.width == width && it.height == height) return it }
        close()
        return Bitmap().also {
            check(it.allocPixels(ImageInfo.makeN32Premul(width, height))) { "cannot allocate ${width}x$height bitmap" }
            bitmap = it
        }
    }

    override fun close() {
        bitmap?.close()
        bitmap = null
    }

    companion object {
        /**
         * Copies premultiplied ARGB ints into an N32 bitmap. N32 is BGRA on little-endian machines, which is exactly an
         * ARGB int in native byte order (pinned by SkiaBitmapChannelOrderProbeTest).
         */
        fun copy(
            pixels: IntArray,
            target: Bitmap,
            width: Int,
            height: Int,
        ) {
            val bytes = width * height * 4
            val pixmap = target.peekPixels()
            if (pixmap != null) {
                pixmap.use {
                    BufferUtil
                        .getByteBufferFromPointer(it.addr, bytes)
                        .order(ByteOrder.nativeOrder())
                        .asIntBuffer()
                        .put(pixels, 0, width * height)
                }
            } else {
                // Rare path (no direct pixel access): a temporary array of exactly this bitmap's size.
                val fallback = ByteArray(bytes)
                ByteBuffer
                    .wrap(fallback)
                    .order(ByteOrder.nativeOrder())
                    .asIntBuffer()
                    .put(pixels, 0, width * height)
                target.installPixels(fallback)
            }
            target.notifyPixelsChanged()
        }
    }
}
