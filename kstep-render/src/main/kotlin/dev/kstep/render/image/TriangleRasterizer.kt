package dev.kstep.render.image

import dev.kstep.render.RenderLimits
import dev.kstep.render.mesh.ProjectedTriangle
import dev.kstep.render.raster.DepthRasterizer
import dev.kstep.render.raster.RasterAlpha
import dev.kstep.render.raster.RasterBatch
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
    fun render(
        triangles: List<ProjectedTriangle>,
        width: Int,
        height: Int,
    ): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val batch = RasterBatch(triangles.size)
        for (t in triangles) {
            // litR/litG/litB combine shade with the triangle's MeshColor multiplicatively (see ProjectedTriangle's
            // KDoc); coerced here as defense-in-depth, truncated so flat colours stay as they always were.
            val alpha = RasterAlpha.byteOf(t.color.a)
            val argb =
                (alpha shl 24) or
                    ((t.litR.coerceIn(0.0, 1.0) * 255.0).toInt() shl 16) or
                    ((t.litG.coerceIn(0.0, 1.0) * 255.0).toInt() shl 8) or
                    (t.litB.coerceIn(0.0, 1.0) * 255.0).toInt()
            // ADR-0165: smooth (Gouraud) corner colours when the per-vertex shades differ visibly; the depth
            // rasterizer interpolates them linearly in screen space, premultiplied for translucent triangles.
            val smooth = t.isSmoothShaded
            val argbA = if (smooth) cornerArgb(t, 0, alpha) else argb
            val argbB = if (smooth) cornerArgb(t, 1, alpha) else argb
            val argbC = if (smooth) cornerArgb(t, 2, alpha) else argb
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
                id = t.sourceIndex,
            )
        }
        batch.finish()
        val pixels = IntArray(width * height)
        // The background is opaque white, so premultiplied and straight colour are the same.
        DepthRasterizer.render(batch, width, height, RenderLimits.RASTER_PNG_SAMPLES_PER_AXIS, -1, pixels)
        System.arraycopy(pixels, 0, (image.raster.dataBuffer as DataBufferInt).data, 0, pixels.size)
        return image
    }

    private fun cornerArgb(
        t: ProjectedTriangle,
        corner: Int,
        alpha: Int,
    ): Int {
        val rgb = t.litRgbAt(corner)
        return (alpha shl 24) or
            ((rgb[0].coerceIn(0.0, 1.0) * 255.0).toInt() shl 16) or
            ((rgb[1].coerceIn(0.0, 1.0) * 255.0).toInt() shl 8) or
            (rgb[2].coerceIn(0.0, 1.0) * 255.0).toInt()
    }
}
