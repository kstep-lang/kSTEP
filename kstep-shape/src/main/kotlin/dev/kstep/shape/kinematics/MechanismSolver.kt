package dev.kstep.shape.kinematics

import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Rotation
import dev.kstep.shape.Vec3
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.max

private const val RANGE_TOLERANCE = 1e-9
private const val FULL_TURN = 360.0

/** The requested value of one joint: millimetres for a prismatic joint, else degrees. Experimental until 1.0. */
data class JointPosition(
    val jointId: String,
    val value: Double,
)

/** One solved position of a [mechanism] (ADR-0218). Experimental until 1.0. */
class SolvedPosition internal constructor(
    val mechanism: Mechanism,
    val requested: JointPosition,
    /** The values of all joints, in declaration order. */
    val values: Map<String, Double>,
    private val motions: IdentityHashMap<Link, RigidPlacement>,
    /** The joints whose value must not be shown (ADR-0218 D14); [values] still holds them for the geometry. */
    val withheld: Set<String> = emptySet(),
) {
    /** The motion of [link] against the reference position, in the coordinates of the assembly. */
    fun motionOf(link: Link): RigidPlacement =
        motions[link] ?: kinematicsError(
            KStepKinematicsCodes.UNKNOWN_JOINT,
            "link '${shownName(link.name)}' does not belong to mechanism '${shownName(mechanism.name)}'",
        )
}

/** Solves one position of a mechanism, exactly and without iteration (ADR-0218). Experimental until 1.0. */
object MechanismSolver {
    /**
     * The position with [position] on one joint and every other independent joint at 0. With [withholdOthers] the
     * values of all joints except the requested one are marked as [SolvedPosition.withheld] and a range message does
     * not show a converted value.
     *
     * @throws KinematicsException for an unknown joint and for a value of any joint outside its range.
     */
    fun solve(
        mechanism: Mechanism,
        position: JointPosition,
        withholdOthers: Boolean = false,
    ): SolvedPosition {
        val joint =
            mechanism.joints.firstOrNull { it.id == position.jointId }
                ?: kinematicsError(
                    KStepKinematicsCodes.UNKNOWN_JOINT,
                    "mechanism '${shownName(mechanism.name)}' has no joint '${shownName(position.jointId)}'",
                )
        val requested = JointPosition(joint.id, position.value + 0.0)
        if (!requested.value.isFinite()) {
            kinematicsError(KStepKinematicsCodes.OUT_OF_RANGE, "joint '${joint.id}': the value must be finite")
        }
        val values = IdentityHashMap<Joint, Double>()
        mechanism.joints.forEach { values[it] = 0.0 }
        mechanism.couplings.firstOrNull { it.contains(joint) }?.let { couple(it, joint, requested.value, values) }
        values[joint] = requested.value
        requireRanges(mechanism, joint, requested.value, values, withholdOthers)
        val ordered = LinkedHashMap<String, Double>()
        mechanism.joints.forEach { ordered[it.id] = values.getValue(it) }
        val withheld = if (withholdOthers) ordered.keys.filterTo(LinkedHashSet()) { it != joint.id } else emptySet()
        return SolvedPosition(mechanism, requested, ordered, motions(mechanism, values), withheld)
    }

    /** The value of every joint that moves with [joint], per unit of [joint] (ADR-0219); identity keys. */
    internal fun ratios(
        mechanism: Mechanism,
        joint: Joint,
    ): Map<Joint, Double> {
        val values = IdentityHashMap<Joint, Double>()
        mechanism.couplings.firstOrNull { it.contains(joint) }?.let { couple(it, joint, 1.0, values) }
        values[joint] = 1.0
        return values
    }

    private fun couple(
        coupling: ScrewCoupling,
        joint: Joint,
        value: Double,
        values: IdentityHashMap<Joint, Double>,
    ) {
        val pitch = requireNotNull(coupling.screw.pitchMm)
        val s: Double
        val phi: Double
        if (joint === coupling.prismatic) {
            s = value * coupling.sigmaP
            phi = -FULL_TURN * s / pitch
        } else {
            phi = value * if (joint === coupling.revolute) coupling.sigmaR else coupling.sigmaS
            s = -pitch * phi / FULL_TURN
        }
        values[coupling.prismatic] = s * coupling.sigmaP + 0.0
        values[coupling.revolute] = phi * coupling.sigmaR + 0.0
        values[coupling.screw] = phi * coupling.sigmaS + 0.0
    }

    private fun requireRanges(
        mechanism: Mechanism,
        requestedJoint: Joint,
        requestedValue: Double,
        values: IdentityHashMap<Joint, Double>,
        withholdOthers: Boolean,
    ) {
        for (joint in mechanism.joints) {
            val value = values.getValue(joint)
            val exact = joint === requestedJoint
            val limit = implicitLimit(joint.kind)
            val range = joint.range ?: -limit..limit
            val low = range.start - if (exact) 0.0 else tolerance(range.start)
            val high = range.endInclusive + if (exact) 0.0 else tolerance(range.endInclusive)
            if (value >= low && value <= high) continue
            val cause =
                if (exact) "" else " (from ${requestedJoint.id} = $requestedValue ${requestedJoint.kind.unit})"
            kinematicsError(
                KStepKinematicsCodes.OUT_OF_RANGE,
                "joint '${joint.id}' would be at ${if (withholdOthers && !exact) "(withheld)" else value} " +
                    "${joint.kind.unit}$cause, " +
                    "outside ${range.start}..${range.endInclusive} ${joint.kind.unit}",
            )
        }
    }

    private fun tolerance(bound: Double): Double = RANGE_TOLERANCE * max(1.0, abs(bound))

    // Breadth first from ground; forward M_to = M_from . J(q), backward M_from = M_to . J(-q).
    private fun motions(
        mechanism: Mechanism,
        values: IdentityHashMap<Joint, Double>,
    ): IdentityHashMap<Link, RigidPlacement> {
        val at = IdentityHashMap<Link, MutableList<Joint>>()
        for (joint in mechanism.treeJoints) {
            at.getOrPut(joint.from) { mutableListOf() } += joint
            at.getOrPut(joint.to) { mutableListOf() } += joint
        }
        val motions = IdentityHashMap<Link, RigidPlacement>()
        motions[mechanism.ground] = RigidPlacement.IDENTITY
        val work = ArrayDeque<Link>()
        work.addLast(mechanism.ground)
        while (work.isNotEmpty()) {
            val link = work.removeFirst()
            for (joint in at[link].orEmpty()) {
                val forward = joint.from === link
                val next = if (forward) joint.to else joint.from
                if (motions.containsKey(next)) continue
                val q = values.getValue(joint)
                motions[next] = compose(motions.getValue(link), jointMotion(joint, if (forward) q else -q + 0.0))
                work.addLast(next)
            }
        }
        return motions
    }

    // Skipped for an identity side: Rotation.then recomputes and the reference position must stay bit for bit.
    internal fun compose(
        outer: RigidPlacement,
        inner: RigidPlacement,
    ): RigidPlacement =
        when {
            inner.isIdentity -> outer
            outer.isIdentity -> inner
            else -> guarded { outer.then(inner) }
        }

    private fun jointMotion(
        joint: Joint,
        q: Double,
    ): RigidPlacement {
        if (q == 0.0) return RigidPlacement.IDENTITY
        return guarded {
            if (joint.kind == JointKind.PRISMATIC) {
                placement(joint.axis * q, Rotation.IDENTITY)
            } else {
                val reduced = Math.IEEEremainder(q, FULL_TURN)
                val rotation = if (reduced == 0.0) Rotation.IDENTITY else Rotation.about(joint.axis, reduced)
                val turn = if (rotation == Rotation.IDENTITY) Vec3.ZERO else joint.at - rotation.apply(joint.at)
                val advance =
                    if (joint.kind == JointKind.SCREW) {
                        joint.axis * (requireNotNull(joint.pitchMm) * q / FULL_TURN)
                    } else {
                        Vec3.ZERO
                    }
                placement(turn + advance, rotation)
            }
        }
    }

    private fun placement(
        translation: Vec3,
        rotation: Rotation,
    ): RigidPlacement {
        val clean = Vec3(translation.x + 0.0, translation.y + 0.0, translation.z + 0.0)
        return if (clean == Vec3.ZERO && rotation == Rotation.IDENTITY) {
            RigidPlacement.IDENTITY
        } else {
            RigidPlacement(clean, rotation)
        }
    }

    internal fun guarded(build: () -> RigidPlacement): RigidPlacement =
        try {
            build()
        } catch (e: IllegalArgumentException) {
            throw KinematicsException(
                KStepKinematicsCodes.OUT_OF_RANGE,
                "the position leads to a placement outside the limits: ${e.message}",
            )
        }
}
