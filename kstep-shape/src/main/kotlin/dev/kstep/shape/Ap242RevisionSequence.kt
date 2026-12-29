package dev.kstep.shape

import dev.kstep.generated.ap242v1.Product
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.shape.importer.RevisionReader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * Writes the earlier revisions of a product as further formations and their order as
 * `PRODUCT_DEFINITION_FORMATION_RELATIONSHIP` (ADR-0236). No OCCT here.
 *
 * The direction (relating = earlier, related = later) and the name [NAME] follow PDM practice; there is no local source
 * for them.
 */
internal object Ap242RevisionSequence {
    const val NAME = "sequence"
    const val MAX_EARLIER = 64

    /**
     * To be called before the first OCCT call. No value of an assignment appears in a message.
     *
     * @throws ShapeExportException if a sequence is empty or longer than [MAX_EARLIER], an id repeats, two sequences
     *   name the same product (by identity) or all together need more relationships than the reader reads.
     */
    fun check(sequences: List<RevisionSequence>) {
        val products = java.util.IdentityHashMap<Product, Boolean>()
        var total = 0L
        for (s in sequences) {
            if (s.earlier.isEmpty()) throw ShapeExportException("a revision sequence has no earlier revision")
            if (s.earlier.size > MAX_EARLIER) {
                throw ShapeExportException("a revision sequence has more than $MAX_EARLIER earlier revisions")
            }
            val ids = HashSet<String>()
            ids.add(s.productDefinition.formation.id)
            if (!s.earlier.all { ids.add(it.id) }) {
                throw ShapeExportException("a revision sequence repeats a revision id")
            }
            if (products.put(s.productDefinition.formation.ofProduct, true) != null) {
                throw ShapeExportException("more than one revision sequence for one product")
            }
            total += s.earlier.size
        }
        if (total > RevisionReader.MAX_RELATIONSHIPS) {
            throw ShapeExportException(
                "the revision sequences need more than ${RevisionReader.MAX_RELATIONSHIPS} relationships",
            )
        }
    }

    /**
     * Per sequence: one `PRODUCT_DEFINITION_FORMATION` per earlier revision, newest first, then one
     * `PRODUCT_DEFINITION_FORMATION_RELATIONSHIP` per pair, the earlier one as relating. The relationship id counts
     * through the whole block. Ids from [startId]; empty for no sequences.
     */
    fun build(
        sequences: List<RevisionSequence>,
        startId: Int,
        formationId: (ProductDefinitionFormation) -> Int,
        productId: (Product) -> Int,
    ): List<Part21SimpleInstance> {
        if (sequences.isEmpty()) return emptyList()
        val out = ArrayList<Part21SimpleInstance>()
        var next: Int? = startId

        fun add(
            entity: String,
            vararg args: Part21Value,
        ): Part21Value.Ref {
            val id = next ?: throw ShapeExportException("revision-entity id allocation overflowed a 32-bit Int")
            next = if (id == Int.MAX_VALUE) null else id + 1
            out += Part21SimpleInstance(id, entity, args.toList())
            return Part21Value.Ref(id)
        }

        var number = 0
        for (s in sequences) {
            val formation = s.productDefinition.formation
            val product = Part21Value.Ref(productId(formation.ofProduct))
            val earlier =
                s.earlier.map { revision ->
                    add(
                        "PRODUCT_DEFINITION_FORMATION",
                        Part21Value.Str(revision.id),
                        revision.description?.let { Part21Value.Str(it) } ?: Part21Value.Unset,
                        product,
                    )
                }
            var later = Part21Value.Ref(formationId(formation))
            for (predecessor in earlier) {
                number++
                add(
                    "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP",
                    Part21Value.Str(number.toString()),
                    Part21Value.Str(NAME),
                    Part21Value.Str(""),
                    predecessor,
                    later,
                )
                later = predecessor
            }
        }
        return out
    }
}
