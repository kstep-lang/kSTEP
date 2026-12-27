package dev.kstep.script

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.Joint
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.kinematics.KStepKinematicsCodes
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.KinematicsLimits
import dev.kstep.shape.kinematics.Link
import dev.kstep.shape.kinematics.Mechanism

/**
 * Block of `mechanism(of = ..., name = ...) { }` (ADR-0218): links of components and the joints between them, in the
 * coordinates of the assembly in its reference position (the `place(...)` position, value 0 of every joint).
 * Experimental until 1.0.
 */
@KStepDsl
class MechanismBuilder internal constructor(
    private val assembly: ProductDefinition,
    private val name: String,
) {
    private val links = mutableListOf<Link>()
    private val joints = mutableListOf<Joint>()
    private val driven = mutableListOf<Joint>()
    private var components = 0
    private var closed = false

    /** The components that do not move; exactly one `ground` per mechanism. */
    fun ground(vararg usages: NextAssemblyUsageOccurrence): Link = addLink("ground", usages.asList(), isGround = true)

    /** A group of components that move together. */
    fun link(
        name: String,
        vararg usages: NextAssemblyUsageOccurrence,
    ): Link = addLink(name, usages.asList(), isGround = false)

    /** A sliding joint: [to] moves along [axis] relative to [from], in millimetres. */
    fun prismatic(
        id: String,
        from: Link,
        to: Link,
        at: Vec3,
        axis: Vec3,
        rangeMm: ClosedFloatingPointRange<Double>? = null,
    ): Joint = addJoint(id, JointKind.PRISMATIC, from, to, at, axis, null, rangeMm)

    /** A turning joint: [to] turns about the line through [at] along [axis] relative to [from], in degrees. */
    fun revolute(
        id: String,
        from: Link,
        to: Link,
        at: Vec3,
        axis: Vec3,
        rangeDeg: ClosedFloatingPointRange<Double>? = null,
    ): Joint = addJoint(id, JointKind.REVOLUTE, from, to, at, axis, null, rangeDeg)

    /**
     * A screw: [to] turns about [axis] relative to [from] and advances [pitchMm] per turn along it; a positive pitch is
     * right-handed. The value is in degrees.
     */
    fun screw(
        id: String,
        from: Link,
        to: Link,
        at: Vec3,
        axis: Vec3,
        pitchMm: Double,
        rangeDeg: ClosedFloatingPointRange<Double>? = null,
    ): Joint = addJoint(id, JointKind.SCREW, from, to, at, axis, pitchMm, rangeDeg)

    /**
     * Marks [joint] as driven. Optional, several are allowed. It is checked and stored. It has no effect on `--at`;
     * `kstep klipper-config` needs it on the revolute joint of every screw coupling (ADR-0220).
     */
    fun drive(joint: Joint) {
        requireOpen()
        requireRoom(driven.size, KinematicsLimits.MAX_JOINTS, "drives")
        driven += joint
    }

    internal fun close(): Mechanism {
        requireOpen()
        closed = true
        return Mechanism(assembly, name, links, joints, driven)
    }

    // Also after a failed block: a builder kept by the script must not be usable any more.
    internal fun lock() {
        closed = true
    }

    private fun requireOpen() = check(!closed) { "a mechanism { } block is closed after its end" }

    private fun requireRoom(
        size: Int,
        limit: Int,
        what: String,
    ) {
        if (size >= limit) {
            throw KinematicsException(KStepKinematicsCodes.LIMIT, "more than $limit $what in one mechanism")
        }
    }

    private fun addLink(
        linkName: String,
        usages: List<NextAssemblyUsageOccurrence>,
        isGround: Boolean,
    ): Link {
        requireOpen()
        requireRoom(links.size, KinematicsLimits.MAX_LINKS, "links")
        if (usages.size > KinematicsLimits.MAX_COMPONENTS - components) {
            throw KinematicsException(
                KStepKinematicsCodes.LIMIT,
                "more than ${KinematicsLimits.MAX_COMPONENTS} components in one mechanism",
            )
        }
        val link = Link(linkName, usages, isGround)
        components += usages.size
        links += link
        return link
    }

    private fun addJoint(
        id: String,
        kind: JointKind,
        from: Link,
        to: Link,
        at: Vec3,
        axis: Vec3,
        pitchMm: Double?,
        range: ClosedFloatingPointRange<Double>?,
    ): Joint {
        requireOpen()
        requireRoom(joints.size, KinematicsLimits.MAX_JOINTS, "joints")
        val joint = Joint(id, kind, from, to, at, axis, pitchMm, range)
        joints += joint
        return joint
    }
}
