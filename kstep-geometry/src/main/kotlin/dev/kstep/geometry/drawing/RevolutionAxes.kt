package dev.kstep.geometry.drawing

import dev.kstep.geometry.RevolutionFace
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One merged axis of revolution of a part (ADR-0180). `(px, py, pz)` is the reference point on the axis, `(dx, dy, dz)`
 * its canonical unit direction (the first non-zero component is positive) and the axis extends from `p + tMin * d`
 * to `p + tMax * d`. [rMax] is the largest radius of the faces on it. A sphere that lies on no other axis is a
 * standalone sphere: [isSphereOnly], a zero-length extent and the sphere radius as [rMax]. [maxRun] is the longest
 * continuous run of material on the axis in millimetres (the merged face intervals, gaps up to
 * [RevolutionAxes.DIST_TOL_MM] bridged); it is at most `tMax - tMin`, and much shorter when opposite faces were merged.
 */
class RevolutionAxis(
    val px: Double,
    val py: Double,
    val pz: Double,
    val dx: Double,
    val dy: Double,
    val dz: Double,
    val tMin: Double,
    val tMax: Double,
    val rMax: Double,
    val isSphereOnly: Boolean,
    val maxRun: Double = tMax - tMin,
)

/** An automatic centre-line item of one view, in view millimetres (x right, y up). */
sealed class ViewCenterItem {
    /** A centre line along an axis that is parallel to the view plane. */
    class Line(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        /**
         * `null`: not a spoke candidate. Otherwise the axis is perpendicular to a larger host axis it meets (a radial
         * hole) and this is the longest material run on it in view millimetres (ADR-0180 D10).
         */
        val spokeRunMm: Double? = null,
    ) : ViewCenterItem()

    /** A centre mark (cross) at an axis seen end-on; [rMm] is the radius of the feature in view millimetres. */
    class Cross(
        val cx: Double,
        val cy: Double,
        val rMm: Double,
    ) : ViewCenterItem()
}

/**
 * The half-space that a section keeps: points `q` with `(q - point) . removedNormal <= 0` remain (ADR-0176). Used so
 * that an axis in the removed half is not drawn in the section view.
 */
class CutSide(
    val point: DoubleArray,
    val removedNormal: DoubleArray,
) {
    init {
        require(point.size == 3 && removedNormal.size == 3) { "point and normal need three components" }
    }

    internal fun signedDistance(
        x: Double,
        y: Double,
        z: Double,
    ): Double =
        (x - point[0]) * removedNormal[0] + (y - point[1]) * removedNormal[1] + (z - point[2]) * removedNormal[2]
}

/**
 * Builds the axes of revolution of a part from the faces the native bridge reports and projects them into a view
 * (ADR-0180). OCCT-free.
 *
 * Tolerances: faces whose axes differ by at most [DIR_TOL] (the norm of the cross product of the unit directions, about
 * 0.006 degrees) and whose lines are at most [DIST_TOL_MM] apart are coaxial and merged. Only faces with a long enough
 * arc count: a cylinder or cone must span at least [MIN_ARC] (half a turn), a torus the full turn up to [FULL_TORUS],
 * so a fillet (quarter arc) never produces an axis.
 */
object RevolutionAxes {
    const val MAX_AXES: Int = 256
    const val DIR_TOL: Double = 1e-4
    const val DIST_TOL_MM: Double = 0.01
    const val MIN_ARC: Double = PI
    const val FULL_TORUS: Double = 2 * PI - 1e-3

    /** Angular slack so that a half face from the kernel (pi minus rounding) still counts as half. */
    private const val ARC_EPS = 1e-6

    /** `sin` and `cos` of one degree: an axis within a degree of the view plane is a line, within a degree of the normal a cross. */
    const val LINE_SIN: Double = 0.01745240643728351
    const val CROSS_COS: Double = 0.9998476951563913

    /** How far an axis may miss the host axis, and how far its ends may stick out of the host radius, to count as radial. */
    const val SPOKE_HOST_TOL_MM: Double = DIST_TOL_MM

    private class Acc(
        val px: Double,
        val py: Double,
        val pz: Double,
        val dx: Double,
        val dy: Double,
        val dz: Double,
    ) {
        var tMin = Double.POSITIVE_INFINITY
        var tMax = Double.NEGATIVE_INFINITY
        var rMax = 0.0
        var sphereOnly = false
        val runs = ArrayList<DoubleArray>()

        /** Longest continuous merged interval of [runs]; gaps up to [DIST_TOL_MM] are bridged. */
        fun maxRun(): Double {
            if (runs.isEmpty()) return 0.0
            val sorted = runs.sortedBy { it[0] }
            var best = 0.0
            var curLo = sorted[0][0]
            var curHi = sorted[0][1]
            for (i in 1 until sorted.size) {
                val r = sorted[i]
                if (r[0] <= curHi + DIST_TOL_MM) {
                    curHi = max(curHi, r[1])
                } else {
                    best = max(best, curHi - curLo)
                    curLo = r[0]
                    curHi = r[1]
                }
            }
            return max(best, curHi - curLo)
        }
    }

    fun build(faces: List<RevolutionFace>): List<RevolutionAxis> {
        val axes = ArrayList<Acc>()
        val spheres = ArrayList<RevolutionFace>()
        for (f in faces) {
            if (!(f.px.isFinite() && f.py.isFinite() && f.pz.isFinite() && f.uSpan.isFinite())) continue
            if (!(f.rMax.isFinite() && f.axMin.isFinite() && f.axMax.isFinite() && f.rMin.isFinite())) continue
            when (f.kind) {
                RevolutionFace.CYLINDER, RevolutionFace.CONE -> if (f.uSpan < MIN_ARC - ARC_EPS) continue
                RevolutionFace.TORUS -> if (f.uSpan < FULL_TORUS) continue
                RevolutionFace.SPHERE -> {
                    if (f.uSpan < MIN_ARC - ARC_EPS) continue
                    spheres += f
                    continue
                }
                else -> continue
            }
            val norm = sqrt(f.dx * f.dx + f.dy * f.dy + f.dz * f.dz)
            if (!norm.isFinite() || norm < 1e-12) continue
            var dx = f.dx / norm
            var dy = f.dy / norm
            var dz = f.dz / norm
            var lo = f.axMin
            var hi = f.axMax
            if (flipNeeded(dx, dy, dz)) {
                dx = -dx
                dy = -dy
                dz = -dz
                lo = -f.axMax
                hi = -f.axMin
            }
            val acc =
                axes.firstOrNull { coaxial(it, f.px, f.py, f.pz, dx, dy, dz) }
                    ?: Acc(f.px, f.py, f.pz, dx, dy, dz).also {
                        axes += it
                    }
            val shift = (f.px - acc.px) * acc.dx + (f.py - acc.py) * acc.dy + (f.pz - acc.pz) * acc.dz
            acc.tMin = min(acc.tMin, lo + shift)
            acc.tMax = max(acc.tMax, hi + shift)
            acc.rMax = max(acc.rMax, f.rMax)
            acc.runs += doubleArrayOf(lo + shift, hi + shift)
        }
        // Spheres last: a sphere on an existing axis only extends it, otherwise it stands alone.
        val standalone = ArrayList<Acc>()
        for (s in spheres) {
            val onAxis = axes.firstOrNull { distanceToLine(it, s.px, s.py, s.pz) <= DIST_TOL_MM }
            if (onAxis != null) {
                val t = (s.px - onAxis.px) * onAxis.dx + (s.py - onAxis.py) * onAxis.dy + (s.pz - onAxis.pz) * onAxis.dz
                onAxis.tMin = min(onAxis.tMin, t - s.rMax)
                onAxis.tMax = max(onAxis.tMax, t + s.rMax)
                onAxis.rMax = max(onAxis.rMax, s.rMax)
                onAxis.runs += doubleArrayOf(t - s.rMax, t + s.rMax)
                continue
            }
            val same =
                standalone.firstOrNull {
                    abs(it.px - s.px) <= DIST_TOL_MM &&
                        abs(it.py - s.py) <= DIST_TOL_MM &&
                        abs(it.pz - s.pz) <= DIST_TOL_MM
                }
            if (same != null) {
                same.rMax = max(same.rMax, s.rMax)
            } else {
                standalone +=
                    Acc(s.px, s.py, s.pz, 0.0, 0.0, 1.0).also {
                        it.tMin = 0.0
                        it.tMax = 0.0
                        it.rMax = s.rMax
                        it.sphereOnly = true
                    }
            }
        }
        return (axes + standalone)
            .filter { it.tMin.isFinite() && it.tMax.isFinite() }
            .take(MAX_AXES)
            .map {
                RevolutionAxis(
                    it.px,
                    it.py,
                    it.pz,
                    it.dx,
                    it.dy,
                    it.dz,
                    it.tMin,
                    it.tMax,
                    it.rMax,
                    it.sphereOnly,
                    if (it.sphereOnly) 0.0 else it.maxRun(),
                )
            }
    }

    /**
     * The centre-line items of [axes] in the view [direction]. An axis within one degree of the view plane gives a
     * [ViewCenterItem.Line], one within one degree of the view normal a [ViewCenterItem.Cross], anything between
     * (oblique) nothing. A standalone sphere gives a cross in every orthographic view. The isometric view never gets
     * items. With [cut] (the section view) only axes that have material on the kept side count.
     */
    fun inView(
        axes: List<RevolutionAxis>,
        direction: ViewDirection,
        cut: CutSide? = null,
    ): List<ViewCenterItem> {
        val n = direction.normal
        if (!n.any { abs(abs(it) - 1.0) < 1e-6 }) return emptyList()
        val xa = direction.xAxis
        val ya = direction.yAxis()
        val result = ArrayList<ViewCenterItem>()

        fun px(
            x: Double,
            y: Double,
            z: Double,
        ) = x * xa[0] + y * xa[1] + z * xa[2]

        fun py(
            x: Double,
            y: Double,
            z: Double,
        ) = x * ya[0] + y * ya[1] + z * ya[2]
        for (a in axes) {
            if (a.isSphereOnly) {
                if (cut != null && cut.signedDistance(a.px, a.py, a.pz) > DIST_TOL_MM) continue
                addCross(result, px(a.px, a.py, a.pz), py(a.px, a.py, a.pz), a.rMax)
                continue
            }
            val an = abs(a.dx * n[0] + a.dy * n[1] + a.dz * n[2])
            val x1 = a.px + a.tMin * a.dx
            val y1 = a.py + a.tMin * a.dy
            val z1 = a.pz + a.tMin * a.dz
            val x2 = a.px + a.tMax * a.dx
            val y2 = a.py + a.tMax * a.dy
            val z2 = a.pz + a.tMax * a.dz
            when {
                an <= LINE_SIN -> {
                    if (cut != null &&
                        max(cut.signedDistance(x1, y1, z1), cut.signedDistance(x2, y2, z2)) > DIST_TOL_MM
                    ) {
                        continue
                    }
                    addLine(
                        result,
                        px(x1, y1, z1),
                        py(x1, y1, z1),
                        px(x2, y2, z2),
                        py(x2, y2, z2),
                        spokeRun(a, axes),
                    )
                }
                an >= CROSS_COS -> {
                    if (cut != null &&
                        min(cut.signedDistance(x1, y1, z1), cut.signedDistance(x2, y2, z2)) > DIST_TOL_MM
                    ) {
                        continue
                    }
                    addCross(result, px(a.px, a.py, a.pz), py(a.px, a.py, a.pz), a.rMax)
                }
                else -> Unit
            }
        }
        return result
    }

    private fun addLine(
        into: MutableList<ViewCenterItem>,
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        spokeRunMm: Double? = null,
    ) {
        if (!(x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite())) return
        val dup =
            into.any {
                it is ViewCenterItem.Line &&
                    (
                        (close(it.x1, x1) && close(it.y1, y1) && close(it.x2, x2) && close(it.y2, y2)) ||
                            (close(it.x1, x2) && close(it.y1, y2) && close(it.x2, x1) && close(it.y2, y1))
                    )
            }
        if (!dup) into += ViewCenterItem.Line(x1, y1, x2, y2, spokeRunMm)
    }

    /**
     * The longest material run of [a] when it is a radial spoke, otherwise `null` (ADR-0180 D10). A spoke is an axis
     * perpendicular (within a degree) to a host axis of larger radius that it intersects (within [SPOKE_HOST_TOL_MM])
     * and whose end points both lie inside the host radius: the axis of a hole through a tube wall. Its extent spans
     * the empty bore, so only [RevolutionAxis.maxRun] says how much material there really is. The first host decides.
     */
    private fun spokeRun(
        a: RevolutionAxis,
        axes: List<RevolutionAxis>,
    ): Double? {
        val ax1 = a.px + a.tMin * a.dx
        val ay1 = a.py + a.tMin * a.dy
        val az1 = a.pz + a.tMin * a.dz
        val ax2 = a.px + a.tMax * a.dx
        val ay2 = a.py + a.tMax * a.dy
        val az2 = a.pz + a.tMax * a.dz
        for (h in axes) {
            if (h === a || h.isSphereOnly || h.rMax <= a.rMax + SPOKE_HOST_TOL_MM) continue
            if (abs(a.dx * h.dx + a.dy * h.dy + a.dz * h.dz) > LINE_SIN) continue
            val cx = a.dy * h.dz - a.dz * h.dy
            val cy = a.dz * h.dx - a.dx * h.dz
            val cz = a.dx * h.dy - a.dy * h.dx
            val cn = sqrt(cx * cx + cy * cy + cz * cz)
            if (cn < 1e-9) continue
            val gap = abs((a.px - h.px) * cx + (a.py - h.py) * cy + (a.pz - h.pz) * cz) / cn
            if (!gap.isFinite() || gap > SPOKE_HOST_TOL_MM) continue
            val limit = h.rMax + SPOKE_HOST_TOL_MM
            if (lineDistance(h.px, h.py, h.pz, h.dx, h.dy, h.dz, ax1, ay1, az1) > limit) continue
            if (lineDistance(h.px, h.py, h.pz, h.dx, h.dy, h.dz, ax2, ay2, az2) > limit) continue
            return a.maxRun
        }
        return null
    }

    private fun addCross(
        into: MutableList<ViewCenterItem>,
        cx: Double,
        cy: Double,
        r: Double,
    ) {
        if (!(cx.isFinite() && cy.isFinite() && r.isFinite())) return
        val dup = into.any { it is ViewCenterItem.Cross && close(it.cx, cx) && close(it.cy, cy) && close(it.rMm, r) }
        if (!dup) into += ViewCenterItem.Cross(cx, cy, r)
    }

    private fun close(
        a: Double,
        b: Double,
    ) = abs(a - b) <= 1e-6

    private fun flipNeeded(
        dx: Double,
        dy: Double,
        dz: Double,
    ): Boolean {
        for (c in doubleArrayOf(dx, dy, dz)) {
            if (abs(c) > 1e-9) return c < 0
        }
        return false
    }

    private fun coaxial(
        a: Acc,
        px: Double,
        py: Double,
        pz: Double,
        dx: Double,
        dy: Double,
        dz: Double,
    ): Boolean {
        val cx = a.dy * dz - a.dz * dy
        val cy = a.dz * dx - a.dx * dz
        val cz = a.dx * dy - a.dy * dx
        if (sqrt(cx * cx + cy * cy + cz * cz) > DIR_TOL) return false
        return distanceToLine(a, px, py, pz) <= DIST_TOL_MM
    }

    private fun lineDistance(
        px: Double,
        py: Double,
        pz: Double,
        dx: Double,
        dy: Double,
        dz: Double,
        x: Double,
        y: Double,
        z: Double,
    ): Double {
        val vx = x - px
        val vy = y - py
        val vz = z - pz
        val cx = vy * dz - vz * dy
        val cy = vz * dx - vx * dz
        val cz = vx * dy - vy * dx
        return sqrt(cx * cx + cy * cy + cz * cz)
    }

    private fun distanceToLine(
        a: Acc,
        x: Double,
        y: Double,
        z: Double,
    ): Double {
        val vx = x - a.px
        val vy = y - a.py
        val vz = z - a.pz
        val cx = vy * a.dz - vz * a.dy
        val cy = vz * a.dx - vx * a.dz
        val cz = vx * a.dy - vy * a.dx
        return sqrt(cx * cx + cy * cy + cz * cz)
    }
}
