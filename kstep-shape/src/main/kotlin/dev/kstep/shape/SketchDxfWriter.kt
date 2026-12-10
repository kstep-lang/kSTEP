package dev.kstep.shape

import dev.kstep.sketch.SketchCurve

/**
 * Writes the curves of one or several solved sketches as an ASCII DXF R12 drawing (`AC1009`, ADR-0136): lines,
 * circles and arcs on the plane z = 0, in millimetres (R12 has no unit field; `$INSUNITS 4` is added for readers that
 * honour it). Every sketch is one layer `SKETCH_<n>` (1-based, generated, never user text). Arcs are always written
 * counter-clockwise: a clockwise sketch arc swaps its start and end. Numbers have at most six decimals (1e-6 mm),
 * `.` as separator and never an exponent. Construction geometry never reaches here. Pure Kotlin, deterministic,
 * `\r\n` line ends, ASCII only.
 */
object SketchDxfWriter {
    private const val EOL = "\r\n"

    /** @throws SketchExportException for numbers or counts that must not be written; nothing is produced then. */
    fun write(sketches: List<List<SketchCurve>>): String {
        SketchVectorGeometry.check(sketches)
        val out = StringBuilder()

        fun pair(
            code: Int,
            value: String,
        ) {
            out
                .append(code)
                .append(EOL)
                .append(value)
                .append(EOL)
        }

        fun num(
            code: Int,
            v: Double,
        ) = pair(code, SketchVectorGeometry.fmt(v))

        fun entity(
            type: String,
            layer: String,
        ) {
            pair(0, type)
            pair(8, layer)
        }
        pair(0, "SECTION")
        pair(2, "HEADER")
        pair(9, "\$ACADVER")
        pair(1, "AC1009")
        pair(9, "\$INSUNITS")
        pair(70, "4")
        pair(0, "ENDSEC")

        pair(0, "SECTION")
        pair(2, "TABLES")
        pair(0, "TABLE")
        pair(2, "LTYPE")
        pair(70, "1")
        pair(0, "LTYPE")
        pair(2, "CONTINUOUS")
        pair(70, "0")
        pair(3, "Solid line")
        pair(72, "65")
        pair(73, "0")
        pair(40, "0")
        pair(0, "ENDTAB")
        pair(0, "TABLE")
        pair(2, "LAYER")
        pair(70, (sketches.size + 1).toString())
        for (layer in listOf("0") + sketches.indices.map { layerName(it) }) {
            pair(0, "LAYER")
            pair(2, layer)
            pair(70, "0")
            pair(62, "7")
            pair(6, "CONTINUOUS")
        }
        pair(0, "ENDTAB")
        pair(0, "ENDSEC")

        pair(0, "SECTION")
        pair(2, "ENTITIES")
        sketches.forEachIndexed { index, curves ->
            val layer = layerName(index)
            for (c in curves) {
                when (c) {
                    is SketchCurve.Line -> {
                        entity("LINE", layer)
                        num(10, c.start.x)
                        num(20, c.start.y)
                        num(30, 0.0)
                        num(11, c.end.x)
                        num(21, c.end.y)
                        num(31, 0.0)
                    }
                    is SketchCurve.Circle -> {
                        entity("CIRCLE", layer)
                        num(10, c.center.x)
                        num(20, c.center.y)
                        num(30, 0.0)
                        num(40, c.radius)
                    }
                    is SketchCurve.Arc -> {
                        val ccw = SketchVectorGeometry.ccwArc(c)
                        entity("ARC", layer)
                        num(10, c.center.x)
                        num(20, c.center.y)
                        num(30, 0.0)
                        num(40, c.radius)
                        num(50, ccw.startDeg)
                        num(51, ccw.endDeg)
                    }
                }
            }
        }
        pair(0, "ENDSEC")
        pair(0, "EOF")
        return out.toString()
    }

    /** Convenience for the registered sketches of a script model. */
    fun writeAssignments(sketches: List<SketchAssignment>): String = write(sketches.map { it.curves })

    /** `SKETCH_<n>` for the zero-based [index]: ASCII `[A-Z0-9_]` only. */
    internal fun layerName(index: Int): String = "SKETCH_${index + 1}"
}
