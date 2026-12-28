package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.shape.PlacedInstance
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.UsagePlacement
import java.util.IdentityHashMap

// Shared by the travel check of `kstep motion` (ADR-0219) and the motion of the desktop (ADR-0225). Pure: no OCCT call.

/** Where one instance is during a travel: [world] . motion of its link . [rest]. Experimental until 1.0. */
class MovingInstance(
    /** The link of the moving mechanism that carries the instance, `null` if none does. */
    val link: Link?,
    /** The placements above the component of the mechanism. */
    val world: RigidPlacement,
    private val rest: RigidPlacement,
    /** The place(...) position, as the expansion composed it. */
    val reference: RigidPlacement,
) {
    fun pose(position: SolvedPosition): RigidPlacement {
        val motion = link?.let { position.motionOf(it) }
        return if (motion == null || motion.isIdentity) reference else chain(chain(world, motion), rest)
    }
}

private fun chain(
    outer: RigidPlacement,
    inner: RigidPlacement,
): RigidPlacement =
    when {
        inner.isIdentity -> outer
        outer.isIdentity -> inner
        else -> outer.then(inner)
    }

/** For each instance its link in [mechanism] and the placements on both sides of the component that moves. */
fun movingInstances(
    instances: List<PlacedInstance>,
    placements: List<UsagePlacement>,
    mechanism: Mechanism,
): List<MovingInstance> {
    val linkOf = IdentityHashMap<NextAssemblyUsageOccurrence, Link>()
    for (link in mechanism.links) link.usages.forEach { linkOf[it] = link }
    val placementOf = IdentityHashMap<NextAssemblyUsageOccurrence, RigidPlacement>()
    placements.forEach { placementOf[it.usage] = it.placement }

    fun composed(usages: List<NextAssemblyUsageOccurrence>): RigidPlacement =
        usages.fold(RigidPlacement.IDENTITY) { outer, usage ->
            chain(outer, placementOf[usage] ?: RigidPlacement.IDENTITY)
        }
    return instances.map { instance ->
        val path = instance.usagePath
        val index = path.indexOfFirst { linkOf.containsKey(it) }
        if (index < 0) {
            MovingInstance(null, RigidPlacement.IDENTITY, instance.placement, instance.placement)
        } else {
            MovingInstance(
                linkOf[path[index]],
                composed(path.subList(0, index)),
                composed(path.subList(index, path.size)),
                instance.placement,
            )
        }
    }
}
