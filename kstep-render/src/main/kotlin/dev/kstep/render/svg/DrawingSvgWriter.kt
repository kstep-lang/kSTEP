package dev.kstep.render.svg

import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.PlacedView
import java.util.Locale

/**
 * Writes a [LaidOutDrawing] as an SVG in millimetres (ADR-0166 D6/D7; sheet format and scale: ADR-0170). The output contains only numbers
 * and fixed ASCII ids: no `<text>`, no `<style>`, no model-supplied strings. Hidden lines are dashed and drawn first,
 * visible lines on top.
 */
object DrawingSvgWriter {
    private const val VISIBLE_WIDTH = "0.5"
    private const val HIDDEN_WIDTH = "0.25"
    private const val HIDDEN_DASH = "3 0.75"
    private const val FRAME_WIDTH = "0.7"

    fun write(
        drawing: LaidOutDrawing,
        maxBytes: Int = RenderLimits.DRAWING_MAX_SVG_BYTES,
    ): String {
        require(maxBytes > 0) { "maxBytes must be > 0" }
        val out = BoundedBuilder(maxBytes)
        val w = num(drawing.widthMm)
        val h = num(drawing.heightMm)
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"${w}mm\" height=\"${h}mm\" viewBox=\"0 0 $w $h\">\n",
        )
        out.append("<g fill=\"none\" stroke=\"#000\" stroke-linecap=\"round\" stroke-linejoin=\"round\">\n")
        drawing.frame?.let { f ->
            out.append(
                "<rect id=\"frame\" x=\"${num(f.x)}\" y=\"${num(f.y)}\" width=\"${num(f.w)}\" height=\"${num(f.h)}\" " +
                    "stroke-width=\"$FRAME_WIDTH\"/>\n",
            )
        }
        for (view in drawing.views) {
            out.append("<g id=\"view-${view.view.id}\">\n")
            writeKind(out, view, LineKind.HIDDEN)
            writeKind(out, view, LineKind.VISIBLE)
            out.append("</g>\n")
        }
        out.append("</g>\n</svg>\n")
        return out.toString()
    }

    private fun writeKind(
        out: BoundedBuilder,
        view: PlacedView,
        kind: LineKind,
    ) {
        val lines = view.projected.polylines.filter { it.kind == kind }
        if (lines.isEmpty()) return
        val attrs =
            if (kind == LineKind.HIDDEN) {
                "stroke-width=\"$HIDDEN_WIDTH\" stroke-dasharray=\"$HIDDEN_DASH\""
            } else {
                "stroke-width=\"$VISIBLE_WIDTH\""
            }
        for (line in lines) {
            out.append("<path $attrs d=\"")
            appendPath(out, line, view)
            out.append("\"/>\n")
        }
    }

    private fun appendPath(
        out: BoundedBuilder,
        line: ProjectedPolyline,
        view: PlacedView,
    ) {
        var i = 0
        while (i < line.xy.size) {
            out.append(if (i == 0) "M" else " L")
            out.append(num(view.offsetX + view.scale * line.xy[i]))
            out.append(" ")
            out.append(num(view.offsetY - view.scale * line.xy[i + 1]))
            i += 2
        }
    }

    /** Three decimals, Locale.ROOT, never `-0` or `-0.000`. */
    internal fun num(v: Double): String {
        require(v.isFinite()) { "non-finite coordinate" }
        var s = String.format(Locale.ROOT, "%.3f", v)
        if (s.startsWith("-") && s.substring(1).all { it == '0' || it == '.' }) {
            s = s.substring(1)
        }
        return s
    }

    private class BoundedBuilder(
        private val max: Int,
    ) {
        private val sb = StringBuilder()

        fun append(s: String) {
            // Output is pure ASCII, so length == bytes.
            require(sb.length.toLong() + s.length <= max) { "drawing SVG exceeds the $max byte limit" }
            sb.append(s)
        }

        override fun toString(): String = sb.toString()
    }
}
