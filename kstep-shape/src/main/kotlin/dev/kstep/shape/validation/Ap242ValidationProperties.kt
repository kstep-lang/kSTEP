package dev.kstep.shape.validation

import dev.kstep.shape.Ap242Units
import dev.kstep.shape.IdAllocator
import dev.kstep.shape.MillimetreLookup
import dev.kstep.shape.Vec3
import dev.kstep.shape.stepReal
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/** Stated or computed values of one part, in mm, mm2, mm3. */
internal class PartProperties(
    val volume: Double,
    val area: Double,
    val centroid: Vec3,
)

/** One part to write values for: its `PRODUCT_DEFINITION_SHAPE` and its shape representation. */
internal class ValidationPropertyTarget(
    val productDefinitionShapeId: Int,
    val representationId: Int,
    val properties: PartProperties,
)

/** The names of the CAx-IF recommended practice for geometric validation properties (ADR-0223). */
internal object GvpNames {
    const val PROPERTY = "geometric validation property"
    const val VOLUME = "volume"
    const val VOLUME_ITEM = "volume measure"
    const val AREA = "surface area"
    const val AREA_ITEM = "surface area measure"
    const val CENTROID = "centroid"
    const val CENTROID_ITEM = "centre point"
}

/** Writes the geometric validation properties (volume, surface area, centroid) of parts (ADR-0223). No OCCT here. */
internal object Ap242ValidationProperties {
    /**
     * The instances for [targets], with ids from [startId]. Two derived units are written once per file, twelve
     * instances per part.
     *
     * @throws ValidationPropertyException ([KStepExchangeCodes.NOT_EXPORTABLE]) if a context is not millimetres.
     */
    fun build(
        targets: List<ValidationPropertyTarget>,
        startId: Int,
        byId: Map<Int, Part21EntityInstance>,
    ): List<Part21EntityInstance> {
        if (targets.isEmpty()) return emptyList()
        val contexts =
            targets.map { target ->
                val contextId =
                    (
                        (byId[target.representationId] as? Part21SimpleInstance)?.args?.getOrNull(2)
                            as? Part21Value.Ref
                    )?.id ?: refuse("a part has no representation context")
                val unit =
                    Ap242Units.millimetreUnit(byId, contextId) as? MillimetreLookup.Millimetre
                        ?: refuse("the length unit of the geometry is not the millimetre")
                contextId to unit.unitId
            }
        val ids = IdAllocator(startId)
        val out = ArrayList<Part21EntityInstance>(4 + targets.size * INSTANCES_PER_PART)

        fun add(
            entity: String,
            vararg args: Part21Value,
        ): Part21Value.Ref {
            val id = ids.next()
            out += Part21SimpleInstance(id, entity, args.toList())
            return Part21Value.Ref(id)
        }

        val millimetre = Part21Value.Ref(contexts.first().second)

        fun derivedUnit(exponent: Double): Part21Value.Ref {
            val element = add("DERIVED_UNIT_ELEMENT", millimetre, Part21Value.Num(stepReal(exponent)))
            return add("DERIVED_UNIT", Part21Value.ListValue(listOf(element)))
        }
        val cubic = derivedUnit(3.0)
        val square = derivedUnit(2.0)

        for ((index, target) in targets.withIndex()) {
            val context = Part21Value.Ref(contexts[index].first)
            val shape = Part21Value.Ref(target.productDefinitionShapeId)

            fun property(
                name: String,
                item: Part21Value.Ref,
            ) {
                val representation =
                    add("REPRESENTATION", Part21Value.Str(name), Part21Value.ListValue(listOf(item)), context)
                val definition =
                    add("PROPERTY_DEFINITION", Part21Value.Str(GvpNames.PROPERTY), Part21Value.Str(name), shape)
                add("PROPERTY_DEFINITION_REPRESENTATION", definition, representation)
            }

            fun measure(
                itemName: String,
                type: String,
                value: Double,
                unit: Part21Value.Ref,
            ): Part21Value.Ref =
                add(
                    "MEASURE_REPRESENTATION_ITEM",
                    Part21Value.Str(itemName),
                    Part21Value.Typed(type, listOf(Part21Value.Num(stepReal(value)))),
                    unit,
                )

            val p = target.properties
            property(GvpNames.VOLUME, measure(GvpNames.VOLUME_ITEM, "VOLUME_MEASURE", p.volume, cubic))
            property(GvpNames.AREA, measure(GvpNames.AREA_ITEM, "AREA_MEASURE", p.area, square))
            val point =
                add(
                    "CARTESIAN_POINT",
                    Part21Value.Str(GvpNames.CENTROID_ITEM),
                    Part21Value.ListValue(
                        listOf(p.centroid.x, p.centroid.y, p.centroid.z).map { Part21Value.Num(stepReal(it)) },
                    ),
                )
            property(GvpNames.CENTROID, point)
        }
        return out
    }

    private const val INSTANCES_PER_PART = 12

    private fun refuse(message: String): Nothing =
        throw ValidationPropertyException(
            KStepExchangeCodes.NOT_EXPORTABLE,
            "validation properties cannot be written: $message. Nothing was written.",
        )
}
