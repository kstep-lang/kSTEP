package dev.kstep.geometry

/**
 * The axis of one analytic surface of revolution, as the native bridge reports it (ADR-0180). [kind] is 1 cylinder,
 * 2 cone, 3 sphere, 4 torus. `(px, py, pz)` is a point on the axis, `(dx, dy, dz)` its direction; the face spans the
 * axial range `[axMin, axMax]` measured from that point along the direction, the radius range `[rMin, rMax]` and
 * [uSpan] radians around the axis (at most 2 pi).
 */
data class RevolutionFace(
    val kind: Int,
    val px: Double,
    val py: Double,
    val pz: Double,
    val dx: Double,
    val dy: Double,
    val dz: Double,
    val rMin: Double,
    val rMax: Double,
    val uSpan: Double,
    val axMin: Double,
    val axMax: Double,
) {
    companion object {
        const val CYLINDER: Int = 1
        const val CONE: Int = 2
        const val SPHERE: Int = 3
        const val TORUS: Int = 4
    }
}
