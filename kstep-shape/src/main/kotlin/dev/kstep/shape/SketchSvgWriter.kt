package dev.kstep.shape

import dev.kstep.sketch.SketchCurve

/**
 * Writes the curves of one or several solved sketches as an SVG 1.1 drawing in millimetres (ADR-0136).
 *
 * SVG's y axis points down, a sketch's up: every y is negated and the `viewBox` starts at `-maxY`, so the picture is
 * upright. Because the flip mirrors the plane, a counter-clockwise sketch arc gets `sweep-flag` 0 (clockwise 1);
 * `large-arc-flag` is 1 when the angular span exceeds 180 degrees. The bounds use the true arc extents. Every sketch
 * is one `<g id="sketch-<n>">`; the output contains numbers and fixed names only (no user text, nothing to escape).
 * Strokes are 0.25 px wide and `vector-effect="non-scaling-stroke"`; the root is `overflow="visible"` so the stroke is
 * not clipped at the border. Pure Kotlin, deterministic, `\n` line ends.
 */
object SketchSvgWriter {
    private const val STROKE_WIDTH = "0.25"

    /** @throws SketchExportException for numbers or counts that must not be written; nothing is produced then. */
    fun write(sketches: List<List<SketchCurve>>): String {
        SketchVectorGeometry.check(sketches)
        val fmt = SketchVectorGeometry::fmt
        val b = SketchVectorGeometry.bounds(sketches)

        // y' = -y; negation of zero is normalised by fmt
        fun y(v: Double) = fmt(-v)
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out
            .append("<svg xmlns=\"http://www.w3.org/2000/svg\" version=\"1.1\"")
            .append(" width=\"")
            .append(fmt(b.width))
            .append("mm\" height=\"")
            .append(fmt(b.height))
            .append("mm\" viewBox=\"")
            .append(fmt(b.minX))
            .append(' ')
            .append(y(b.maxY))
            .append(' ')
            .append(fmt(b.width))
            .append(' ')
            .append(fmt(b.height))
            .append("\" overflow=\"visible\">\n")
        out.append("<g fill=\"none\" stroke=\"#000000\" stroke-width=\"$STROKE_WIDTH\"")
        out.append(" vector-effect=\"non-scaling-stroke\">\n")
        sketches.forEachIndexed { index, curves ->
            out.append("<g id=\"sketch-${index + 1}\">\n")
            for (c in curves) {
                when (c) {
                    is SketchCurve.Line ->
                        out.append(
                            "<line x1=\"${fmt(c.start.x)}\" y1=\"${y(c.start.y)}\" " +
                                "x2=\"${fmt(c.end.x)}\" y2=\"${y(c.end.y)}\"/>\n",
                        )
                    is SketchCurve.Circle ->
                        out.append(
                            "<circle cx=\"${fmt(c.center.x)}\" cy=\"${y(c.center.y)}\" r=\"${fmt(c.radius)}\"/>\n",
                        )
                    is SketchCurve.Arc -> {
                        val arc = SketchVectorGeometry.ccwArc(c)
                        val large = if (arc.spanDeg > 180.0) 1 else 0
                        val sweep = if (c.ccw) 0 else 1
                        val r = fmt(c.radius)
                        out.append(
                            "<path d=\"M ${fmt(c.start.x)} ${y(c.start.y)} A $r $r 0 $large $sweep " +
                                "${fmt(c.end.x)} ${y(c.end.y)}\"/>\n",
                        )
                    }
                }
            }
            out.append("</g>\n")
        }
        out.append("</g>\n</svg>\n")
        return out.toString()
    }

    /** Convenience for the registered sketches of a script model. */
    fun writeAssignments(sketches: List<SketchAssignment>): String = write(sketches.map { it.curves })
}
