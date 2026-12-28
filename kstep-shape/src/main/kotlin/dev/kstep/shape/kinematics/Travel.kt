package dev.kstep.shape.kinematics

import dev.kstep.shape.Vec3
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// The travel of one freedom of the mechanisms of a model (ADR-0219). Pure: no OCCT call.

private const val RANGE_TOLERANCE = 1e-9
private const val FULL_TURN = 360.0

/**
 * The motion of one link against another per unit of the travel parameter (ADR-0219): a screw about one fixed line,
 * [mmPerUnit] along it and [radPerUnit] about it (both magnitudes). [axisPoint] and [axisDirection] are in the
 * coordinates of the assembly of the mechanism, in its reference position. Experimental until 1.0.
 */
class RelativeMotion(
    val mmPerUnit: Double,
    val radPerUnit: Double,
    val axisPoint: Vec3,
    val axisDirection: Vec3,
) {
    val isRest: Boolean get() = mmPerUnit == 0.0 && radPerUnit == 0.0

    companion object {
        val REST = RelativeMotion(0.0, 0.0, Vec3.ZERO, Vec3.X)
    }
}

/** The values of one joint at the two ends of the travel: [from] at [Travel.from], [to] at [Travel.to]. */
class JointTravel(
    val joint: Joint,
    val from: Double,
    val to: Double,
)

/** A travel that cannot be checked (ADR-0219); [code] is one of [KStepTravelCodes]. Experimental until 1.0. */
class TravelException(
    val code: String,
    message: String,
) : RuntimeException(message)

/** The stable codes of the travel errors (ADR-0219). Experimental until 1.0. */
object KStepTravelCodes {
    /** The model declares no mechanism or no joint. */
    const val NO_MECHANISM: String = "KSTEP-T-001"

    /** More than one independent freedom and none chosen. */
    const val SEVERAL_FREEDOMS: String = "KSTEP-T-002"

    /** No moving joint declares a range. */
    const val NO_RANGE: String = "KSTEP-T-003"

    /** The declared ranges leave no travel. */
    const val NO_TRAVEL: String = "KSTEP-T-004"
}

private class Freedom(
    val mechanism: Mechanism,
    /** The joint that names the freedom: the prismatic one of a screw coupling. */
    val joint: Joint,
)

/**
 * The travel of one freedom (ADR-0219): the parameter is the value of [joint] from [from] to [to], every other freedom
 * stays at 0. A screw coupling is one freedom. Experimental until 1.0.
 */
class Travel private constructor(
    val mechanism: Mechanism,
    val joint: Joint,
    val from: Double,
    val to: Double,
    /** Every joint that moves, in declaration order. */
    val joints: List<JointTravel>,
    /** Moving joints whose declared range is not covered completely. */
    val limitedJoints: List<Joint>,
    /** The other freedoms of all mechanisms: not checked, held at 0. */
    val heldJoints: List<Joint>,
    private val ratios: Map<Joint, Double>,
) {
    /** The joints on the way from ground to each link. */
    private val paths: IdentityHashMap<Link, List<Joint>> = paths(mechanism)

    /** The solved position at [value] of the parameter. */
    fun at(value: Double): SolvedPosition = MechanismSolver.solve(mechanism, JointPosition(joint.id, value))

    /** The motion of [b] against [a]; `null` or a link of another mechanism counts as ground. */
    fun relative(
        a: Link?,
        b: Link?,
    ): RelativeMotion {
        val pathA = a?.let { paths[it] }.orEmpty()
        val pathB = b?.let { paths[it] }.orEmpty()
        val onA = IdentityHashMap<Joint, Boolean>()
        pathA.forEach { onA[it] = true }
        val onB = IdentityHashMap<Joint, Boolean>()
        pathB.forEach { onB[it] = true }
        val between =
            (pathA.filter { !onB.containsKey(it) } + pathB.filter { !onA.containsKey(it) })
                .filter { ratios.containsKey(it) }
        if (between.isEmpty()) return RelativeMotion.REST
        var mm = 0.0
        var rad = 0.0
        for (j in between) {
            val k = abs(ratios.getValue(j))
            when (j.kind) {
                JointKind.PRISMATIC -> mm += k
                JointKind.REVOLUTE -> rad += k * PI / (FULL_TURN / 2)
                JointKind.SCREW -> {
                    mm += k * abs(requireNotNull(j.pitchMm)) / FULL_TURN
                    rad += k * PI / (FULL_TURN / 2)
                }
            }
        }
        // All moving joints of one freedom are on lines parallel to the turning one.
        val axis = between.firstOrNull { it.kind != JointKind.PRISMATIC } ?: between.first()
        return RelativeMotion(mm, rad, axis.at, axis.axis)
    }

    companion object {
        /**
         * The travel of the freedom of [jointId], or of the only freedom.
         *
         * @throws TravelException without a freedom, with several and no [jointId], without a range and without travel.
         * @throws KinematicsException for an unknown [jointId].
         */
        fun of(
            mechanisms: List<Mechanism>,
            jointId: String?,
        ): Travel {
            val freedoms = freedoms(mechanisms)
            if (freedoms.isEmpty()) {
                throw TravelException(KStepTravelCodes.NO_MECHANISM, "the model declares no mechanism with a joint")
            }
            val mechanism: Mechanism
            val parameter: Joint
            if (jointId == null) {
                if (freedoms.size > 1) {
                    throw TravelException(
                        KStepTravelCodes.SEVERAL_FREEDOMS,
                        "there are ${freedoms.size} independent freedoms; choose one with --joint: " +
                            freedoms.joinToString(", ") { it.joint.id },
                    )
                }
                mechanism = freedoms.single().mechanism
                parameter = freedoms.single().joint
            } else {
                mechanism = mechanisms.firstOrNull { m -> m.joints.any { it.id == jointId } }
                    ?: kinematicsError(
                        KStepKinematicsCodes.UNKNOWN_JOINT,
                        "no mechanism has the joint '${shownName(jointId)}'",
                    )
                parameter = mechanism.joints.first { it.id == jointId }
            }
            return build(mechanism, parameter, freedoms)
        }

        /** The joint that names each independent freedom of [mechanisms], in declaration order (ADR-0225). */
        fun freedomJoints(mechanisms: List<Mechanism>): List<Joint> = freedoms(mechanisms).map { it.joint }

        private fun freedoms(mechanisms: List<Mechanism>): List<Freedom> {
            val found = ArrayList<Freedom>()
            for (mechanism in mechanisms) {
                for (joint in mechanism.treeJoints) {
                    val coupling = mechanism.couplings.firstOrNull { it.contains(joint) }
                    if (coupling == null || coupling.prismatic === joint) found += Freedom(mechanism, joint)
                }
            }
            return found
        }

        private fun build(
            mechanism: Mechanism,
            parameter: Joint,
            freedoms: List<Freedom>,
        ): Travel {
            val ratios = MechanismSolver.ratios(mechanism, parameter)
            val moving = mechanism.joints.filter { ratios.containsKey(it) }
            var low = Double.NEGATIVE_INFINITY
            var high = Double.POSITIVE_INFINITY
            for (joint in moving) {
                val range = joint.range ?: continue
                val k = ratios.getValue(joint)
                val a = range.start / k
                val b = range.endInclusive / k
                low = max(low, min(a, b))
                high = min(high, max(a, b))
            }
            if (!low.isFinite() || !high.isFinite()) {
                throw TravelException(
                    KStepTravelCodes.NO_RANGE,
                    "no range is declared for: ${moving.joinToString(", ") { it.id }}",
                )
            }
            val from = low + 0.0
            val to = high + 0.0
            if (!(to > from)) {
                throw TravelException(
                    KStepTravelCodes.NO_TRAVEL,
                    "the declared ranges leave no travel for joint '${parameter.id}'",
                )
            }
            val joints =
                moving.map { JointTravel(it, ratios.getValue(it) * from + 0.0, ratios.getValue(it) * to + 0.0) }
            val limited =
                joints.filter { travel ->
                    val range = travel.joint.range ?: return@filter false
                    min(travel.from, travel.to) > range.start + tolerance(range.start) ||
                        max(travel.from, travel.to) < range.endInclusive - tolerance(range.endInclusive)
                }
            val held =
                freedoms
                    .filter { !ratios.containsKey(it.joint) || it.mechanism !== mechanism }
                    .map { it.joint }
            return Travel(mechanism, parameter, from, to, joints, limited.map { it.joint }, held, ratios)
        }

        private fun tolerance(bound: Double): Double = RANGE_TOLERANCE * max(1.0, abs(bound))

        // Breadth first from ground, as the solver walks.
        private fun paths(mechanism: Mechanism): IdentityHashMap<Link, List<Joint>> {
            val at = IdentityHashMap<Link, MutableList<Joint>>()
            for (joint in mechanism.treeJoints) {
                at.getOrPut(joint.from) { mutableListOf() } += joint
                at.getOrPut(joint.to) { mutableListOf() } += joint
            }
            val paths = IdentityHashMap<Link, List<Joint>>()
            paths[mechanism.ground] = emptyList()
            val work = ArrayDeque<Link>()
            work.addLast(mechanism.ground)
            while (work.isNotEmpty()) {
                val link = work.removeFirst()
                for (joint in at[link].orEmpty()) {
                    val next = if (joint.from === link) joint.to else joint.from
                    if (paths.containsKey(next)) continue
                    paths[next] = paths.getValue(link) + joint
                    work.addLast(next)
                }
            }
            return paths
        }
    }
}
