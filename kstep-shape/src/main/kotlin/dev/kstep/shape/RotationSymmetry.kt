package dev.kstep.shape

import dev.kstep.geometry.RevolutionFace

private const val DIRECTION_TOLERANCE = 1e-9
private const val OFFSET_TOLERANCE_MM = 1e-7

/**
 * Proves that a body is invariant under every rotation about one line (ADR-0219), from the carrier surfaces of its
 * faces alone: the union of the carriers is then invariant, the rotation group is connected, so it maps every connected
 * component of the complement onto itself, and the body is the closure of a union of such components. Fail closed:
 * `false` for anything that is not a plane perpendicular to the line, a coaxial cylinder, cone or torus, or a sphere
 * with its centre on the line, and whenever not every face was described. Experimental until 1.0.
 */
object RotationSymmetry {
    fun isProven(
        planeNormals: List<Vec3>,
        revolution: List<RevolutionFace>,
        faceCount: Int,
        axisPoint: Vec3,
        axis: Vec3,
    ): Boolean {
        if (faceCount <= 0 || planeNormals.size + revolution.size != faceCount) return false
        val length = axis.norm()
        if (!(length > 0.0) || !length.isFinite()) return false
        val unit = axis * (1.0 / length)

        fun parallel(direction: Vec3): Boolean {
            val size = direction.norm()
            return size > 0.0 && (direction cross unit).norm() / size <= DIRECTION_TOLERANCE
        }

        fun onAxis(point: Vec3): Boolean = ((point - axisPoint) cross unit).norm() <= OFFSET_TOLERANCE_MM

        return planeNormals.all { parallel(it) } &&
            revolution.all { face ->
                val point = Vec3(face.px, face.py, face.pz)
                onAxis(point) &&
                    (face.kind == RevolutionFace.SPHERE || parallel(Vec3(face.dx, face.dy, face.dz)))
            }
    }
}
