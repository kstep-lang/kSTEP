package dev.kstep.shape.pmi

/**
 * The attribute layout of the AP242 PMI entities that [Ap242Pmi] writes, as read in ADR-0164 wave 6g.
 *
 * Provenance: schema identifier `{ 1 0 10303 442 3 1 4 }`, "AP242 Edition 2 MIM long form", file
 * `ap242ed2_dis2_mim_lf_v1.101.exp` (ISO TC184/SC4/WG12 N10517). That file is a DIS2 draft, not the final standard,
 * and its licence is unclear. This table is derived by hand and is not an excerpt: it only records facts about the
 * layout (entity names, supertype, attribute names, order, kind, whether an attribute is OPTIONAL and which entities a
 * reference may point to). No rule text, comment or ordering from the file is copied.
 */
internal enum class AttrKind { REF, STR, ENUM, LIST, VALUE }

internal data class Attr(
    val name: String,
    val kind: AttrKind,
    val optional: Boolean = false,
    /** For a REF (or the items of a LIST of refs): the entities a resolved reference may point at. */
    val refTo: Set<String> = emptySet(),
)

internal data class EntityLayout(
    val name: String,
    val supertype: String?,
    val ownAttributes: List<Attr>,
)

internal object Ap242PmiSchemaTable {
    private val ASPECTS = setOf("SHAPE_ASPECT", "DATUM", "DATUM_FEATURE", "COMPOSITE_SHAPE_ASPECT", "DATUM_SYSTEM")
    private val DIMENSIONS = setOf("DIMENSIONAL_LOCATION", "DIMENSIONAL_SIZE")
    private val LENGTH = setOf("LENGTH_MEASURE_WITH_UNIT")
    private val SYSTEM = setOf("DATUM_SYSTEM")

    private fun s(
        name: String,
        optional: Boolean = false,
    ) = Attr(name, AttrKind.STR, optional)

    private fun e(name: String) = Attr(name, AttrKind.ENUM)

    private fun r(
        name: String,
        vararg to: String,
        optional: Boolean = false,
    ) = Attr(name, AttrKind.REF, optional, to.toSet())

    private fun l(
        name: String,
        refTo: Set<String> = emptySet(),
        optional: Boolean = false,
    ) = Attr(name, AttrKind.LIST, optional, refTo)

    private fun layout(
        name: String,
        supertype: String?,
        vararg attrs: Attr,
    ) = EntityLayout(name, supertype, attrs.toList())

    private val formKinds =
        listOf("FLATNESS_TOLERANCE", "CYLINDRICITY_TOLERANCE", "STRAIGHTNESS_TOLERANCE").map {
            layout(it, "GEOMETRIC_TOLERANCE")
        }
    private val datumKinds =
        listOf("PARALLELISM_TOLERANCE", "PERPENDICULARITY_TOLERANCE").map {
            layout(it, "GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE")
        }

    val layouts: Map<String, EntityLayout> =
        (
            listOf(
                layout("REPRESENTATION_ITEM", null, s("name")),
                layout(
                    "SHAPE_ASPECT",
                    null,
                    s("name"),
                    s("description", true),
                    r("of_shape", "PRODUCT_DEFINITION_SHAPE"),
                    e("product_definitional"),
                ),
                layout("DATUM", "SHAPE_ASPECT", s("identification")),
                layout("DATUM_FEATURE", "SHAPE_ASPECT"),
                layout("COMPOSITE_SHAPE_ASPECT", "SHAPE_ASPECT"),
                layout(
                    "SHAPE_ASPECT_RELATIONSHIP",
                    null,
                    s("name"),
                    s("description", true),
                    Attr("relating_shape_aspect", AttrKind.REF, false, ASPECTS),
                    Attr("related_shape_aspect", AttrKind.REF, false, ASPECTS),
                ),
                layout("DIMENSIONAL_LOCATION", "SHAPE_ASPECT_RELATIONSHIP"),
                layout("DIMENSIONAL_SIZE", null, Attr("applies_to", AttrKind.REF, false, ASPECTS), s("name")),
                layout(
                    "DIMENSIONAL_CHARACTERISTIC_REPRESENTATION",
                    null,
                    Attr("dimension", AttrKind.REF, false, DIMENSIONS),
                    r("representation", "SHAPE_DIMENSION_REPRESENTATION"),
                ),
                layout("REPRESENTATION", null, s("name"), l("items"), r("context_of_items")),
                layout("SHAPE_DIMENSION_REPRESENTATION", "REPRESENTATION"),
                layout("MEASURE_WITH_UNIT", null, Attr("value_component", AttrKind.VALUE), r("unit_component")),
                layout("LENGTH_MEASURE_WITH_UNIT", "MEASURE_WITH_UNIT"),
                layout("MEASURE_REPRESENTATION_ITEM", null),
                layout(
                    "TOLERANCE_VALUE",
                    null,
                    Attr("lower_bound", AttrKind.REF, false, LENGTH),
                    Attr("upper_bound", AttrKind.REF, false, LENGTH),
                ),
                layout(
                    "PLUS_MINUS_TOLERANCE",
                    null,
                    r("range", "TOLERANCE_VALUE"),
                    Attr("toleranced_dimension", AttrKind.REF, false, DIMENSIONS),
                ),
                layout(
                    "ITEM_IDENTIFIED_REPRESENTATION_USAGE",
                    null,
                    s("name"),
                    s("description", true),
                    Attr("definition", AttrKind.REF, false, ASPECTS),
                    r("used_representation"),
                    Attr("identified_item", AttrKind.LIST),
                ),
                layout("GEOMETRIC_ITEM_SPECIFIC_USAGE", "ITEM_IDENTIFIED_REPRESENTATION_USAGE"),
                layout(
                    "GEOMETRIC_TOLERANCE",
                    null,
                    s("name"),
                    s("description", true),
                    Attr("magnitude", AttrKind.REF, true, LENGTH),
                    Attr("toleranced_shape_aspect", AttrKind.REF, false, setOf("SHAPE_ASPECT")),
                ),
                layout("GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE", "GEOMETRIC_TOLERANCE", l("datum_system", SYSTEM)),
                layout("POSITION_TOLERANCE", "GEOMETRIC_TOLERANCE"),
                layout("DATUM_SYSTEM", "SHAPE_ASPECT", l("constituents", setOf("DATUM_REFERENCE_COMPARTMENT"))),
                layout(
                    "DATUM_REFERENCE_COMPARTMENT",
                    "SHAPE_ASPECT",
                    r("base", "DATUM"),
                    l("modifiers", optional = true),
                ),
            ) + formKinds + datumKinds
        ).associateBy { it.name }

    /** The attributes of [name] with the supertype attributes first. */
    fun flattened(name: String): List<Attr>? {
        val own = layouts[name] ?: return null
        val parent = own.supertype?.let { flattened(it) } ?: emptyList()
        return parent + own.ownAttributes
    }
}
