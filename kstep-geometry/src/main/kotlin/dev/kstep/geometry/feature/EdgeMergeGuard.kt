package dev.kstep.geometry.feature

import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.Point3
import kotlin.math.max
import kotlin.math.sqrt

/**
 * ADR-0160: decides whether a result edge that a followed edge shares with a foreign input edge really is a merge,
 * i.e. reaches beyond the followed edges, or merely coincides with them (common at flush operands, and harmless).
 * Pure and OCCT-free.
 *
 * The result edge is a merge if its kind differs from a followed edge's, if it is longer than the followed edges
 * together, or (lines) if one of its ends lies on none of the followed segments. NOT detected: a followed curve that
 * the operation trims and at the same time extends by a shorter foreign piece (lines are caught by the end check).
 */
internal object EdgeMergeGuard {
    const val ABS_TOL = 1e-6

    /**
     * True if [image] reaches beyond the [followed] edges that claim it. [tol] is absolute for distances and relative
     * to `max(1, length)` for lengths. Fails closed (true) with no followed edge or a non-finite length.
     */
    fun extendsBeyond(
        image: EdgeInfo,
        followed: List<EdgeInfo>,
        tol: Double = ABS_TOL,
    ): Boolean {
        if (followed.isEmpty() || followed.any { it.kind != image.kind }) return true
        val limit = followed.sumOf { it.length } + tol * max(1.0, image.length)
        // Negated on purpose: a NaN length counts as a merge.
        if (!(image.length <= limit)) return true
        if (image.kind != EdgeKind.LINE) return false
        return listOf(image.start, image.end).any { point ->
            followed.none { distanceToSegment(point, it.start, it.end) <= tol }
        }
    }

    private fun distanceToSegment(
        p: Point3,
        a: Point3,
        b: Point3,
    ): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val dz = b.z - a.z
        val squared = dx * dx + dy * dy + dz * dz
        val t =
            if (squared > 0.0) {
                (((p.x - a.x) * dx + (p.y - a.y) * dy + (p.z - a.z) * dz) / squared).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
        val ex = p.x - a.x - t * dx
        val ey = p.y - a.y - t * dy
        val ez = p.z - a.z - t * dz
        return sqrt(ex * ex + ey * ey + ez * ez)
    }
}
