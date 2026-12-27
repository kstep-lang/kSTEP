package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.AssemblyInterference
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.UsagePlacement
import java.util.IdentityHashMap

/** The placements of an assembly in one solved position (ADR-0218). Experimental until 1.0. */
object MechanismPlacements {
    /**
     * [placements] with every component of a moving link moved: `motion . oldPlacement`, replaced in place; a component
     * without an entry gets one at the end, but only if it carries a body ([withBody], itself or a descendant), because
     * a placement on an empty component is an error of the export. Links that do not move keep their entries as they
     * are, so the reference position returns the given list.
     *
     * @throws KinematicsException if something moves but no moved component carries a body.
     */
    fun at(
        position: SolvedPosition,
        roots: List<Any>,
        withBody: Collection<ProductDefinition>,
        placements: List<UsagePlacement>,
    ): List<UsagePlacement> {
        val motionOf = IdentityHashMap<NextAssemblyUsageOccurrence, RigidPlacement>()
        val moved = ArrayList<NextAssemblyUsageOccurrence>()
        for (link in position.mechanism.links) {
            val motion = position.motionOf(link)
            if (motion.isIdentity) continue
            for (usage in link.usages) {
                motionOf[usage] = motion
                moved += usage
            }
        }
        if (moved.isEmpty()) return placements
        val carriers =
            AssemblyInterference.withAncestors(roots.filterIsInstance<NextAssemblyUsageOccurrence>(), withBody)
        if (moved.none { carriers.containsKey(it.relatedProductDefinition) }) {
            kinematicsError(
                KStepKinematicsCodes.NOTHING_MOVES,
                "joint '${position.requested.jointId}' = ${position.requested.value} moves no component with a body",
            )
        }
        val placed = IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>()
        val result = ArrayList<UsagePlacement>(placements.size + moved.size)
        for (entry in placements) {
            val motion = motionOf[entry.usage]
            placed[entry.usage] = true
            result +=
                if (motion == null) {
                    entry
                } else {
                    UsagePlacement(entry.usage, MechanismSolver.compose(motion, entry.placement))
                }
        }
        for (usage in moved) {
            if (placed.containsKey(usage) || !carriers.containsKey(usage.relatedProductDefinition)) continue
            result += UsagePlacement(usage, motionOf.getValue(usage))
        }
        return result
    }
}

/** Checks the mechanisms of a model against its registered assembly usages (ADR-0218). Experimental until 1.0. */
object MechanismStructure {
    fun validate(
        mechanisms: List<Mechanism>,
        roots: List<Any>,
    ) {
        if (mechanisms.isEmpty()) return
        if (mechanisms.size > KinematicsLimits.MAX_MECHANISMS) {
            kinematicsError(KStepKinematicsCodes.LIMIT, "more than ${KinematicsLimits.MAX_MECHANISMS} mechanisms")
        }
        val registered = IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>()
        val ordered = ArrayList<NextAssemblyUsageOccurrence>()
        for (root in roots) {
            if (root is NextAssemblyUsageOccurrence && registered.put(root, true) == null) ordered += root
        }
        val usedBy = IdentityHashMap<Any, MutableList<NextAssemblyUsageOccurrence>>()
        for (usage in ordered) usedBy.getOrPut(usage.relatedProductDefinition) { mutableListOf() } += usage
        val assemblies = IdentityHashMap<ProductDefinition, Boolean>()
        val jointIds = HashSet<String>()
        for (mechanism in mechanisms) {
            if (assemblies.put(mechanism.assembly, true) != null) {
                kinematicsError(
                    KStepKinematicsCodes.DUPLICATE,
                    "assembly '${shownName(mechanism.assembly.id)}' has a second mechanism",
                )
            }
            for (joint in mechanism.joints) {
                if (!jointIds.add(joint.id)) {
                    kinematicsError(
                        KStepKinematicsCodes.DUPLICATE,
                        "joint id '${joint.id}' is used by two mechanisms",
                    )
                }
            }
            requireComponents(mechanism, ordered, registered)
            requireSingleUse(mechanism.assembly, usedBy)
        }
    }

    private fun requireComponents(
        mechanism: Mechanism,
        ordered: List<NextAssemblyUsageOccurrence>,
        registered: IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>,
    ) {
        val linked = IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>()
        for (link in mechanism.links) {
            for (usage in link.usages) {
                val parent: Any = usage.relatingProductDefinition
                val child: Any = usage.relatedProductDefinition
                if (parent !== mechanism.assembly) {
                    component("component '${shownName(usage.id)}' is not a component of the assembly of the mechanism")
                }
                if (!registered.containsKey(usage)) {
                    component("component '${shownName(usage.id)}' is not registered with root(...)")
                }
                if (child !is ProductDefinition) {
                    component("component '${shownName(usage.id)}' is not a product definition")
                }
                linked[usage] = true
            }
        }
        for (usage in ordered) {
            val parent: Any = usage.relatingProductDefinition
            if (parent === mechanism.assembly && !linked.containsKey(usage)) {
                component("component '${shownName(usage.id)}' of the assembly is in no link")
            }
        }
    }

    private fun component(message: String): Nothing = kinematicsError(KStepKinematicsCodes.COMPONENT, message)

    // Upwards from the assembly, one usage per level at most (iterative).
    private fun requireSingleUse(
        assembly: ProductDefinition,
        usedBy: IdentityHashMap<Any, MutableList<NextAssemblyUsageOccurrence>>,
    ) {
        val visited = IdentityHashMap<Any, Boolean>()
        var node: Any = assembly
        while (true) {
            if (visited.put(node, true) != null) {
                kinematicsError(KStepKinematicsCodes.ASSEMBLY_REUSED, "the assembly is part of a usage cycle")
            }
            val uses = usedBy[node] ?: return
            if (uses.size > 1) {
                kinematicsError(
                    KStepKinematicsCodes.ASSEMBLY_REUSED,
                    "the assembly of the mechanism (or an assembly above it) is used more than once",
                )
            }
            node = uses.single().relatingProductDefinition
        }
    }
}
