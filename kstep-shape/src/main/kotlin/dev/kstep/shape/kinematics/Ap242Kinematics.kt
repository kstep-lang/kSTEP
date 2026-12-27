package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.Ap242PlacementBridge
import dev.kstep.shape.Ap242Units
import dev.kstep.shape.IdAllocator
import dev.kstep.shape.MillimetreLookup
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Rotation
import dev.kstep.shape.Vec3
import dev.kstep.shape.stepReal
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.abs

// Kinematic entities of the STEP export (ADR-0221). Everything here is pure (no OCCT call): the block is built from the
// validated mechanisms and from the ids of the already written assembly, and nothing existing is changed.

/** The place of one component in the written assembly. */
internal class KinematicUsage(
    val placement: RigidPlacement,
    val childOriginAxisId: Int,
    val childRepresentationId: Int,
)

/** What [Ap242Kinematics.build] needs to know about the file written so far. */
internal class KinematicsContext(
    val startId: Int,
    val byId: Map<Int, Part21EntityInstance>,
    /** A geometric representation context of the file; its unit and uncertainty assignments are copied. */
    val sharedContextId: Int,
    val productDefinitionId: (ProductDefinition) -> Int,
    val usageId: (NextAssemblyUsageOccurrence) -> Int,
    val usages: Map<NextAssemblyUsageOccurrence, KinematicUsage>,
)

internal object Ap242Kinematics {
    private const val RADIANS_PER_DEGREE = PI / 180.0

    /**
     * Refuses, before anything is built, everything that cannot be written. [geometricUsages] are the assembly usages
     * that get a geometric placement in the file.
     *
     * @throws KinematicsException with [KStepKinematicsCodes.NOT_EXPORTABLE].
     */
    fun check(
        mechanisms: List<Mechanism>,
        geometricUsages: Collection<NextAssemblyUsageOccurrence>,
    ) {
        val geometric = IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>()
        for (u in geometricUsages) geometric[u] = true
        for (mechanism in mechanisms) {
            if (mechanism.joints.isEmpty()) {
                refuse("mechanism '${shownName(mechanism.name)}' has no joint")
            }
            for (link in mechanism.links) {
                for (usage in link.usages) {
                    if (!geometric.containsKey(usage)) {
                        refuse(
                            "component '${shownName(usage.id)}' of link '${shownName(link.name)}' carries no " +
                                "geometry, so it cannot be assigned to the link in the file",
                        )
                    }
                }
            }
            val pairs = IdentityHashMap<Link, IdentityHashMap<Link, Boolean>>()
            for (joint in mechanism.joints) {
                if (pairs.getOrPut(joint.from) { IdentityHashMap() }.put(joint.to, true) != null) {
                    refuse(
                        "joint '${joint.id}' connects the same two links in the same direction as another joint",
                    )
                }
                frame(joint)
                limits(joint)
            }
        }
    }

    /**
     * The kinematic block: instances with ids from [KinematicsContext.startId] on, deterministic in the order of
     * [mechanisms].
     *
     * @throws KinematicsException with [KStepKinematicsCodes.NOT_EXPORTABLE] for a context with other units.
     */
    fun build(
        mechanisms: List<Mechanism>,
        context: KinematicsContext,
    ): List<Part21EntityInstance> {
        val shared = sharedContextParts(context)
        val ids = IdAllocator(context.startId)
        val out = mutableListOf<Part21EntityInstance>()
        for (mechanism in mechanisms) buildOne(mechanism, context, shared, ids, out)
        return out
    }

    /** The frame of [joint] in assembly coordinates: local X along a prismatic axis, else local Z along the axis. */
    internal fun frame(joint: Joint): RigidPlacement =
        try {
            val side = perpendicular(joint.axis)
            val rotation =
                if (joint.kind == JointKind.PRISMATIC) {
                    Rotation.fromAxes(side, joint.axis)
                } else {
                    Rotation.fromAxes(joint.axis, side)
                }
            RigidPlacement(joint.at, rotation)
        } catch (e: IllegalArgumentException) {
            // no numbers in the message: they may come from a values file
            throw KinematicsException(
                KStepKinematicsCodes.NOT_EXPORTABLE,
                "joint '${joint.id}': its position cannot be written as a placement (too far from the origin)",
            ).apply { initCause(e) }
        }

    /** A unit vector perpendicular to the unit vector [axis]: from the world axis with the smallest part of it. */
    internal fun perpendicular(axis: Vec3): Vec3 {
        val world = listOf(Vec3.X, Vec3.Y, Vec3.Z)
        var best = world[0]
        for (candidate in world) if (abs(candidate dot axis) < abs(best dot axis)) best = candidate
        val projected = best - axis * (best dot axis)
        val unit = projected * (1.0 / projected.norm())
        return Vec3(unit.x + 0.0, unit.y + 0.0, unit.z + 0.0)
    }

    // The written limits of a joint (mm or radians), null without a range. The lower one must stay below the upper one.
    private fun limits(joint: Joint): Pair<Double, Double>? {
        val range = joint.range ?: return null
        val factor = if (joint.kind == JointKind.PRISMATIC) 1.0 else RADIANS_PER_DEGREE
        val lower = range.start * factor + 0.0
        val upper = range.endInclusive * factor + 0.0
        if (!(lower < upper)) refuse("joint '${joint.id}': a range without width cannot be written")
        return lower to upper
    }

    private class SharedContext(
        val dimension: List<Part21Value>,
        val uncertainty: List<Part21Value>,
        val units: List<Part21Value>,
    )

    private fun sharedContextParts(context: KinematicsContext): SharedContext {
        val instance =
            context.byId[context.sharedContextId] as? Part21ComplexInstance
                ?: refuse("the geometry file has no usable representation context")

        fun part(name: String): List<Part21Value> =
            instance.parts.firstOrNull { it.entityName == name }?.args
                ?: refuse("the representation context has no $name")

        val millimetre = Ap242Units.millimetreUnit(context.byId, context.sharedContextId)
        if (millimetre !is MillimetreLookup.Millimetre) refuse("the length unit of the geometry is not the millimetre")
        val units = part("GLOBAL_UNIT_ASSIGNED_CONTEXT")
        val references =
            (units.firstOrNull() as? Part21Value.ListValue)?.items?.map {
                (it as? Part21Value.Ref)?.id ?: refuse("the unit list of the context is not usable")
            } ?: refuse("the unit list of the context is not usable")
        val complex = references.map { context.byId[it] as? Part21ComplexInstance }
        val lengths = complex.count { unit -> unit?.parts?.any { it.entityName == "LENGTH_UNIT" } == true }
        val angles = complex.filter { unit -> unit?.parts?.any { it.entityName == "PLANE_ANGLE_UNIT" } == true }
        val radian = listOf(Part21Value.Unset, Part21Value.Enumeration("RADIAN"))
        if (lengths != 1 ||
            angles.size != 1 ||
            angles
                .single()
                ?.parts
                ?.firstOrNull { it.entityName == "SI_UNIT" }
                ?.args != radian
        ) {
            refuse("the units of the geometry are not one millimetre and one radian")
        }
        return SharedContext(
            part("GEOMETRIC_REPRESENTATION_CONTEXT"),
            part("GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT"),
            units,
        )
    }

    private fun refuse(message: String): Nothing = kinematicsError(KStepKinematicsCodes.NOT_EXPORTABLE, message)

    private fun buildOne(
        mechanism: Mechanism,
        context: KinematicsContext,
        shared: SharedContext,
        ids: IdAllocator,
        out: MutableList<Part21EntityInstance>,
    ) {
        fun add(
            entity: String,
            vararg args: Part21Value,
        ): Part21Value.Ref {
            val id = ids.next()
            out += Part21SimpleInstance(id, entity, args.toList())
            return Part21Value.Ref(id)
        }

        fun addComplex(parts: List<Part21InstancePart>): Part21Value.Ref {
            val id = ids.next()
            out += Part21ComplexInstance(id, parts)
            return Part21Value.Ref(id)
        }

        fun axis(placement: RigidPlacement): Part21Value.Ref {
            val built = Ap242PlacementBridge.axis2Placement3d(ids, placement)
            out += built.instances
            return Part21Value.Ref(built.axisId)
        }

        fun text(value: String) = Part21Value.Str(value)

        fun list(refs: List<Part21Value>) = Part21Value.ListValue(refs)

        fun real(value: Double) = Part21Value.Num(stepReal(value))

        val linkRefs = IdentityHashMap<Link, Part21Value.Ref>()
        for (link in mechanism.links) linkRefs[link] = add("KINEMATIC_LINK", text(link.name))
        val jointRefs = IdentityHashMap<Joint, Part21Value.Ref>()
        for (joint in mechanism.joints) {
            jointRefs[joint] =
                add("KINEMATIC_JOINT", text(joint.id), linkRefs.getValue(joint.from), linkRefs.getValue(joint.to))
        }
        val topologyContext = add("REPRESENTATION_CONTEXT", text(""), text(""))
        val topology =
            add(
                "KINEMATIC_TOPOLOGY_STRUCTURE",
                text(mechanism.name),
                list(mechanism.joints.map { jointRefs.getValue(it) }),
                topologyContext,
            )

        // A context of its own for every link: a relationship with transformation needs two different contexts.
        val contexts = IdentityHashMap<Link, Part21Value.Ref>()
        for (link in mechanism.links) {
            contexts[link] =
                addComplex(
                    listOf(
                        Part21InstancePart("GEOMETRIC_REPRESENTATION_CONTEXT", shared.dimension),
                        Part21InstancePart("GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT", shared.uncertainty),
                        Part21InstancePart("GLOBAL_UNIT_ASSIGNED_CONTEXT", shared.units),
                        Part21InstancePart("REPRESENTATION_CONTEXT", listOf(text(""), text(""))),
                    ),
                )
        }

        // Two frames per joint with the same numbers: the reference position is q = 0.
        val frames = IdentityHashMap<Joint, Pair<Part21Value.Ref, Part21Value.Ref>>()
        for (joint in mechanism.joints) {
            val placement = frame(joint)
            frames[joint] = axis(placement) to axis(placement)
        }

        val linkRepresentations = IdentityHashMap<Link, Part21Value.Ref>()
        for (link in mechanism.links) {
            val items =
                mechanism.joints.flatMap { joint ->
                    listOfNotNull(
                        frames.getValue(joint).first.takeIf { joint.from === link },
                        frames.getValue(joint).second.takeIf { joint.to === link },
                    )
                }
            linkRepresentations[link] =
                add(
                    "RIGID_LINK_REPRESENTATION",
                    text(link.name),
                    list(items),
                    contexts.getValue(link),
                    linkRefs.getValue(link),
                )
        }

        val relationships =
            mechanism.joints.map { joint ->
                val (first, second) = frames.getValue(joint)
                val head =
                    arrayOf<Part21Value>(
                        text(joint.id),
                        Part21Value.Derived,
                        Part21Value.Unset,
                        first,
                        second,
                        jointRefs.getValue(joint),
                    )
                val derived = Array<Part21Value>(6) { Part21Value.Derived }
                val range = limits(joint)?.let { arrayOf<Part21Value>(real(it.first), real(it.second)) }
                val pair =
                    when (joint.kind) {
                        JointKind.PRISMATIC, JointKind.REVOLUTE -> {
                            val base = if (joint.kind == JointKind.PRISMATIC) "PRISMATIC_PAIR" else "REVOLUTE_PAIR"
                            if (range == null) {
                                add(base, *head, *derived)
                            } else {
                                add("${base}_WITH_RANGE", *head, *derived, *range)
                            }
                        }
                        JointKind.SCREW -> {
                            val pitch = real(requireNotNull(joint.pitchMm))
                            if (range == null) {
                                add("SCREW_PAIR", *head, pitch)
                            } else {
                                add("SCREW_PAIR_WITH_RANGE", *head, pitch, *range)
                            }
                        }
                    }
                // Two name attributes: one of the representation item, one of the relationship.
                add(
                    "PAIR_REPRESENTATION_RELATIONSHIP",
                    text(joint.id),
                    text(""),
                    Part21Value.Unset,
                    linkRepresentations.getValue(joint.from),
                    linkRepresentations.getValue(joint.to),
                    pair,
                )
            }

        val representation =
            add(
                "MECHANISM_REPRESENTATION",
                text(mechanism.name),
                list(relationships),
                contexts.getValue(mechanism.ground),
                topology,
            )
        val property =
            add(
                "PRODUCT_DEFINITION_KINEMATICS",
                text(mechanism.name),
                Part21Value.Unset,
                Part21Value.Ref(context.productDefinitionId(mechanism.assembly)),
            )
        add(
            "KINEMATIC_PROPERTY_MECHANISM_REPRESENTATION",
            property,
            representation,
            linkRepresentations.getValue(mechanism.ground),
        )

        // One more representation per component: a link representation carries at most one shape association.
        for (link in mechanism.links) {
            for (usage in link.usages) {
                val written = context.usages[usage] ?: refuse("component '${shownName(usage.id)}' carries no geometry")
                val placed = axis(written.placement)
                val componentRepresentation =
                    add(
                        "RIGID_LINK_REPRESENTATION",
                        text(usage.id),
                        list(listOf(placed)),
                        contexts.getValue(link),
                        linkRefs.getValue(link),
                    )
                val transformation =
                    add(
                        "ITEM_DEFINED_TRANSFORMATION",
                        text(""),
                        text(""),
                        placed,
                        Part21Value.Ref(written.childOriginAxisId),
                    )
                val association =
                    addComplex(
                        listOf(
                            Part21InstancePart("KINEMATIC_LINK_REPRESENTATION_ASSOCIATION", emptyList()),
                            Part21InstancePart(
                                "REPRESENTATION_RELATIONSHIP",
                                listOf(
                                    text(""),
                                    text(""),
                                    componentRepresentation,
                                    Part21Value.Ref(written.childRepresentationId),
                                ),
                            ),
                            Part21InstancePart(
                                "REPRESENTATION_RELATIONSHIP_WITH_TRANSFORMATION",
                                listOf(transformation),
                            ),
                        ),
                    )
                val relation =
                    add(
                        "PRODUCT_DEFINITION_RELATIONSHIP_KINEMATICS",
                        text(usage.id),
                        Part21Value.Unset,
                        Part21Value.Ref(context.usageId(usage)),
                    )
                add("CONTEXT_DEPENDENT_KINEMATIC_LINK_REPRESENTATION", association, relation)
            }
        }
    }
}
