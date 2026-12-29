package dev.kstep.shape.importer

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * The configurations of a file and, parallel to [ImportedConfigurations.items], the formation instance ids of the
 * designs of each item (for the read-back of the writer).
 */
internal class ConfigurationRead(
    val summary: ImportedConfigurations,
    val designFormations: List<List<Int>>,
)

/**
 * Reads configuration items, their product concepts and designs (ADR-0238). Only simple instances of
 * `PRODUCT_CONCEPT_CONTEXT`, `PRODUCT_CONCEPT`, `CONFIGURATION_ITEM` and `CONFIGURATION_DESIGN` are evaluated; complex
 * ones are only counted. `CONFIGURATION_EFFECTIVITY` belongs to [EffectivityReader]. Pure, linear in the size of the
 * file, no recursion; every text is shortened before it is copied and converted once per instance. No text of the file
 * appears in any reason.
 */
internal object ConfigurationReader {
    /** The designs of a full export plus its items, concepts and contexts. */
    const val MAX_INSTANCES = 33_000
    const val MAX_ITEMS = 1_000
    const val MAX_DESIGNS_PER_ITEM = 1_000
    const val MAX_DESIGNS_TOTAL = 30_000
    const val MAX_ID_CHARS = 64
    const val MAX_TEXT_CHARS = 256
    const val MAX_SEGMENT_CHARS = 64
    const val MAX_PRODUCT_ID_CHARS = 256
    const val MAX_REVISION_CHARS = 64
    private const val CHECKPOINT_MASK = 0xFF
    private const val CONTEXT = "PRODUCT_CONCEPT_CONTEXT"
    private const val CONCEPT = "PRODUCT_CONCEPT"
    private const val ITEM = "CONFIGURATION_ITEM"
    private const val DESIGN = "CONFIGURATION_DESIGN"
    private const val PRODUCT = "PRODUCT"
    private const val DEFINITION = "PRODUCT_DEFINITION"
    private const val DEFINITION_WITH_DOCUMENTS = "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS"
    private val NAMES = setOf(CONTEXT, CONCEPT, ITEM, DESIGN)

    fun notRead(reason: String): ConfigurationRead =
        ConfigurationRead(
            ImportedConfigurations(
                ConfigurationReadStatus.NOT_READ,
                emptyList(),
                0,
                0,
                truncated = false,
                reason = reason,
            ),
            emptyList(),
        )

    /** Throws only [StepImporter.LimitExceeded] from [deadline]; any other failure gives `NOT_READ`. */
    fun examine(
        instances: List<Part21EntityInstance>,
        deadline: ImportDeadline?,
    ): ConfigurationRead = read(instances) { deadline?.check() }

    fun read(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit = {},
    ): ConfigurationRead =
        try {
            readAll(instances, checkpoint)
        } catch (e: StepImporter.LimitExceeded) {
            throw e
        } catch (e: RuntimeException) {
            notRead("the configurations of the file could not be read")
        }

    private class Item(
        val id: String,
        val name: String,
        val description: String?,
        val purpose: String?,
        val concept: ImportedProductConcept?,
    ) {
        val designs = ArrayList<ImportedDesign>()
        val formations = LinkedHashSet<Int>()
    }

    // an optional text: absent, or a text; anything else is null as a result of the whole function
    private class Optional(
        val text: String?,
    )

    private class Reading(
        private val byId: Map<Int, Part21EntityInstance>,
        private val tick: () -> Unit,
    ) {
        var notEvaluated = 0
        var unrecognised = 0
        var truncated = false

        // per instance id, so that a shared instance is converted and counted once
        private val segments = HashMap<Int, String?>()
        private val concepts = HashMap<Int, ImportedProductConcept?>()
        private val productIds = HashMap<Int, String?>()
        private val designOfFormation = HashMap<Int, ImportedDesign?>()

        val items = LinkedHashMap<Int, Item>()

        private fun simple(
            value: Part21Value?,
            entity: String,
        ): Part21SimpleInstance? {
            val id = (value as? Part21Value.Ref)?.id ?: return null
            return (byId[id] as? Part21SimpleInstance)?.takeIf { it.entityName == entity }
        }

        private fun text(
            value: Part21Value?,
            max: Int,
        ): String? = (value as? Part21Value.Str)?.let { shown(it.text, max) }

        private fun optional(
            value: Part21Value,
            max: Int,
        ): Optional? =
            when (value) {
                is Part21Value.Unset -> Optional(null)
                is Part21Value.Str -> Optional(shown(value.text, max).takeIf { it.isNotEmpty() })
                else -> null
            }

        private fun segmentOf(context: Part21SimpleInstance): String? =
            segments.getOrPut(context.id) {
                val segment = text(context.args.getOrNull(2), MAX_SEGMENT_CHARS).takeIf { context.args.size == 3 }
                if (segment == null) unrecognised++
                segment
            }

        fun concept(value: Part21Value): ImportedProductConcept? {
            val instance = simple(value, CONCEPT)
            if (instance == null) {
                if (isComplex(value)) notEvaluated++ else unrecognised++
                return null
            }
            if (concepts.containsKey(instance.id)) return concepts[instance.id]
            val concept = readConcept(instance)
            concepts[instance.id] = concept
            return concept
        }

        private fun readConcept(instance: Part21SimpleInstance): ImportedProductConcept? {
            val args = instance.args
            val id = text(args.getOrNull(0), MAX_ID_CHARS)
            val name = text(args.getOrNull(1), MAX_TEXT_CHARS)
            val description = args.getOrNull(2)?.let { optional(it, MAX_TEXT_CHARS) }
            if (args.size != 4 || id == null || name == null || description == null) {
                unrecognised++
                return null
            }
            val context = simple(args[3], CONTEXT)
            val segment =
                if (context == null) {
                    if (isComplex(args[3])) notEvaluated++ else unrecognised++
                    null
                } else {
                    segmentOf(context)
                }
            return ImportedProductConcept(id, name, description.text, segment)
        }

        fun item(instance: Part21SimpleInstance) {
            val args = instance.args
            val id = text(args.getOrNull(0), MAX_ID_CHARS)
            val name = text(args.getOrNull(1), MAX_TEXT_CHARS)
            val description = args.getOrNull(2)?.let { optional(it, MAX_TEXT_CHARS) }
            val purpose = args.getOrNull(4)?.let { optional(it, MAX_TEXT_CHARS) }
            if (args.size != 5 || id == null || name == null || description == null || purpose == null) {
                unrecognised++
                return
            }
            if (items.size == MAX_ITEMS) {
                truncated = true
                return
            }
            items[instance.id] = Item(id, name, description.text, purpose.text, concept(args[3]))
        }

        private fun isComplex(value: Part21Value?): Boolean =
            (value as? Part21Value.Ref)?.let { byId[it.id] } is Part21ComplexInstance

        /** The formation instance a design names, directly or through a product definition; `null` if neither. */
        private fun formationOf(value: Part21Value): Part21SimpleInstance? {
            val id = (value as? Part21Value.Ref)?.id ?: return null
            val named = byId[id] as? Part21SimpleInstance ?: return null
            if (RevisionReader.isFormation(named)) return named
            if (named.entityName != DEFINITION && named.entityName != DEFINITION_WITH_DOCUMENTS) return null
            val formation = (named.args.getOrNull(2) as? Part21Value.Ref)?.id ?: return null
            return (byId[formation] as? Part21SimpleInstance)?.takeIf { RevisionReader.isFormation(it) }
        }

        private fun productIdOf(value: Part21Value?): String? {
            val product = simple(value, PRODUCT) ?: return null
            return productIds.getOrPut(product.id) { text(product.args.getOrNull(0), MAX_PRODUCT_ID_CHARS) }
        }

        private fun designOf(formation: Part21SimpleInstance): ImportedDesign? {
            if (designOfFormation.containsKey(formation.id)) return designOfFormation[formation.id]
            val productId = productIdOf(formation.args.getOrNull(2))
            val raw = (formation.args.getOrNull(0) as? Part21Value.Str)?.text
            val rawProductId =
                (simple(formation.args.getOrNull(2), PRODUCT)?.args?.getOrNull(0) as? Part21Value.Str)?.text
            val design = productId?.let { ImportedDesign(it, statedRevision(raw, rawProductId)) }
            designOfFormation[formation.id] = design
            return design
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

        var totalDesigns = 0

        fun design(instance: Part21SimpleInstance) {
            val args = instance.args
            if (args.size != 2) {
                unrecognised++
                return
            }
            val itemId = (args[0] as? Part21Value.Ref)?.id
            val item = itemId?.let { items[it] }
            if (item == null) {
                // an item that was not read is counted where it was seen; here only a reference that does not fit
                when {
                    isComplex(args[0]) -> notEvaluated++
                    simple(args[0], ITEM) == null -> unrecognised++
                }
                return
            }
            val formation = formationOf(args[1])
            val design = formation?.let { designOf(it) }
            if (formation == null || design == null) {
                if (isComplex(args[1])) notEvaluated++ else unrecognised++
                return
            }
            tick()
            if (formation.id in item.formations) return
            if (item.designs.size == MAX_DESIGNS_PER_ITEM || totalDesigns == MAX_DESIGNS_TOTAL) {
                truncated = true
                return
            }
            item.formations.add(formation.id)
            item.designs.add(design)
            totalDesigns++
        }
    }

    private fun readAll(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit,
    ): ConfigurationRead {
        var steps = 0
        val tick = { if ((steps++ and CHECKPOINT_MASK) == 0) checkpoint() }
        val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        for (i in instances) {
            tick()
            byId[i.id] = i
        }

        val reading = Reading(byId, tick)
        val items = ArrayList<Part21SimpleInstance>()
        val designs = ArrayList<Part21SimpleInstance>()
        var candidates = 0
        for (instance in instances) {
            tick()
            if (!isCandidate(instance, tick)) continue
            if (++candidates > MAX_INSTANCES) {
                reading.truncated = true
                break
            }
            when (instance) {
                is Part21ComplexInstance -> reading.notEvaluated++
                is Part21SimpleInstance ->
                    when (instance.entityName) {
                        ITEM -> items.add(instance)
                        DESIGN -> designs.add(instance)
                        else -> Unit
                    }
            }
        }
        // items first: a design may stand before its item
        for (instance in items) {
            tick()
            reading.item(instance)
        }
        for (instance in designs) {
            tick()
            reading.design(instance)
        }

        val result =
            reading.items.values.map {
                tick()
                ImportedConfigurationItem(it.id, it.name, it.description, it.purpose, it.concept, it.designs.toList())
            }
        val status = if (candidates == 0) ConfigurationReadStatus.NONE else ConfigurationReadStatus.READ
        return ConfigurationRead(
            ImportedConfigurations(
                status,
                result,
                reading.notEvaluated,
                reading.unrecognised,
                reading.truncated,
                reason = null,
            ),
            reading.items.values.map { it.formations.toList() },
        )
    }

    private fun isCandidate(
        instance: Part21EntityInstance,
        tick: () -> Unit,
    ): Boolean =
        when (instance) {
            is Part21SimpleInstance -> instance.entityName in NAMES
            is Part21ComplexInstance ->
                instance.parts.any {
                    tick()
                    it.entityName in NAMES
                }
        }

    // the copy is bounded: one long text may be read very often
    private fun shown(
        raw: String,
        max: Int,
    ): String {
        val cleaned = StepInputValidation.sanitize(raw.take(max))
        return if (cleaned.isNotEmpty() && cleaned.last().isHighSurrogate()) cleaned.dropLast(1) else cleaned
    }
}
