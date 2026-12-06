package dev.kstep.geometry

import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3

/*
 * Value types of the Welle-Q2 face operations (ADR-0040): pocket / hole from a face, draft, thicken.
 *
 * Pocket profiles live in the LOCAL coordinate system of the target face: origin = the centroid of the face, N = the
 * outward normal, U = global +X projected into the face plane (global +Y when the normal is parallel to X), V = N x U.
 * Profile coordinates (u, v) are relative to that origin.
 */

/** The 2D contour of a pocket, in the local coordinate system of the target face (see the file comment). */
sealed interface PocketProfile {
    /**
     * A rectangle of [width] by [length] centred on ([u], [v]), turned by [rotationDegrees] counter-clockwise from U
     * towards V about its centre (ADR-0111; 0 = [width] along U, [length] along V). The range is
     * +/-[OcctKernel.MAX_POCKET_ROTATION_DEGREES].
     *
     * Public contract: corner i is `(u, v) + R(rotation) * c_i` with c_0 = (-width/2, -length/2),
     * c_1 = (+width/2, -length/2), c_2 = (+width/2, +length/2), c_3 = (-width/2, +length/2), so corner and wall
     * indices of the pocket names turn with the rectangle.
     */
    data class Rectangle(
        val width: Double,
        val length: Double,
        val u: Double = 0.0,
        val v: Double = 0.0,
        val rotationDegrees: Double = 0.0,
    ) : PocketProfile

    /** A circle of [diameter] centred on ([u], [v]); a blind or through [PocketDepth] makes it a hole. */
    data class Circle(
        val diameter: Double,
        val u: Double = 0.0,
        val v: Double = 0.0,
    ) : PocketProfile

    /** A simple (non-self-intersecting) polygon of (u, v) points, 3 to [OcctKernel.MAX_POCKET_PROFILE_POINTS]. */
    data class Polygon(
        val points: List<ProfilePoint>,
    ) : PocketProfile
}

/** How deep a pocket goes. */
sealed interface PocketDepth {
    /** A blind pocket of [depth] (> 0) below the face; it must be shallower than the body is thick. */
    data class Blind(
        val depth: Double,
    ) : PocketDepth

    /** Cuts through the whole body along the face normal. */
    data object Through : PocketDepth
}

/** How the profile of a pocket relates to the boundary of its face (ADR-0111). */
enum class PocketBoundary {
    /** The profile lies strictly inside the face; touching or crossing the boundary is an error (ADR-0040). */
    INSIDE,

    /**
     * An open pocket (step, slot, notch): the profile crosses the boundary of the face transversally, and its parts
     * outside the face may only cut air. A profile completely inside the face is an error. Touching the boundary,
     * running along it, passing within [OcctKernel.MIN_OPEN_POCKET_FEATURE] of a face corner and features smaller
     * than that are errors.
     */
    OPEN,
}

/**
 * The neutral plane of a draft: the plane through [origin] perpendicular to [pullDirection]. Faces keep their size on
 * this plane; a positive draft angle narrows the material along [pullDirection] (ADR-0040, D1).
 */
data class NeutralPlane(
    val origin: Point3,
    val pullDirection: Direction3,
)
