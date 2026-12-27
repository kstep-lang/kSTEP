package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.Vec3
import java.util.IdentityHashMap
import kotlin.math.abs

/** The kind of a joint and the unit of its value. Experimental until 1.0. */
enum class JointKind(
    val id: String,
    val unit: String,
) {
    PRISMATIC("prismatic", "mm"),
    REVOLUTE("revolute", "deg"),
    SCREW("screw", "deg"),
}

private val JOINT_ID = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")

private const val PARALLEL_TOLERANCE = 1e-9
private const val COLLINEAR_TOLERANCE_MM = 1e-6

private fun requireName(
    what: String,
    name: String,
) {
    if (name.isBlank()) kinematicsError(KStepKinematicsCodes.INVALID_NAME, "$what must not be empty")
    if (name.length > KinematicsLimits.MAX_NAME) {
        kinematicsError(
            KStepKinematicsCodes.INVALID_NAME,
            "$what is longer than ${KinematicsLimits.MAX_NAME} characters",
        )
    }
    if (name.any { it.isISOControl() }) {
        kinematicsError(KStepKinematicsCodes.INVALID_NAME, "$what must not contain control characters")
    }
}

/**
 * A rigid group of components of one assembly (ADR-0218): they move together. The components are assembly usages, not
 * part definitions. Identity equality. Experimental until 1.0.
 */
class Link(
    val name: String,
    usages: List<NextAssemblyUsageOccurrence>,
    val isGround: Boolean,
) {
    val usages: List<NextAssemblyUsageOccurrence>

    init {
        requireName("a link name", name)
        if (usages.size > KinematicsLimits.MAX_COMPONENTS) {
            kinematicsError(
                KStepKinematicsCodes.LIMIT,
                "link '${shownName(name)}' has more than ${KinematicsLimits.MAX_COMPONENTS} components",
            )
        }
        val copy = usages.toList()
        if (copy.isEmpty()) {
            kinematicsError(KStepKinematicsCodes.COMPONENT, "link '${shownName(name)}' has no component")
        }
        val seen = IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>()
        for (usage in copy) {
            if (seen.put(usage, true) != null) {
                kinematicsError(
                    KStepKinematicsCodes.COMPONENT,
                    "component '${shownName(usage.id)}' is twice in link '${shownName(name)}'",
                )
            }
        }
        this.usages = copy
    }
}

/**
 * A joint from [from] to [to] (ADR-0218). Its value is the motion of [to] relative to [from]: millimetres along [axis]
 * (prismatic) or degrees about the line through [at] with direction [axis], right-hand rule (revolute, screw).
 * [at], [axis] and the ranges are given in the coordinates of the assembly in its reference position, the one of
 * `place(...)`. A screw with a positive [pitchMm] is right-handed. Identity equality. Experimental until 1.0.
 */
class Joint(
    val id: String,
    val kind: JointKind,
    val from: Link,
    val to: Link,
    val at: Vec3,
    axis: Vec3,
    val pitchMm: Double?,
    val range: ClosedFloatingPointRange<Double>?,
) {
    /** Unit length. */
    val axis: Vec3

    init {
        if (!JOINT_ID.matches(id)) {
            kinematicsError(
                KStepKinematicsCodes.INVALID_NAME,
                "joint id '${shownName(id)}' must start with a letter and have only letters, digits, '_' and '-' " +
                    "(at most ${KinematicsLimits.MAX_JOINT_ID} characters)",
            )
        }
        if (from === to) invalid("joint '$id' connects a link with itself")
        if (!finite(at)) invalid("joint '$id': 'at' must be finite")
        if (!finite(axis)) invalid("joint '$id': 'axis' must be finite")
        val length = axis.norm()
        if (!(length > 0.0) || !length.isFinite()) invalid("joint '$id': 'axis' must not be the zero vector")
        val unit = axis * (1.0 / length)
        if (!finite(unit) || abs(unit.norm() - 1.0) > PARALLEL_TOLERANCE) {
            invalid("joint '$id': 'axis' cannot be normalised")
        }
        this.axis = Vec3(unit.x + 0.0, unit.y + 0.0, unit.z + 0.0)
        if (kind == JointKind.SCREW) {
            val pitch = pitchMm
            if (pitch == null || !pitch.isFinite()) invalid("joint '$id': a screw needs a finite pitch")
            if (abs(pitch) < KinematicsLimits.MIN_PITCH_MM || abs(pitch) > KinematicsLimits.MAX_PITCH_MM) {
                invalid(
                    "joint '$id': the pitch must have a magnitude from ${KinematicsLimits.MIN_PITCH_MM} " +
                        "to ${KinematicsLimits.MAX_PITCH_MM} mm",
                )
            }
        } else if (pitchMm != null) {
            invalid("joint '$id': only a screw has a pitch")
        }
        range?.let { requireRange(it) }
    }

    private fun requireRange(range: ClosedFloatingPointRange<Double>) {
        val start = range.start
        val end = range.endInclusive
        // Finite first: isEmpty() is not meaningful for NaN.
        if (!start.isFinite() || !end.isFinite()) invalidRange("must be finite")
        if (range.isEmpty()) invalidRange("is empty")
        val limit = implicitLimit(kind)
        if (abs(start) > limit || abs(end) > limit) invalidRange("exceeds $limit ${kind.unit}")
        if (0.0 !in range) invalidRange("must contain 0, the reference position")
    }

    private fun invalidRange(what: String): Nothing =
        kinematicsError(KStepKinematicsCodes.INVALID_RANGE, "joint '$id': the range $what")

    private fun invalid(message: String): Nothing = kinematicsError(KStepKinematicsCodes.INVALID_JOINT, message)

    private fun finite(v: Vec3): Boolean = v.x.isFinite() && v.y.isFinite() && v.z.isFinite()
}

/** The largest magnitude of a value of a joint of [kind], also without a declared range. */
internal fun implicitLimit(kind: JointKind): Double =
    if (kind == JointKind.PRISMATIC) KinematicsLimits.MAX_TRAVEL_MM else KinematicsLimits.MAX_ANGLE_DEG

/**
 * A nut on a spindle (ADR-0218): [prismatic] guides the [carriage] and [revolute] turns the [spindle], both on one
 * common link; [screw] joins carriage and spindle. With `s` the displacement of the carriage along the axis of
 * [revolute] and `phi` the turn of the spindle about it, `s = -pitch * phi / 360`. The factors convert the values of
 * the declared joints: `s = q(prismatic) * sigmaP`, `phi = q(revolute) * sigmaR = q(screw) * sigmaS`.
 */
internal class ScrewCoupling(
    val prismatic: Joint,
    val revolute: Joint,
    val screw: Joint,
    val carriage: Link,
    val spindle: Link,
) {
    val sigmaP: Double = sign(prismatic.axis dot revolute.axis) * (if (prismatic.to === carriage) 1.0 else -1.0)
    val sigmaR: Double = if (revolute.to === spindle) 1.0 else -1.0
    val sigmaS: Double = sign(screw.axis dot revolute.axis) * (if (screw.to === carriage) -1.0 else 1.0)

    private fun sign(value: Double): Double = if (value < 0.0) -1.0 else 1.0

    fun contains(joint: Joint): Boolean = joint === prismatic || joint === revolute || joint === screw
}

private fun parallel(
    a: Vec3,
    b: Vec3,
): Boolean = (a cross b).norm() <= PARALLEL_TOLERANCE

private fun otherEnd(
    joint: Joint,
    link: Link,
): Link? =
    when {
        joint.from === link -> joint.to
        joint.to === link -> joint.from
        else -> null
    }

/**
 * A validated mechanism of one assembly (ADR-0218). Besides trees of joints, one closed loop form can be solved: a
 * screw between the carriage of a prismatic joint and the spindle of a revolute joint on a common link, collinear with
 * it. Whether the components belong to the assembly is checked by [MechanismStructure]. Identity equality.
 * Experimental until 1.0.
 */
class Mechanism(
    val assembly: ProductDefinition,
    val name: String,
    links: List<Link>,
    joints: List<Joint>,
    driven: List<Joint>,
) {
    val links: List<Link>
    val joints: List<Joint>
    val driven: List<Joint>
    internal val couplings: List<ScrewCoupling>

    /** The joints that are walked to solve: all but the coupled screws. */
    internal val treeJoints: List<Joint>

    val ground: Link

    init {
        requireName("a mechanism name", name)
        if (links.size > KinematicsLimits.MAX_LINKS) limit("more than ${KinematicsLimits.MAX_LINKS} links")
        if (joints.size > KinematicsLimits.MAX_JOINTS) limit("more than ${KinematicsLimits.MAX_JOINTS} joints")
        if (driven.size > KinematicsLimits.MAX_JOINTS) limit("more than ${KinematicsLimits.MAX_JOINTS} drives")
        this.links = links.toList()
        this.joints = joints.toList()
        this.driven = driven.toList()
        requireUniqueLinks()
        requireJoints()
        val grounds = this.links.filter { it.isGround }
        if (grounds.size != 1) {
            kinematicsError(
                KStepKinematicsCodes.GROUND,
                "mechanism '${shownName(name)}' needs exactly one ground, it has ${grounds.size}",
            )
        }
        ground = grounds.single()
        couplings = findCouplings()
        treeJoints = this.joints.filter { j -> couplings.none { it.screw === j } }
        requireTree()
        requireDrives()
    }

    private fun limit(what: String): Nothing =
        kinematicsError(KStepKinematicsCodes.LIMIT, "mechanism '${shownName(name)}': $what")

    private fun requireUniqueLinks() {
        val names = HashSet<String>()
        val components = IdentityHashMap<NextAssemblyUsageOccurrence, Link>()
        var count = 0
        for (link in links) {
            if (!names.add(link.name)) {
                kinematicsError(KStepKinematicsCodes.DUPLICATE, "link '${shownName(link.name)}' is declared twice")
            }
            count += link.usages.size
            if (count > KinematicsLimits.MAX_COMPONENTS) {
                limit("more than ${KinematicsLimits.MAX_COMPONENTS} components")
            }
            for (usage in link.usages) {
                if (components.put(usage, link) != null) {
                    kinematicsError(
                        KStepKinematicsCodes.COMPONENT,
                        "component '${shownName(usage.id)}' is in more than one link",
                    )
                }
            }
        }
    }

    private fun requireJoints() {
        val known = IdentityHashMap<Link, Boolean>()
        links.forEach { known[it] = true }
        val ids = HashSet<String>()
        for (joint in joints) {
            if (!ids.add(joint.id)) {
                kinematicsError(KStepKinematicsCodes.DUPLICATE, "joint id '${joint.id}' is declared twice")
            }
            if (!known.containsKey(joint.from) || !known.containsKey(joint.to)) {
                kinematicsError(
                    KStepKinematicsCodes.INVALID_JOINT,
                    "joint '${joint.id}' uses a link of another mechanism",
                )
            }
        }
    }

    private fun findCouplings(): List<ScrewCoupling> {
        val found = ArrayList<ScrewCoupling>()
        for (screw in joints) {
            if (screw.kind != JointKind.SCREW) continue
            val candidates = couplingsOf(screw)
            val collinear = candidates.filter { collinear(it) }
            if (collinear.size > 1) {
                unsolvable("screw '${screw.id}' can be coupled in more than one way")
            }
            val coupling = collinear.singleOrNull() ?: continue
            if (found.any { it.contains(coupling.prismatic) || it.contains(coupling.revolute) }) {
                unsolvable("screw '${screw.id}' uses a joint that already belongs to another screw coupling")
            }
            found += coupling
        }
        return found
    }

    // Every (prismatic, revolute) pair that closes a triangle with the screw over a common link.
    private fun couplingsOf(screw: Joint): List<ScrewCoupling> {
        val ends = listOf(screw.from to screw.to, screw.to to screw.from)
        val result = ArrayList<ScrewCoupling>()
        for ((carriage, spindle) in ends) {
            for (prismatic in joints) {
                if (prismatic.kind != JointKind.PRISMATIC) continue
                val common = otherEnd(prismatic, carriage) ?: continue
                if (common === spindle) continue
                for (revolute in joints) {
                    if (revolute.kind != JointKind.REVOLUTE) continue
                    if (otherEnd(revolute, spindle) !== common) continue
                    result += ScrewCoupling(prismatic, revolute, screw, carriage, spindle)
                }
            }
        }
        return result
    }

    private fun collinear(coupling: ScrewCoupling): Boolean {
        val screw = coupling.screw
        val revolute = coupling.revolute
        if (!parallel(screw.axis, revolute.axis) || !parallel(screw.axis, coupling.prismatic.axis)) return false
        return ((screw.at - revolute.at) cross revolute.axis).norm() <= COLLINEAR_TOLERANCE_MM
    }

    private fun unsolvable(message: String): Nothing = kinematicsError(KStepKinematicsCodes.UNSOLVABLE, message)

    private fun requireTree() {
        val neighbours = IdentityHashMap<Link, MutableList<Link>>()
        for (joint in treeJoints) {
            neighbours.getOrPut(joint.from) { mutableListOf() } += joint.to
            neighbours.getOrPut(joint.to) { mutableListOf() } += joint.from
        }
        val reached = IdentityHashMap<Link, Boolean>()
        reached[ground] = true
        val work = ArrayDeque<Link>()
        work.addLast(ground)
        while (work.isNotEmpty()) {
            for (next in neighbours[work.removeFirst()].orEmpty()) {
                if (reached.put(next, true) == null) work.addLast(next)
            }
        }
        links.firstOrNull { !reached.containsKey(it) }?.let {
            kinematicsError(
                KStepKinematicsCodes.NOT_CONNECTED,
                "link '${shownName(it.name)}' is not connected with ground by joints",
            )
        }
        if (treeJoints.size != links.size - 1) {
            unsolvable(
                "mechanism '${shownName(name)}' has a closed loop that is not a collinear screw coupling " +
                    "of one prismatic and one revolute joint",
            )
        }
    }

    private fun requireDrives() {
        val known = IdentityHashMap<Joint, Boolean>()
        joints.forEach { known[it] = true }
        val seen = IdentityHashMap<Joint, Boolean>()
        for (joint in driven) {
            if (!known.containsKey(joint)) {
                kinematicsError(
                    KStepKinematicsCodes.UNKNOWN_JOINT,
                    "drive: joint '${joint.id}' does not belong to mechanism '${shownName(name)}'",
                )
            }
            if (seen.put(joint, true) != null) {
                kinematicsError(KStepKinematicsCodes.INVALID_JOINT, "joint '${joint.id}' is driven twice")
            }
        }
        for (coupling in couplings) {
            if (driven.count { coupling.contains(it) } > 1) {
                kinematicsError(
                    KStepKinematicsCodes.INVALID_JOINT,
                    "more than one drive acts on the screw coupling of joint '${coupling.screw.id}'",
                )
            }
        }
    }
}
