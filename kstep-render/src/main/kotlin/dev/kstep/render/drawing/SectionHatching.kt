package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingLimits
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Parallel-line hatching of cut faces (ADR-0176). Lines run at 45 degrees (rising from lower left to upper right on the
 * y-down sheet) with a spacing fixed on the SHEET, so the density does not change with the drawing scale. A scanline
 * algorithm with the even-odd rule: holes stay empty, the output is deterministic, and the scanlines are anchored at the
 * sheet origin so adjacent faces hatch in register.
 *
 * The values are our own choices guided by ISO 128-50 as far as known without the standard text.
 */
object SectionHatching {
    const val ANGLE_DEG: Double = 45.0
    const val SHEET_SPACING_MM: Double = 2.5
    const val MIN_SPACING_MM: Double = 0.7
    const val SMALL_FACE_MM: Double = 10.0
    const val LINE_W: Double = 0.25

    /** [SHEET_SPACING_MM], reduced for a face whose smaller sheet extent is below [SMALL_FACE_MM] (at least [MIN_SPACING_MM]). */
    fun spacingFor(minExtentSheetMm: Double): Double =
        if (!(minExtentSheetMm < SMALL_FACE_MM)) {
            SHEET_SPACING_MM
        } else {
            max(MIN_SPACING_MM, min(SHEET_SPACING_MM, minExtentSheetMm / 4.0))
        }

    /**
     * Hatches one face. [loops] are x/y pairs in sheet coordinates (y down), closed implicitly; [spacing] is the
     * perpendicular distance of the lines in sheet mm. Returns segments `(x1, y1, x2, y2)` ordered by scanline, then by
     * position.
     *
     * @throws IllegalArgumentException if more than [maxSegments] segments would result, the spacing is invalid, or
     *   (numerically) a scanline crosses the boundary an odd number of times.
     */
    fun hatch(
        loops: List<DoubleArray>,
        spacing: Double,
        maxSegments: Int = DrawingLimits.MAX_HATCH_SEGMENTS,
    ): List<DoubleArray> {
        require(spacing.isFinite() && spacing > 0.0) { "hatch spacing must be finite and > 0" }
        require(maxSegments >= 1) { "maxSegments must be >= 1" }
        if (loops.isEmpty()) return emptyList()
        val step = spacing * sqrt(2.0)
        var cLo = Double.POSITIVE_INFINITY
        var cHi = Double.NEGATIVE_INFINITY
        for (l in loops) {
            require(l.size >= 6 && l.size % 2 == 0) { "a hatch loop needs at least three points" }
            var i = 0
            while (i < l.size) {
                require(l[i].isFinite() && l[i + 1].isFinite()) { "non-finite hatch coordinate" }
                val c = l[i] + l[i + 1]
                cLo = min(cLo, c)
                cHi = max(cHi, c)
                i += 2
            }
        }
        val kLoD = floor(cLo / step)
        val kHiD = floor(cHi / step)
        require(kHiD - kLoD < maxSegments.toDouble()) { "hatch would need more than $maxSegments lines" }
        val kLo = kLoD.toLong()
        val n = (kHiD - kLoD).toInt() + 1
        val crossings = Array(n) { ArrayList<Double>(4) }
        var total = 0L
        val maxCrossings = 2L * maxSegments + 2
        for (l in loops) {
            val pts = l.size / 2
            for (i in 0 until pts) {
                val j = (i + 1) % pts
                val x1 = l[2 * i]
                val y1 = l[2 * i + 1]
                val x2 = l[2 * j]
                val y2 = l[2 * j + 1]
                val c1 = x1 + y1
                val c2 = x2 + y2
                if (c1 == c2) continue
                val t1 = x1 - y1
                val t2 = x2 - y2
                val lo = min(c1, c2)
                val hi = max(c1, c2)
                // half-open: lo <= c < hi
                var k = ceilDiv(lo, step)
                while (k * step < hi) {
                    val c = k * step
                    if (c >= lo) {
                        total++
                        require(total <= maxCrossings) { "hatch would need more than $maxSegments lines" }
                        crossings[(k - kLo).toInt()] += t1 + (c - c1) / (c2 - c1) * (t2 - t1)
                    }
                    k++
                }
            }
        }
        val out = ArrayList<DoubleArray>()
        for (idx in 0 until n) {
            val ts = crossings[idx]
            if (ts.isEmpty()) continue
            require(ts.size % 2 == 0) { "hatch scanline crosses the boundary an odd number of times" }
            ts.sort()
            val c = (kLo + idx) * step
            var p = 0
            while (p < ts.size) {
                val ta = ts[p]
                val tb = ts[p + 1]
                p += 2
                if (tb - ta <= 1e-9) continue
                require(out.size < maxSegments) { "hatch would need more than $maxSegments lines" }
                out += doubleArrayOf((c + ta) / 2, (c - ta) / 2, (c + tb) / 2, (c - tb) / 2)
            }
        }
        return out
    }

    private fun ceilDiv(
        v: Double,
        step: Double,
    ): Long = Math.ceil(v / step).toLong()
}
