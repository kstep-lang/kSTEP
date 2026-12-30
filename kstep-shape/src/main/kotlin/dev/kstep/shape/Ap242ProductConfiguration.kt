package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * Writes product concepts and configuration items with their designs (ADR-0238):
 *
 * ```
 * PRODUCT_CONCEPT_CONTEXT('unspecified', #application_context, segment)
 * PRODUCT_CONCEPT(id, name, description|$, #context)
 * CONFIGURATION_ITEM(id, name, description|$, #concept, purpose|$)
 * CONFIGURATION_DESIGN(#item, #formation)
 * ```
 *
 * No OCCT here. The argument order follows the OCCT classes of the same names and was checked against the AP242 schema
 * (ADR-0238).
 */
internal object Ap242ProductConfiguration {
    const val CONTEXT = "PRODUCT_CONCEPT_CONTEXT"
    const val CONCEPT = "PRODUCT_CONCEPT"
    const val ITEM = "CONFIGURATION_ITEM"
    const val DESIGN = "CONFIGURATION_DESIGN"
    private const val CONTEXT_NAME = "unspecified"

    private val FORBIDDEN_IN_TEXT =
        setOf(
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.SURROGATE.toInt(),
        )

    /**
     * To be called before the first OCCT call. No value appears in a message.
     *
     * @throws ShapeExportException if a text is blank (an optional one: empty or blank), too long or holds characters
     *   that cannot be written, an item id repeats, two concept objects share an id, an item has no design or repeats
     *   one, or a limit of [ConfigurationItem] is exceeded.
     */
    fun check(items: List<ConfigurationItem>) {
        if (items.size > ConfigurationItem.MAX_ITEMS) {
            throw ShapeExportException("more than ${ConfigurationItem.MAX_ITEMS} configuration items")
        }
        val itemIds = HashSet<String>()
        val conceptOfId = HashMap<String, ProductConcept>()
        var total = 0
        for (item in items) {
            checkConcept(item.concept, conceptOfId)
            require(item.id, ConfigurationItem.MAX_ID_CHARS, "configuration item id")
            require(item.name, ConfigurationItem.MAX_TEXT_CHARS, "configuration item name")
            item.description?.let { require(it, ConfigurationItem.MAX_TEXT_CHARS, "configuration item description") }
            item.purpose?.let { require(it, ConfigurationItem.MAX_TEXT_CHARS, "configuration item purpose") }
            if (!itemIds.add(item.id)) throw ShapeExportException("a configuration item id is repeated")
            if (item.designs.isEmpty()) throw ShapeExportException("a configuration item has no design")
            if (item.designs.size > ConfigurationItem.MAX_DESIGNS_PER_ITEM) {
                throw ShapeExportException(
                    "a configuration item has more than ${ConfigurationItem.MAX_DESIGNS_PER_ITEM} designs",
                )
            }
            total += item.designs.size
            if (total > ConfigurationItem.MAX_DESIGNS_TOTAL) {
                throw ShapeExportException("more than ${ConfigurationItem.MAX_DESIGNS_TOTAL} configuration designs")
            }
            val formations = java.util.IdentityHashMap<ProductDefinitionFormation, Boolean>()
            for (design in item.designs) {
                if (formations.put(design.formation, true) != null) {
                    throw ShapeExportException("a configuration item names one revision twice")
                }
            }
        }
    }

    private fun checkConcept(
        concept: ProductConcept,
        conceptOfId: HashMap<String, ProductConcept>,
    ) {
        val known = conceptOfId[concept.id]
        if (known === concept) return
        if (known != null) throw ShapeExportException("a product concept id is used by two concepts")
        require(concept.id, ConfigurationItem.MAX_ID_CHARS, "product concept id")
        require(concept.name, ConfigurationItem.MAX_TEXT_CHARS, "product concept name")
        require(concept.marketSegment, ConfigurationItem.MAX_SEGMENT_CHARS, "market segment")
        concept.description?.let { require(it, ConfigurationItem.MAX_TEXT_CHARS, "product concept description") }
        conceptOfId[concept.id] = concept
    }

    private fun require(
        text: String,
        max: Int,
        what: String,
    ) {
        val writable =
            text.isNotBlank() &&
                text.length <= max &&
                text.codePoints().noneMatch { Character.getType(it) in FORBIDDEN_IN_TEXT }
        if (!writable) {
            throw ShapeExportException(
                "a $what is blank, longer than $max characters or contains control or format characters, " +
                    "line separators or lone surrogates",
            )
        }
    }

    /**
     * First per concept, in the order of first use, its context and the concept; then per item the item and its designs.
     * Ids from [startId]; empty for no items. The application context of a concept is that of the first design that uses
     * it ([contextId]).
     */
    fun build(
        items: List<ConfigurationItem>,
        startId: Int,
        contextId: (ProductDefinition) -> Int,
        formationId: (ProductDefinitionFormation) -> Int,
    ): List<Part21SimpleInstance> {
        var next: Int? = startId
        val block = ArrayList<Part21SimpleInstance>()

        fun add(
            entity: String,
            vararg args: Part21Value,
        ): Int {
            val id = next ?: throw ShapeExportException("configuration-entity id allocation overflowed a 32-bit Int")
            next = if (id == Int.MAX_VALUE) null else id + 1
            block += Part21SimpleInstance(id, entity, args.toList())
            return id
        }

        fun optional(text: String?): Part21Value = text?.let { Part21Value.Str(it) } ?: Part21Value.Unset

        val conceptIds = java.util.IdentityHashMap<ProductConcept, Int>()
        for (item in items) {
            val concept = item.concept
            if (conceptIds.containsKey(concept)) continue
            val context =
                add(
                    CONTEXT,
                    Part21Value.Str(CONTEXT_NAME),
                    Part21Value.Ref(contextId(item.designs.first())),
                    Part21Value.Str(concept.marketSegment),
                )
            conceptIds[concept] =
                add(
                    CONCEPT,
                    Part21Value.Str(concept.id),
                    Part21Value.Str(concept.name),
                    optional(concept.description),
                    Part21Value.Ref(context),
                )
        }
        for (item in items) {
            val itemId =
                add(
                    ITEM,
                    Part21Value.Str(item.id),
                    Part21Value.Str(item.name),
                    optional(item.description),
                    Part21Value.Ref(conceptIds.getValue(item.concept)),
                    optional(item.purpose),
                )
            for (design in item.designs) {
                add(DESIGN, Part21Value.Ref(itemId), Part21Value.Ref(formationId(design.formation)))
            }
        }
        return block
    }
}
