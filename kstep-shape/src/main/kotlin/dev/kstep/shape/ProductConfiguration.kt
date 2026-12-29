package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition

/**
 * A product concept: what a company offers, with the market segment it is offered to (ADR-0238). All texts are stated as
 * given and not interpreted. Experimental until 1.0.
 */
class ProductConcept(
    val id: String,
    val name: String,
    val marketSegment: String,
    val description: String? = null,
)

/**
 * A configuration of [concept] with the revisions that are designs of it (ADR-0238): of every entry of [designs] the
 * formation (the revision) is written, not the product definition. Nothing is selected or filtered by it. Experimental
 * until 1.0.
 */
class ConfigurationItem(
    val concept: ProductConcept,
    val id: String,
    val name: String,
    val designs: List<ProductDefinition>,
    val description: String? = null,
    val purpose: String? = null,
) {
    companion object {
        /** Longest writable id of a concept or an item (UTF-16 characters). */
        const val MAX_ID_CHARS = 64

        /** Longest writable name, description or purpose. */
        const val MAX_TEXT_CHARS = 256

        /** Longest writable market segment. */
        const val MAX_SEGMENT_CHARS = 64

        /** Configuration items of one export. */
        const val MAX_ITEMS = 1_000

        /** Designs of one item. */
        const val MAX_DESIGNS_PER_ITEM = 1_000

        /** Designs of all items together. */
        const val MAX_DESIGNS_TOTAL = 30_000
    }
}
