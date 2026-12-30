package dev.kstep.shape.importer

import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * Follows references to revisions (`PRODUCT_DEFINITION_FORMATION`) for the readers of configurations (ADR-0238) and
 * change requests (ADR-0239). Each formation is converted once; every text is shortened before it is copied.
 */
internal class FormationReferences(
    private val byId: Map<Int, Part21EntityInstance>,
) {
    /** A revision: its product id and revision id (`null` when none is stated). */
    class Revision(
        val productId: String,
        val revision: String?,
    )

    // per instance id, so that a shared instance is converted once
    private val productIds = HashMap<Int, String?>()
    private val revisionOfFormation = HashMap<Int, Revision?>()

    /** The formation instance [value] names directly; `null` if it names something else. */
    fun formation(value: Part21Value): Part21SimpleInstance? {
        val id = (value as? Part21Value.Ref)?.id ?: return null
        val named = byId[id] as? Part21SimpleInstance ?: return null
        return named.takeIf { RevisionReader.isFormation(it) }
    }

    /** The formation [value] names, directly or through a product definition; `null` if neither. */
    fun formationOrThroughDefinition(value: Part21Value): Part21SimpleInstance? {
        val id = (value as? Part21Value.Ref)?.id ?: return null
        val named = byId[id] as? Part21SimpleInstance ?: return null
        if (RevisionReader.isFormation(named)) return named
        if (named.entityName != DEFINITION && named.entityName != DEFINITION_WITH_DOCUMENTS) return null
        val formation = (named.args.getOrNull(2) as? Part21Value.Ref)?.id ?: return null
        return (byId[formation] as? Part21SimpleInstance)?.takeIf { RevisionReader.isFormation(it) }
    }

    /** `null` if the product of the formation cannot be read. */
    fun revisionOf(formation: Part21SimpleInstance): Revision? {
        if (revisionOfFormation.containsKey(formation.id)) return revisionOfFormation[formation.id]
        val productId = productIdOf(formation.args.getOrNull(2))
        val raw = (formation.args.getOrNull(0) as? Part21Value.Str)?.text
        val rawProductId = (product(formation.args.getOrNull(2))?.args?.getOrNull(0) as? Part21Value.Str)?.text
        val found = productId?.let { Revision(it, statedRevision(raw, rawProductId)) }
        revisionOfFormation[formation.id] = found
        return found
    }

    private fun product(value: Part21Value?): Part21SimpleInstance? {
        val id = (value as? Part21Value.Ref)?.id ?: return null
        return (byId[id] as? Part21SimpleInstance)?.takeIf { it.entityName == PRODUCT }
    }

    private fun productIdOf(value: Part21Value?): String? {
        val product = product(value) ?: return null
        return productIds.getOrPut(product.id) {
            (product.args.getOrNull(0) as? Part21Value.Str)?.let { shown(it.text, MAX_PRODUCT_ID_CHARS) }
        }
    }

    // empty and the placeholder "<productId>-F" mean "no revision stated"; lengths first, the texts may be long
    private fun statedRevision(
        raw: String?,
        productId: String?,
    ): String? {
        if (raw.isNullOrEmpty()) return null
        if (productId != null &&
            raw.length == productId.length + 2 &&
            raw.endsWith("-F") &&
            raw.startsWith(productId)
        ) {
            return null
        }
        return shown(raw, MAX_REVISION_CHARS).takeIf { it.isNotEmpty() }
    }

    companion object {
        const val MAX_PRODUCT_ID_CHARS = 256
        const val MAX_REVISION_CHARS = 64
        private const val PRODUCT = "PRODUCT"
        private const val DEFINITION = "PRODUCT_DEFINITION"
        private const val DEFINITION_WITH_DOCUMENTS = "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS"

        /** A text of the file, cut to [max] characters before it is copied and cleaned. */
        fun shown(
            raw: String,
            max: Int,
        ): String {
            val cleaned = StepInputValidation.sanitize(raw.take(max))
            return if (cleaned.isNotEmpty() && cleaned.last().isHighSurrogate()) cleaned.dropLast(1) else cleaned
        }
    }
}
