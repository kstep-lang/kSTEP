package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Vec3
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.util.IdentityHashMap

/** The id of the first assembly usage that [build] refers to; the next ones follow in link order. */
internal const val FIRST_USAGE_ID = 701

/** The product definition of the assembly that [build] refers to. */
internal const val ASSEMBLY_DEFINITION_ID = 700

internal const val CONTEXT_ID = 5
internal const val START = 1000

internal fun simple(
    id: Int,
    name: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, name, args.toList())

internal fun complex(
    id: Int,
    vararg parts: Pair<String, List<Part21Value>>,
) = Part21ComplexInstance(id, parts.map { Part21InstancePart(it.first, it.second) })

internal fun enumeration(name: String) = Part21Value.Enumeration(name)

// A geometric context as OCCT writes it: millimetre, radian, steradian and one uncertainty.
internal fun contextInstances(
    lengthPrefix: Part21Value = enumeration("MILLI"),
    angle: Part21Value = Part21Value.Unset,
): List<Part21EntityInstance> =
    listOf(
        complex(
            1,
            "LENGTH_UNIT" to emptyList(),
            "NAMED_UNIT" to listOf(Part21Value.Derived),
            "SI_UNIT" to listOf(lengthPrefix, enumeration("METRE")),
        ),
        complex(
            2,
            "NAMED_UNIT" to listOf(Part21Value.Derived),
            "PLANE_ANGLE_UNIT" to emptyList(),
            "SI_UNIT" to listOf(angle, enumeration("RADIAN")),
        ),
        complex(
            3,
            "NAMED_UNIT" to listOf(Part21Value.Derived),
            "SI_UNIT" to listOf(Part21Value.Unset, enumeration("STERADIAN")),
            "SOLID_ANGLE_UNIT" to emptyList(),
        ),
        simple(4, "UNCERTAINTY_MEASURE_WITH_UNIT"),
        complex(
            CONTEXT_ID,
            "GEOMETRIC_REPRESENTATION_CONTEXT" to listOf(Part21Value.Num("3")),
            "GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT" to listOf(Part21Value.ListValue(listOf(Part21Value.Ref(4)))),
            "GLOBAL_UNIT_ASSIGNED_CONTEXT" to
                listOf(Part21Value.ListValue((1..3).map { Part21Value.Ref(it) })),
            "REPRESENTATION_CONTEXT" to listOf(Part21Value.Str(""), Part21Value.Str("")),
        ),
    )

internal fun geometricUsages(mechanism: Mechanism): List<NextAssemblyUsageOccurrence> =
    mechanism.links.flatMap { it.usages }

internal fun build(
    mechanism: Mechanism,
    context: List<Part21EntityInstance> = contextInstances(),
): List<Part21EntityInstance> {
    val usages = IdentityHashMap<NextAssemblyUsageOccurrence, KinematicUsage>()
    geometricUsages(mechanism).forEachIndexed { i, u ->
        usages[u] = KinematicUsage(RigidPlacement(Vec3(i.toDouble(), 2.0, 3.0)), 900 + i, 800 + i)
    }
    return Ap242Kinematics.build(
        listOf(mechanism),
        KinematicsContext(
            startId = START,
            byId = context.associateBy { it.id },
            sharedContextId = CONTEXT_ID,
            productDefinitionId = { ASSEMBLY_DEFINITION_ID },
            usageId = { u -> FIRST_USAGE_ID + geometricUsages(mechanism).indexOfFirst { it === u } },
            usages = usages,
        ),
    )
}
