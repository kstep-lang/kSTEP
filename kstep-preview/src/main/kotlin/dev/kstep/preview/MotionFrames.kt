package dev.kstep.preview

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.PlacedInstance
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.UsagePlacement
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.JointPosition
import dev.kstep.shape.kinematics.KStepKinematicsCodes
import dev.kstep.shape.kinematics.KStepTravelCodes
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.Link
import dev.kstep.shape.kinematics.Mechanism
import dev.kstep.shape.kinematics.MechanismPlacements
import dev.kstep.shape.kinematics.MechanismSolver
import dev.kstep.shape.kinematics.MovingInstance
import dev.kstep.shape.kinematics.SolvedPosition
import dev.kstep.shape.kinematics.Travel
import dev.kstep.shape.kinematics.TravelException
import dev.kstep.shape.kinematics.movingInstances
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow

// The precomputed motion of the desktop preview (ADR-0225). Pure: no OCCT call.

/** The motion of the mechanisms of a model: the freedoms that can be moved and the ones that cannot. */
class PreviewMotion(
    val freedoms: List<PreviewFreedom>,
    val notDrivable: List<PreviewNotDrivable>,
)

/**
 * One freedom, the parameter being the value of [joint]. [partGroup] gives per part of the part list its group of
 * equally moving parts, `-1` for a part that does not move; every stop holds one matrix per group.
 */
class PreviewFreedom(
    val joint: String,
    val unit: String,
    val joints: List<PreviewJointRatio>,
    val held: List<String>,
    val limited: List<String>,
    val groups: Int,
    val partGroup: IntArray,
    val stops: List<PreviewStop>,
)

/** A joint that moves with a freedom: its value is [perUnit] times the value of the freedom. */
class PreviewJointRatio(
    val id: String,
    val unit: String,
    val perUnit: Double,
)

/** One position: [matrices] map the reference position of each group to this one, 12 values, row-major 3x4. */
class PreviewStop(
    val v: Double,
    val matrices: List<DoubleArray>,
)

/** A freedom that cannot be moved; it carries no number. */
class PreviewNotDrivable(
    val joint: String,
    val reason: MotionRefusal,
)

/** Why a freedom cannot be moved. */
enum class MotionRefusal(
    val id: String,
) {
    NO_RANGE("no_range"),
    NO_TRAVEL("no_travel"),
    PLACEMENT_LIMIT("placement_limit"),
    NO_PARTS("no_parts"),
    TOO_LARGE("too_large"),
}

private const val MAX_FREEDOMS = 4
private const val MAX_GROUPS = 32
private const val MAX_PARTS = 4096
private const val MAX_STOPS = 361
private const val VALUE_BUDGET = 300_000
private const val MATRIX_VALUES = 12
private const val MAX_DELTA_MM = 1e7
private const val SAME_VALUE = 1e-9
private const val MAX_STEP_TRIES = 64
private const val MAX_NOT_DRIVABLE = 64

// The reader drops the whole motion block for a longer joint list.
private const val MAX_JOINT_LIST = 64

private val STEP_FACTORS = intArrayOf(1, 2, 5)

/**
 * The values of the stops from [from] to [to]: the multiples of the smallest step of the form {1, 2, 5} * 10^k that gives
 * at most [maxStops] values, with [from], 0 and [to]; no near duplicates. Empty for an unusable travel.
 */
internal fun motionStops(
    from: Double,
    to: Double,
    maxStops: Int,
): DoubleArray {
    val span = to - from
    if (!from.isFinite() || !to.isFinite() || !span.isFinite() || !(span > 0.0) || maxStops < 3) return DoubleArray(0)
    if (from > 0.0 || to < 0.0) return DoubleArray(0)
    var exponent = floor(log10(span / maxStops)).toInt() - 1
    var factor = 0
    repeat(MAX_STEP_TRIES) {
        val step = STEP_FACTORS[factor] * 10.0.pow(exponent)
        if (step > 0.0 && step.isFinite() && span / step <= maxStops) {
            val values = stopsWithStep(from, to, STEP_FACTORS[factor], exponent)
            if (values.size <= maxStops) return values
        }
        factor++
        if (factor == STEP_FACTORS.size) {
            factor = 0
            exponent++
        }
    }
    return DoubleArray(0)
}

private fun stopsWithStep(
    from: Double,
    to: Double,
    factor: Int,
    exponent: Int,
): DoubleArray {
    // Divided for a negative exponent, so that 0.2 * 3 stays 0.6.
    fun multiple(i: Long): Double =
        if (exponent >= 0) i * factor * 10.0.pow(exponent) else i * factor / 10.0.pow(-exponent)

    val step = multiple(1)
    val first = if (from >= -SAME_VALUE) 0.0 else from
    val last = if (to <= SAME_VALUE) 0.0 else to
    val values = ArrayList<Double>()
    values += first
    var i = ceil(first / step).toLong()
    val end = floor(last / step).toLong()
    while (i <= end) {
        val v = multiple(i) + 0.0
        if (v == 0.0 || (v - first > SAME_VALUE && last - v > SAME_VALUE)) {
            if (v - values.last() > SAME_VALUE) values += v
        }
        i++
    }
    if (last - values.last() > SAME_VALUE) values += last
    return values.toDoubleArray()
}

/** A freedom that is refused; no message, the reason is the whole information. */
internal class Refused(
    val reason: MotionRefusal,
) : RuntimeException()

/**
 * The motion of every freedom of [mechanisms] for the parts of a preview. [instances] are the drawn instances in span
 * order and [partOfInstance] the part of each one (`-1` for one that vanished). `null` without a mechanism, for a run
 * with withheld values ([withholds], checked first) and without a usable part list.
 */
@Suppress("LongParameterList")
internal fun motionFrames(
    mechanisms: List<Mechanism>,
    roots: List<Any>,
    withBody: List<ProductDefinition>,
    placements: List<UsagePlacement>,
    instances: List<PlacedInstance>,
    partOfInstance: IntArray,
    partCount: Int,
    withholds: Boolean,
): PreviewMotion? {
    if (withholds || mechanisms.isEmpty() || partCount !in 1..MAX_PARTS) return null
    val joints = Travel.freedomJoints(mechanisms)
    if (joints.isEmpty()) return null
    val freedoms = ArrayList<PreviewFreedom>()
    val refused = ArrayList<PreviewNotDrivable>()
    val count = min(joints.size, MAX_FREEDOMS)
    for ((index, joint) in joints.withIndex()) {
        fun refuse(reason: MotionRefusal) {
            if (refused.size < MAX_NOT_DRIVABLE) refused += PreviewNotDrivable(joint.id, reason)
        }
        if (index >= MAX_FREEDOMS) {
            refuse(MotionRefusal.TOO_LARGE)
            continue
        }
        // A failure at any stop refuses this freedom only; no part of its result is kept and no message is read.
        try {
            val travel = Travel.of(mechanisms, joint.id)
            val moving = movingInstances(instances, placements, travel.mechanism)
            freedoms +=
                freedomFrames(travel, moving, roots, withBody, placements, partOfInstance, partCount) { groups ->
                    val maxStops = min(MAX_STOPS, VALUE_BUDGET / (MATRIX_VALUES * groups * count))
                    motionStops(travel.from, travel.to, maxStops)
                }
        } catch (e: Refused) {
            refuse(e.reason)
        } catch (e: TravelException) {
            refuse(
                when (e.code) {
                    KStepTravelCodes.NO_RANGE -> MotionRefusal.NO_RANGE
                    KStepTravelCodes.NO_TRAVEL -> MotionRefusal.NO_TRAVEL
                    else -> MotionRefusal.PLACEMENT_LIMIT
                },
            )
        } catch (e: KinematicsException) {
            refuse(
                if (e.code == KStepKinematicsCodes.NOTHING_MOVES) {
                    MotionRefusal.NO_PARTS
                } else {
                    MotionRefusal.PLACEMENT_LIMIT
                },
            )
        } catch (_: ShapeExportException) {
            refuse(MotionRefusal.PLACEMENT_LIMIT)
        } catch (_: IllegalArgumentException) {
            refuse(MotionRefusal.PLACEMENT_LIMIT)
        } catch (_: IllegalStateException) {
            refuse(MotionRefusal.PLACEMENT_LIMIT)
        }
    }
    return PreviewMotion(freedoms, refused)
}

/** [count] evenly spaced values from [from] to [to], both included exactly. */
internal fun evenValues(
    from: Double,
    to: Double,
    count: Int,
): DoubleArray {
    require(count >= 2) { "at least two values are needed, got $count" }
    require(from.isFinite() && to.isFinite() && to > from) { "the travel must be finite and increasing" }
    val last = count - 1
    return DoubleArray(count) { i ->
        when (i) {
            0 -> from
            last -> to
            // Never overflows for a finite travel and never leaves it.
            else -> (from + (to - from) * (i.toDouble() / last)).coerceIn(from, to)
        }
    }
}

/**
 * One freedom at [count] even values for `kstep motion-video` (ADR-0228). Refusals are thrown, not collected;
 * [instances] are the drawn instances in span order, instance `i` being part `i`. The value budget of the desktop
 * transport does not apply here.
 */
@Suppress("LongParameterList")
internal fun motionAtEvenValues(
    travel: Travel,
    roots: List<Any>,
    withBody: List<ProductDefinition>,
    placements: List<UsagePlacement>,
    instances: List<PlacedInstance>,
    count: Int,
): PreviewFreedom {
    if (instances.size !in 1..MAX_PARTS) throw Refused(MotionRefusal.TOO_LARGE)
    val moving = movingInstances(instances, placements, travel.mechanism)
    return freedomFrames(
        travel,
        moving,
        roots,
        withBody,
        placements,
        IntArray(instances.size) { it },
        instances.size,
    ) { evenValues(travel.from, travel.to, count) }
}

private class GroupKey(
    val link: Link,
    val world: RigidPlacement,
)

@Suppress("LongParameterList")
private fun freedomFrames(
    travel: Travel,
    moving: List<MovingInstance>,
    roots: List<Any>,
    withBody: List<ProductDefinition>,
    placements: List<UsagePlacement>,
    partOfInstance: IntArray,
    partCount: Int,
    values: (groups: Int) -> DoubleArray,
): PreviewFreedom {
    val partGroup = IntArray(partCount) { -1 }
    // One instance stands for its group: all of them move by the same matrix.
    val members = ArrayList<MovingInstance>()
    val keys = ArrayList<GroupKey>()
    val groupsOf = IdentityHashMap<Link, MutableList<Int>>()
    moving.forEachIndexed { index, instance ->
        val link = instance.link ?: return@forEachIndexed
        val part = partOfInstance.getOrElse(index) { -1 }
        if (part !in 0 until partCount || travel.relative(null, link).isRest) return@forEachIndexed
        val ofLink = groupsOf.getOrPut(link) { mutableListOf() }
        var group = ofLink.firstOrNull { keys[it].world == instance.world }
        if (group == null) {
            if (keys.size >= MAX_GROUPS) throw Refused(MotionRefusal.TOO_LARGE)
            group = keys.size
            keys += GroupKey(link, instance.world)
            members += instance
            ofLink += group
        }
        partGroup[part] = group
    }
    if (keys.isEmpty()) throw Refused(MotionRefusal.NO_PARTS)

    val parameters = values(keys.size)
    if (parameters.size < 2) throw Refused(MotionRefusal.NO_TRAVEL)
    val stops =
        parameters.map { v ->
            val solved: SolvedPosition? =
                if (v == 0.0) {
                    null
                } else {
                    val position = MechanismSolver.solve(travel.mechanism, JointPosition(travel.joint.id, v))
                    // Refuses the same positions as `kstep render --at` does.
                    MechanismPlacements.at(position, roots, withBody, placements)
                    position
                }
            PreviewStop(v, members.map { delta(it, solved) })
        }
    val span = travel.to - travel.from
    return PreviewFreedom(
        joint = travel.joint.id,
        unit = travel.joint.kind.unit,
        joints =
            travel.joints.take(MAX_JOINT_LIST).map {
                PreviewJointRatio(it.joint.id, it.joint.kind.unit, (it.to - it.from) / span + 0.0)
            },
        held = travel.heldJoints.take(MAX_JOINT_LIST).map { it.id },
        limited = travel.limitedJoints.take(MAX_JOINT_LIST).map { it.id },
        groups = keys.size,
        partGroup = partGroup,
        stops = stops,
    )
}

private fun identityMatrix() = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)

// D = pose * reference^-1, without an inverse in the placement algebra: D_R = R R_ref^T, D_t = t - D_R t_ref.
private fun delta(
    instance: MovingInstance,
    position: SolvedPosition?,
): DoubleArray {
    if (position == null) return identityMatrix()
    val pose = instance.pose(position)
    val reference = instance.reference
    if (pose === reference) return identityMatrix()
    val to = listOf(Vec3.X, Vec3.Y, Vec3.Z).map { pose.rotation.apply(it) }
    val from = listOf(Vec3.X, Vec3.Y, Vec3.Z).map { reference.rotation.apply(it) }
    // Row k of D_R is sum over columns c of to[c][k] * from[c].
    val rows =
        listOf<(Vec3) -> Double>({ it.x }, { it.y }, { it.z }).map { k ->
            from[0] * k(to[0]) + from[1] * k(to[1]) + from[2] * k(to[2])
        }
    val t = listOf(pose.translation.x, pose.translation.y, pose.translation.z)
    val matrix = DoubleArray(MATRIX_VALUES)
    for (r in 0..2) {
        val moved = t[r] - (rows[r] dot reference.translation)
        if (!moved.isFinite() || abs(moved) > MAX_DELTA_MM) throw Refused(MotionRefusal.PLACEMENT_LIMIT)
        matrix[r * 4] = rows[r].x + 0.0
        matrix[r * 4 + 1] = rows[r].y + 0.0
        matrix[r * 4 + 2] = rows[r].z + 0.0
        matrix[r * 4 + 3] = moved + 0.0
    }
    return matrix
}
