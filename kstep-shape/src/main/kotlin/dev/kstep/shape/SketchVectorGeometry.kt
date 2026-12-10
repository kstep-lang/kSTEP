package dev.kstep.shape

import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.atan2

/** Axis-aligned bounds of drawn geometry, in sketch units (mm). */
internal data class VectorBounds(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double,
) {
    val width: Double get() = maxX - minX
    val height: Double get() = maxY - minY
}

/** Counter-clockwise arc in mathematical orientation: [startDeg] in [0, 360), [spanDeg] in (0, 360). */
internal data class CcwArc(
    val startDeg: Double,
    val endDeg: Double,
    val spanDeg: Double,
)

/**
 * Shared pure helpers of [SketchDxfWriter] and [SketchSvgWriter] (ADR-0136): the guard (the same number checks as the
 * AP242 sketch export, so hostile numbers behave identically), arc angles, true arc extents and locale-independent
 * number formatting. No user text is ever written by either writer.
 */
internal object SketchVectorGeometry {
    /** Decimal places of every written number: 1e-6 mm. */
    const val DECIMALS: Int = 6

    /**
     * Refuses an empty list, too many sketches or curves and every number the AP242 export would refuse. Nothing has
     * been produced when this throws.
     */
    fun check(sketches: List<List<SketchCurve>>) {
        if (sketches.isEmpty()) {
            throw SketchExportException(SketchExportErrorKind.EMPTY, "there is no sketch to export")
        }
        if (sketches.size > Ap242SketchExporter.MAX_SKETCHES) {
            throw SketchExportException(
                SketchExportErrorKind.LIMIT_EXCEEDED,
                "too many sketches: ${sketches.size} (limit ${Ap242SketchExporter.MAX_SKETCHES})",
            )
        }
        val total = sketches.sumOf { it.size.toLong() }
        if (total > Ap242SketchExporter.MAX_TOTAL_CURVES) {
            throw SketchExportException(
                SketchExportErrorKind.LIMIT_EXCEEDED,
                "too many curves over all sketches: $total (limit ${Ap242SketchExporter.MAX_TOTAL_CURVES})",
            )
        }
        sketches.forEachIndexed { index, curves ->
            Ap242SketchGeometry.validate(curves, if (sketches.size > 1) "sketch ${index + 1}: " else "")
        }
    }

    /** Fail-closed refusal of a curve type without a DXF/SVG drawing rule. [typeName] is a code constant, never user text. */
    fun unsupported(typeName: String): Nothing =
        throw SketchExportException(
            SketchExportErrorKind.UNSUPPORTED_ELEMENT,
            "sketch element $typeName is not supported by the DXF/SVG export; nothing was written",
        )

    private fun degrees(
        center: ProfilePoint,
        p: ProfilePoint,
    ): Double = normalize(atan2(p.y - center.y, p.x - center.x) * 180.0 / PI)

    /** [deg] rounded to 1e-6 and mapped into [0, 360). */
    fun normalize(deg: Double): Double {
        var a = deg % 360.0
        if (a < 0.0) a += 360.0
        a = Math.round(a * 1e6) / 1e6
        return if (a >= 360.0) 0.0 else a
    }

    /** The arc as a counter-clockwise one: a clockwise arc is the counter-clockwise arc from its end to its start. */
    fun ccwArc(arc: SketchCurve.Arc): CcwArc {
        val from = if (arc.ccw) arc.start else arc.end
        val to = if (arc.ccw) arc.end else arc.start
        val start = degrees(arc.center, from)
        val end = degrees(arc.center, to)
        var span = end - start
        if (span < 0.0) span += 360.0
        return CcwArc(start, end, span)
    }

    /** True bounds of all [sketches] (arc extremes inside the span count, not only the end points). */
    fun bounds(sketches: List<List<SketchCurve>>): VectorBounds {
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY

        fun add(
            x: Double,
            y: Double,
        ) {
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        for (curves in sketches) {
            for (c in curves) {
                when (c) {
                    is SketchCurve.Line -> {
                        add(c.start.x, c.start.y)
                        add(c.end.x, c.end.y)
                    }
                    is SketchCurve.Circle -> {
                        add(c.center.x - c.radius, c.center.y - c.radius)
                        add(c.center.x + c.radius, c.center.y + c.radius)
                    }
                    is SketchCurve.Arc -> {
                        add(c.start.x, c.start.y)
                        add(c.end.x, c.end.y)
                        val ccw = ccwArc(c)
                        for ((k, dx, dy) in AXIS_DIRECTIONS) {
                            var d = k - ccw.startDeg
                            if (d < 0.0) d += 360.0
                            if (d <= ccw.spanDeg) add(c.center.x + dx * c.radius, c.center.y + dy * c.radius)
                        }
                    }
                }
            }
        }
        return VectorBounds(minX, minY, maxX, maxY)
    }

    private val AXIS_DIRECTIONS =
        listOf(
            Triple(0.0, 1.0, 0.0),
            Triple(90.0, 0.0, 1.0),
            Triple(180.0, -1.0, 0.0),
            Triple(270.0, 0.0, -1.0),
        )

    /**
     * Plain decimal text with at most [DECIMALS] places, trailing zeros removed, `.` as separator whatever the default
     * locale, never scientific notation, never `-0`.
     */
    fun fmt(v: Double): String {
        val d = BigDecimal(v).setScale(DECIMALS, RoundingMode.HALF_UP)
        return if (d.signum() == 0) "0" else d.stripTrailingZeros().toPlainString()
    }
}
