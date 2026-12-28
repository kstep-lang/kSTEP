package dev.kstep.shape.importer

import dev.kstep.shape.Ap242Units
import dev.kstep.shape.Vec3
import dev.kstep.shape.validation.GvpNames
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.util.Locale

internal enum class GvpKind { VOLUME, AREA, CENTROID }

/** A value the file states, or why it cannot be used. */
internal sealed interface Stated<out T> {
    class Value<T>(
        val value: T,
    ) : Stated<T>

    class Unusable(
        val reason: String,
    ) : Stated<Nothing>
}

/** The stated values of one product definition, converted to mm, mm2 and mm3; `null` means not stated. */
internal class StatedProperties(
    val volume: Stated<Double>?,
    val area: Stated<Double>?,
    val centroid: Stated<Vec3>?,
)

internal class ValidationPropertyRead(
    val byProductDefinition: Map<Int, StatedProperties>,
    /** Product name per key of [byProductDefinition]; `null` if it is not unique in the file. */
    val productNameOf: Map<Int, String?>,
    val assemblyDefinitions: Set<Int>,
    val productDefinitionCount: Int,
    /** Properties of assemblies, instances or shape aspects: recognised, but not compared. */
    val notEvaluated: Int,
    val unrecognised: Int,
    val truncated: Boolean,
    val present: Boolean,
)

/**
 * Reads the geometric validation properties of a foreign file (ADR-0223). Pure, linear in the number of instances,
 * no recursion, no text of the file in any result except the product names. Instances may be shared by very many
 * properties, so everything read per property is bounded: item lists, names, number lexemes and the parts of complex
 * instances.
 */
internal object ValidationPropertyReader {
    const val MAX_PROPERTIES = 30_000
    const val MAX_ITEMS_PER_REPRESENTATION = 16

    private const val CHECKPOINT_MASK = 0xFF

    // no name of GvpNames is longer; lower casing never shortens a string
    private val MAX_NAME_LENGTH =
        listOf(
            GvpNames.PROPERTY,
            GvpNames.VOLUME,
            GvpNames.VOLUME_ITEM,
            GvpNames.AREA,
            GvpNames.AREA_ITEM,
            GvpNames.CENTROID,
            GvpNames.CENTROID_ITEM,
        ).maxOf { it.length }

    // not empty and none of GvpNames
    private const val OTHER_NAME = "?"

    private val NOTHING =
        ValidationPropertyRead(emptyMap(), emptyMap(), emptySet(), 0, 0, 0, truncated = false, present = false)

    fun read(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit = {},
    ): ValidationPropertyRead {
        var steps = 0
        val tick = { if ((steps++ and CHECKPOINT_MASK) == 0) checkpoint() }

        val definitions = HashMap<Int, Part21SimpleInstance>()
        for (i in instances) {
            tick()
            if (i is Part21SimpleInstance && i.entityName == "PROPERTY_DEFINITION" && isProperty(i)) {
                definitions[i.id] = i
            }
        }
        // nothing stated: no further work and no map of all instances
        if (definitions.isEmpty()) return NOTHING

        val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        val assemblies = HashSet<Int>()
        val productNames = HashMap<String, Int>()
        var productDefinitions = 0
        for (i in instances) {
            tick()
            byId[i.id] = i
            if (i !is Part21SimpleInstance) continue
            when (i.entityName) {
                "NEXT_ASSEMBLY_USAGE_OCCURRENCE" -> ref(i, 3)?.let { assemblies.add(it) }
                "PRODUCT_DEFINITION", "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS" -> productDefinitions++
                "PRODUCT" -> productName(i)?.let { productNames.merge(it, 1, Int::plus) }
            }
        }

        val volumes = HashMap<Int, Stated<Double>>()
        val areas = HashMap<Int, Stated<Double>>()
        val centroids = HashMap<Int, Stated<Vec3>>()
        var properties = 0
        var notEvaluated = 0
        var unrecognised = 0
        var truncated = false
        for (link in instances) {
            tick()
            if (link !is Part21SimpleInstance || link.entityName != "PROPERTY_DEFINITION_REPRESENTATION") continue
            val definition = ref(link, 0)?.let { definitions[it] } ?: continue
            if (++properties > MAX_PROPERTIES) {
                truncated = true
                break
            }
            val target = ref(definition, 2)?.let { byId[it] } as? Part21SimpleInstance
            val productDefinition =
                when (target?.entityName) {
                    "PRODUCT_DEFINITION_SHAPE" -> ref(target, 2)?.let { byId[it] } as? Part21SimpleInstance
                    "SHAPE_ASPECT", "NEXT_ASSEMBLY_USAGE_OCCURRENCE",
                    "PRODUCT_DEFINITION", "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS",
                    -> {
                        notEvaluated++
                        continue
                    }
                    else -> null
                }
            when (productDefinition?.entityName) {
                "PRODUCT_DEFINITION", "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS" -> Unit
                "NEXT_ASSEMBLY_USAGE_OCCURRENCE" -> {
                    notEvaluated++
                    continue
                }
                else -> {
                    unrecognised++
                    continue
                }
            }
            val id = productDefinition.id
            if (id in assemblies) {
                notEvaluated++
                continue
            }
            val representation = ref(link, 1)?.let { byId[it] } as? Part21SimpleInstance
            val items = (representation?.args?.getOrNull(1) as? Part21Value.ListValue)?.items
            val representationName = representation?.let { text(it, 0) }?.let(::normalised)
            if (representation == null ||
                representation.entityName !in REPRESENTATION_NAMES ||
                items == null ||
                representationName == null ||
                items.isEmpty() ||
                // the size is checked before the list is walked: it may be shared by very many properties
                items.size > MAX_ITEMS_PER_REPRESENTATION
            ) {
                unrecognised++
                continue
            }
            for (entry in items) {
                tick()
                val item = (entry as? Part21Value.Ref)?.let { byId[it.id] } as? Part21SimpleInstance
                when (item?.let { kindOf(it, representationName) }) {
                    GvpKind.VOLUME -> put(volumes, id, measure(byId, item, "VOLUME_MEASURE", 3))
                    GvpKind.AREA -> put(areas, id, measure(byId, item, "AREA_MEASURE", 2))
                    GvpKind.CENTROID -> put(centroids, id, point(byId, item, ref(representation, 2)))
                    null -> unrecognised++
                }
            }
        }

        val keys = volumes.keys + areas.keys + centroids.keys
        return ValidationPropertyRead(
            keys.associateWith { StatedProperties(volumes[it], areas[it], centroids[it]) },
            keys.associateWith { id ->
                tick()
                nameOfDefinition(byId, id)?.takeIf { productNames[it] == 1 }
            },
            assemblies,
            productDefinitions,
            notEvaluated,
            unrecognised,
            truncated,
            present = true,
        )
    }

    private val REPRESENTATION_NAMES = setOf("REPRESENTATION", "SHAPE_REPRESENTATION")

    // the length is checked before the copy: a long name may be shared by very many properties
    private fun normalised(name: String): String =
        if (name.length > MAX_NAME_LENGTH) OTHER_NAME else name.lowercase(Locale.ROOT).replace('_', ' ')

    private fun isProperty(definition: Part21SimpleInstance): Boolean =
        text(definition, 0)?.let(::normalised) == GvpNames.PROPERTY

    private fun ref(
        instance: Part21SimpleInstance,
        index: Int,
    ): Int? = (instance.args.getOrNull(index) as? Part21Value.Ref)?.id

    private fun text(
        instance: Part21SimpleInstance,
        index: Int,
    ): String? = (instance.args.getOrNull(index) as? Part21Value.Str)?.text

    private fun productName(product: Part21SimpleInstance): String? =
        text(product, 1)?.takeIf { it.isNotEmpty() } ?: text(product, 0)

    internal fun nameOfDefinition(
        byId: Map<Int, Part21EntityInstance>,
        id: Int,
    ): String? {
        val definition = byId[id] as? Part21SimpleInstance ?: return null
        val formation = ref(definition, 2)?.let { byId[it] } as? Part21SimpleInstance ?: return null
        if (!formation.entityName.startsWith("PRODUCT_DEFINITION_FORMATION")) return null
        val product = ref(formation, 2)?.let { byId[it] } as? Part21SimpleInstance ?: return null
        return if (product.entityName == "PRODUCT") productName(product) else null
    }

    // Item name and representation name must both fit; anything else (bounding box corners, "wetted area measure",
    // independent areas) is not one of the three values.
    private fun kindOf(
        item: Part21SimpleInstance,
        representationName: String,
    ): GvpKind? {
        val name = text(item, 0)?.let(::normalised) ?: return null

        fun fits(expected: String) = representationName.isEmpty() || representationName == expected
        return when {
            item.entityName == "MEASURE_REPRESENTATION_ITEM" && name == GvpNames.VOLUME_ITEM ->
                GvpKind.VOLUME.takeIf { fits(GvpNames.VOLUME) }
            item.entityName == "MEASURE_REPRESENTATION_ITEM" && name == GvpNames.AREA_ITEM ->
                GvpKind.AREA.takeIf { fits(GvpNames.AREA) }
            item.entityName == "CARTESIAN_POINT" && name == GvpNames.CENTROID_ITEM ->
                GvpKind.CENTROID.takeIf { fits(GvpNames.CENTROID) }
            else -> null
        }
    }

    // A second statement of the same value makes it unusable, also with equal numbers.
    private fun <T> put(
        target: MutableMap<Int, Stated<T>>,
        id: Int,
        value: Stated<T>,
    ) {
        target[id] = if (id in target) Stated.Unusable("given more than once") else value
    }

    private fun measure(
        byId: Map<Int, Part21EntityInstance>,
        item: Part21SimpleInstance,
        type: String,
        exponent: Int,
    ): Stated<Double> {
        val typed = item.args.getOrNull(1) as? Part21Value.Typed
        if (typed == null || typed.keyword != type) return Stated.Unusable("wrong measure type")
        val number = number(typed.args.singleOrNull()) ?: return Stated.Unusable("value not usable")
        val factor = derivedFactor(byId, ref(item, 2), exponent) ?: return Stated.Unusable("unit not usable")
        val value = number * factor
        return if (value.isFinite()) Stated.Value(value) else Stated.Unusable("value not usable")
    }

    private fun number(value: Part21Value?): Double? =
        (value as? Part21Value.Num)?.let(Ap242Units::number)?.takeIf { it.isFinite() }

    // A derived unit with exactly one length element of exactly this exponent; never assumed to be millimetres.
    private fun derivedFactor(
        byId: Map<Int, Part21EntityInstance>,
        unitId: Int?,
        exponent: Int,
    ): Double? {
        val elements =
            when (val unit = unitId?.let { byId[it] }) {
                is Part21SimpleInstance ->
                    unit.args.getOrNull(0).takeIf { unit.entityName in DERIVED_UNIT_NAMES }
                is Part21ComplexInstance ->
                    Ap242Units
                        .boundedParts(unit)
                        ?.firstOrNull { it.entityName == "DERIVED_UNIT" }
                        ?.args
                        ?.getOrNull(0)
                null -> null
            }
        val only = (elements as? Part21Value.ListValue)?.items?.singleOrNull() as? Part21Value.Ref ?: return null
        val element = byId[only.id] as? Part21SimpleInstance ?: return null
        if (element.entityName != "DERIVED_UNIT_ELEMENT") return null
        if (number(element.args.getOrNull(1)) != exponent.toDouble()) return null
        val length = ref(element, 0)?.let { Ap242Units.lengthFactorToMm(byId, it) } ?: return null
        var factor = 1.0
        repeat(exponent) { factor *= length }
        return factor.takeIf { it.isFinite() && it > 0.0 }
    }

    private val DERIVED_UNIT_NAMES = setOf("DERIVED_UNIT", "VOLUME_UNIT", "AREA_UNIT")

    private fun point(
        byId: Map<Int, Part21EntityInstance>,
        item: Part21SimpleInstance,
        contextId: Int?,
    ): Stated<Vec3> {
        val coordinates = (item.args.getOrNull(1) as? Part21Value.ListValue)?.items
        if (coordinates == null || coordinates.size != 3) return Stated.Unusable("value not usable")
        val factor =
            contextId?.let { Ap242Units.contextLengthFactorToMm(byId, it) }
                ?: return Stated.Unusable("unit not usable")
        val scaled = coordinates.map { number(it)?.let { n -> n * factor } }
        if (scaled.any { it == null || !it.isFinite() }) return Stated.Unusable("value not usable")
        return Stated.Value(Vec3(scaled[0]!!, scaled[1]!!, scaled[2]!!))
    }
}
