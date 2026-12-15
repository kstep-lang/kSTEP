package dev.kstep.render.svg

import dev.kstep.render.RenderLimits
import dev.kstep.render.mesh.ProjectedTriangle
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.Locale

private val logger = KotlinLogging.logger {}

/**
 * Renders a projected triangle list as a self-contained, deterministic SVG document -- the
 * vector companion to [dev.kstep.render.image.TriangleRasterizer]'s raster output, both
 * consuming the exact same [ProjectedTriangle] list from
 * [dev.kstep.render.mesh.MeshProjection.project].
 *
 * Deterministic on purpose (no timestamp, no random IDs, coordinates rounded to two decimal
 * places): two renders of the same triangle list produce byte-identical output, which is what
 * makes a `kstep render`-produced `.svg` diffable in version control and reproducible in CI.
 *
 * Triangles with visibly different corner shades are filled with an exact per-triangle linear gradient (ADR-0165);
 * all others keep the flat colour, byte-identical to the earlier output.
 *
 * Limitation (ADR-0105): SVG output stays painter-sorted by triangle centroid, so long or interpenetrating
 * triangles can be drawn in the wrong order. The PNG rasterizer and the viewer depth-test per sample.
 */
object TriangleSvgWriter {
    private const val DECIMALS = 2

    /** Triangles smaller than this (px^2, doubled area) keep a flat colour: their gradient would be numerically unstable. */
    private const val MIN_GRADIENT_AREA = 1e-6

    /**
     * @param triangles ALREADY in the order they must be painted (far-to-near, as
     *   [dev.kstep.render.mesh.MeshProjection.project] returns them) -- this function does
     *   NOT re-sort, because doing so would reverse the painter's algorithm and show interior
     *   faces (see docs/adr/ADR-0011-headless-preview-rendering.adoc's Stolperfallen).
     */
    fun render(
        triangles: List<ProjectedTriangle>,
        width: Int,
        height: Int,
    ): String {
        // Not a hard cap -- dev.kstep.geometry.OcctKernel.MAX_TRIANGLES already bounds the
        // underlying triangle count natively -- just a logging signal that this particular render
        // is unusually large (e.g. an OcctKernel.MAX_TRIANGLES change or a script previewing an
        // unusually dense mesh), since a `<polygon>`-per-triangle SVG at this size is both a large
        // file and slow for a viewer to render.
        if (triangles.size > RenderLimits.SVG_TRIANGLE_WARN_THRESHOLD) {
            logger.warn {
                "TriangleSvgWriter: rendering ${triangles.size} triangles, above the " +
                    "SVG_TRIANGLE_WARN_THRESHOLD of ${RenderLimits.SVG_TRIANGLE_WARN_THRESHOLD} -- " +
                    "output SVG will be large"
            }
        }
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"$width\" height=\"$height\" " +
                "viewBox=\"0 0 $width $height\">\n",
        )
        sb.append("<rect x=\"0\" y=\"0\" width=\"$width\" height=\"$height\" fill=\"#ffffff\"/>\n")
        var gradientCount = 0
        for (t in triangles) {
            // See TriangleRasterizer's identical comment: litR/litG/litB combine shade with the
            // triangle's MeshColor multiplicatively, and are byte-identical to plain shade at
            // MeshColor.NEUTRAL (this file's pre-wave-and-still-default case) -- see
            // docs/adr/ADR-0017-viewer-pan-and-part-colors.adoc.
            val r = (t.litR.coerceIn(0.0, 1.0) * 255.0).toInt()
            val g = (t.litG.coerceIn(0.0, 1.0) * 255.0).toInt()
            val b = (t.litB.coerceIn(0.0, 1.0) * 255.0).toInt()
            val color = String.format(Locale.ROOT, "#%02x%02x%02x", r, g, b)
            val points =
                listOf(t.ax to t.ay, t.bx to t.by, t.cx to t.cy)
                    .joinToString(" ") { (x, y) -> "${round(x)},${round(y)}" }
            // ADR-0165: a triangle whose corner shades differ visibly gets an exact affine linear gradient (the
            // affine fit of the three corner colours); otherwise `paint` is the flat colour, byte-identical to before.
            var paint = color
            if (t.isSmoothShaded) {
                val gradient = gradientFor(t, "g$gradientCount")
                if (gradient != null) {
                    sb.append(gradient)
                    paint = "url(#g$gradientCount)"
                    gradientCount++
                }
            }
            // fill + a stroke of the SAME color, one pixel wide: closes the antialiasing seam
            // between adjacent flat-shaded triangles that a fill-only path leaves as a hairline
            // white gap -- see docs/adr/ADR-0011-headless-preview-rendering.adoc's Stolperfallen
            // (mirrors TriangleRasterizer's identical fill-then-stroke choice).
            // Welle Y: a translucent polygon gets the element `opacity`, NO stroke and crisp edges. A stroke would reach
            // 0.5 px into the neighbouring polygon, which is composited on top at its own opacity, so every internal
            // edge would be drawn at 1-(1-a)^2 and show the triangulation. Opaque triangles are byte-identical.
            if (t.color.a < 1.0) {
                val opacity =
                    String
                        .format(Locale.ROOT, "%.4f", t.color.a)
                        .trimEnd('0')
                        .trimEnd('.')
                        .ifEmpty { "0" }
                sb.append(
                    "<polygon points=\"$points\" fill=\"$paint\" shape-rendering=\"crispEdges\" opacity=\"$opacity\"/>\n",
                )
            } else {
                sb.append("<polygon points=\"$points\" fill=\"$paint\" stroke=\"$paint\" stroke-width=\"1\"/>\n")
            }
        }
        sb.append("</svg>\n")
        return sb.toString()
    }

    /**
     * The `<linearGradient>` reproducing the three corner colours of [t] exactly (a linear function of the screen
     * position is determined by its three corner values). `null` for a degenerate (collinear) triangle, which keeps
     * the flat colour. The gradient runs from the position of the minimum corner shade to the position of the maximum
     * shade along the shade gradient vector.
     */
    private fun gradientFor(
        t: ProjectedTriangle,
        id: String,
    ): String? {
        val shades = t.vertexShades ?: return null
        val s0 = shades.a.coerceIn(0.0, 1.0)
        val s1 = shades.b.coerceIn(0.0, 1.0)
        val s2 = shades.c.coerceIn(0.0, 1.0)
        val e1x = t.bx - t.ax
        val e1y = t.by - t.ay
        val e2x = t.cx - t.ax
        val e2y = t.cy - t.ay
        val det = e1x * e2y - e1y * e2x
        if (!det.isFinite() || Math.abs(det) < MIN_GRADIENT_AREA) return null
        val d1 = s1 - s0
        val d2 = s2 - s0
        val gx = (d1 * e2y - d2 * e1y) / det
        val gy = (d2 * e1x - d1 * e2x) / det
        val g2 = gx * gx + gy * gy
        if (!g2.isFinite() || g2 <= 0.0) return null
        val minShade = minOf(s0, s1, s2)
        val maxShade = maxOf(s0, s1, s2)
        val minCorner =
            if (s0 == minShade) {
                0
            } else if (s1 == minShade) {
                1
            } else {
                2
            }
        val startX =
            if (minCorner == 0) {
                t.ax
            } else if (minCorner == 1) {
                t.bx
            } else {
                t.cx
            }
        val startY =
            if (minCorner == 0) {
                t.ay
            } else if (minCorner == 1) {
                t.by
            } else {
                t.cy
            }
        val scale = (maxShade - minShade) / g2
        val endX = startX + gx * scale
        val endY = startY + gy * scale

        fun stop(shade: Double): String {
            val r = (shade * t.color.r).coerceIn(0.0, 1.0)
            val g = (shade * t.color.g).coerceIn(0.0, 1.0)
            val b = (shade * t.color.b).coerceIn(0.0, 1.0)
            return String.format(
                Locale.ROOT,
                "#%02x%02x%02x",
                (r * 255.0).toInt(),
                (g * 255.0).toInt(),
                (b * 255.0).toInt(),
            )
        }
        return "<linearGradient id=\"$id\" gradientUnits=\"userSpaceOnUse\" " +
            "x1=\"${round(startX)}\" y1=\"${round(startY)}\" x2=\"${round(endX)}\" y2=\"${round(endY)}\">" +
            "<stop offset=\"0\" stop-color=\"${stop(minShade)}\"/>" +
            "<stop offset=\"1\" stop-color=\"${stop(maxShade)}\"/></linearGradient>\n"
    }

    private fun round(value: Double): String {
        val scaled = Math.round(value * 100.0) / 100.0
        return String.format(Locale.ROOT, "%.${DECIMALS}f", scaled)
    }
}
