package dev.kstep.shape.validation

import dev.kstep.shape.Vec3
import dev.kstep.shape.pmi.millimetreContext
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

internal fun str(text: String) = Part21Value.Str(text)

internal fun ref(id: Int) = Part21Value.Ref(id)

internal fun num(text: String) = Part21Value.Num(text)

internal fun simple(
    id: Int,
    name: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, name, args.toList())

internal fun listOfRefs(vararg ids: Int) = Part21Value.ListValue(ids.map { ref(it) })

/** Product chain with its shape; ids base..base+3 = PRODUCT, formation, PRODUCT_DEFINITION, PRODUCT_DEFINITION_SHAPE. */
internal fun product(
    base: Int,
    name: String,
): List<Part21EntityInstance> =
    listOf(
        simple(base, "PRODUCT", str("$name-id"), str(name), Part21Value.Unset, listOfRefs()),
        simple(base + 1, "PRODUCT_DEFINITION_FORMATION", str("F"), Part21Value.Unset, ref(base)),
        simple(base + 2, "PRODUCT_DEFINITION", str("D"), Part21Value.Unset, ref(base + 1), ref(999)),
        simple(base + 3, "PRODUCT_DEFINITION_SHAPE", str(""), Part21Value.Unset, ref(base + 2)),
    )

/** Context 1 (millimetres, unit 2) and a shape representation 3. */
internal fun baseFile(): List<Part21EntityInstance> =
    millimetreContext(1, 2) + simple(3, "SHAPE_REPRESENTATION", str(""), listOfRefs(), ref(1))

internal val PROPERTIES = PartProperties(1000.0, 600.0, Vec3(1.0, 2.0, 3.5))
