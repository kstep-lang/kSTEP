package dev.kstep.geometry

import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3

/*
 * Value types of the Welle-Q2 face operations (ADR-0040): pocket / hole from a face, draft, thicken.
 *
 * Pocket profiles live in the LOCAL coordinate system of the target face: origin = the centroid of the face, N = the
 * outward normal, U = global +X projected into the face plane (global +Y when the normal is parallel to X), V = N x U.
 * Profile coordinates (u, v) are relative to that origin.
 *
 * On a convex cylindrical, conical or spherical face (Welle L4b, ADR-0135) the frame is anchored differently: the origin
 * is the point of the face at the middle of its UV bounds (opposite the seam of a closed face; the centroid of a full
 * cylinder lies on its axis, not on the face), N is the outward normal there, U and V follow the same rule in the
 * TANGENT plane at that point. The profile lies in that plane and is projected along -N onto the face; a blind depth is
 * measured from the tangent plane along -N, so the floor is flat; the pocket is deepest (the full depth) at the
 * reference point and shallower by the sag of the face towards the far edges of the profile. Read the frame with [OcctKernel.pocketFrame].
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

/** The kind of surface a pocket frame was computed on (ADR-0135). */
enum class PocketSurfaceKind {
    /** A planar face; the frame origin is the face centroid (ADR-0040). */
    PLANE,

    /** A convex cylindrical face; the frame origin is the UV middle of the face. */
    CYLINDER,

    /** A convex conical face; the frame origin is the UV middle of the face. */
    CONE,

    /** A convex spherical face; the frame origin is the UV middle of the face. */
    SPHERE,
}

/**
 * The local coordinate system of a pocket on one face (ADR-0040 for planes, ADR-0135 for curved faces): profile point
 * (u, v) lies at `origin + u * u + v * v` in the tangent plane at [origin], and a depth `d` goes `d` along `-normal`.
 */
data class PocketFrame(
    val origin: Point3,
    val normal: Direction3,
    val u: Direction3,
    val v: Direction3,
    val surface: PocketSurfaceKind,
)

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
