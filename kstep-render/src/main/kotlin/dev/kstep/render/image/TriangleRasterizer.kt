package dev.kstep.render.image

import dev.kstep.render.RenderLimits
import dev.kstep.render.mesh.ProjectedTriangle
import dev.kstep.render.raster.DepthRasterizer
import dev.kstep.render.raster.RasterAlpha
import dev.kstep.render.raster.RasterBatch
import dev.kstep.render.raster.RasterPattern
import dev.kstep.render.section.CAP_FLAG
import dev.kstep.render.section.CapStyle
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

/**
 * Headless rasterizer for a projected triangle list onto a white background. Visibility is decided per sample by
 * [DepthRasterizer] with 3x3 supersampling (ADR-0105); the list order (already far-to-near sorted by
 * [dev.kstep.render.mesh.MeshProjection.project]) only decides the blending order of translucent triangles and ties.
 *
 * Promoted from `kstep-viewer`'s test-only `internal object` to this module's public `main`
 * source set in kSTEP's headless-preview-rendering wave (see
 * docs/adr/ADR-0011-headless-preview-rendering.adoc): `kstep-cli`'s `render --format png` uses it.
 */
object TriangleRasterizer {
    /**
     * [capFlags] marks section caps (ADR-0155, ADR-0230), indexed by [ProjectedTriangle.sourceIndex] with the bits of
     * `dev.kstep.render.section.CAP_FLAG`: a cap is drawn darker, hatched and with a contour line, as the viewer does
     * it. With `null` nothing is marked and the picture is the same as without the parameter.
     */
    fun render(
        triangles: List<ProjectedTriangle>,
        width: Int,
        height: Int,
        capFlags: ByteArray? = null,
    ): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val batch = RasterBatch(triangles.size)
        for (t in triangles) {
            // litR/litG/litB combine shade with the triangle's MeshColor multiplicatively (see ProjectedTriangle's
            // KDoc); coerced here as defense-in-depth, truncated so flat colours stay as they always were.
            val alpha = RasterAlpha.byteOf(t.color.a)
            val source = t.sourceIndex
            val bits = if (capFlags != null && source >= 0 && source < capFlags.size) capFlags[source].toInt() else 0
            val darkening = if (bits and CAP_FLAG != 0) CapStyle.DARKENING else 1.0
            val argb = argbOf(t.litR * darkening, t.litG * darkening, t.litB * darkening, alpha)
            // ADR-0165: smooth (Gouraud) corner colours when the per-vertex shades differ visibly; the depth
            // rasterizer interpolates them linearly in screen space, premultiplied for translucent triangles.
            val smooth = t.isSmoothShaded
            val argbA = if (smooth) cornerArgb(t, 0, alpha, darkening) else argb
            val argbB = if (smooth) cornerArgb(t, 1, alpha, darkening) else argb
            val argbC = if (smooth) cornerArgb(t, 2, alpha, darkening) else argb
            batch.add(
                t.ax.toFloat(),
                t.ay.toFloat(),
                t.bx.toFloat(),
                t.by.toFloat(),
                t.cx.toFloat(),
                t.cy.toFloat(),
                t.az,
                t.bz,
                t.cz,
                argbA,
                argbB,
                argbC,
                translucent = RasterAlpha.isTranslucent(t.color.a),
                id = source,
                // the bits of the cut are the pattern bits of RasterBatch: hatch, edge a-b, b-c, c-a
                pattern = bits,
                lineArgb = if (bits and CAP_FLAG != 0) contourOf(argbA) else 0,
            )
        }
        batch.finish()
        val pixels = IntArray(width * height)
        // The background is opaque white, so premultiplied and straight colour are the same.
        DepthRasterizer.render(
            batch,
            width,
            height,
            RenderLimits.RASTER_PNG_SAMPLES_PER_AXIS,
            -1,
            pixels,
            pattern = if (capFlags == null) RasterPattern.NONE else CapStyle.pattern(1f),
        )
        System.arraycopy(pixels, 0, (image.raster.dataBuffer as DataBufferInt).data, 0, pixels.size)
        return image
    }

    private fun cornerArgb(
        t: ProjectedTriangle,
        corner: Int,
        alpha: Int,
        darkening: Double,
    ): Int {
        val rgb = t.litRgbAt(corner)
        return argbOf(rgb[0] * darkening, rgb[1] * darkening, rgb[2] * darkening, alpha)
    }

    private fun argbOf(
        r: Double,
        g: Double,
        b: Double,
        alpha: Int,
    ): Int =
        (alpha shl 24) or
            ((r.coerceIn(0.0, 1.0) * 255.0).toInt() shl 16) or
            ((g.coerceIn(0.0, 1.0) * 255.0).toInt() shl 8) or
            (b.coerceIn(0.0, 1.0) * 255.0).toInt()

    /** The contour colour that stands out against [argb]. */
    private fun contourOf(argb: Int): Int =
        CapStyle.contourArgb(
            ((argb ushr 16) and 0xFF) / 255.0,
            ((argb ushr 8) and 0xFF) / 255.0,
            (argb and 0xFF) / 255.0,
        )
}
