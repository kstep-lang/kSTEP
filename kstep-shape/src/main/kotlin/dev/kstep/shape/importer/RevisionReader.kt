package dev.kstep.shape.importer

import dev.kstep.shape.RevisionStatus
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/** The revisions of a file, by product name (for the importer) and by formation instance id (for the writer). */
internal class RevisionRead(
    /** Only products whose name is unique and that have exactly one formation. */
    val byProductName: Map<String, ImportedRevision>,
    /** Every formation that states a revision or has an approval. */
    val byFormation: Map<Int, ImportedRevision>,
    val summary: ImportedRevisions,
)

/**
 * Reads revisions and their approvals (ADR-0232). Pure, linear in the number of instances, no recursion. Instances
 * and texts may be shared by very many others, so every text is shortened before it is copied or normalised and every
 * list is measured before it is walked. No text of the file appears in any reason.
 */
internal object RevisionReader {
    const val MAX_ASSIGNMENTS = 30_000
    const val MAX_ITEMS_PER_ASSIGNMENT = 1024
    const val MAX_ID_CHARS = 64
    const val MAX_STATUS_CHARS = 64
    const val MAX_DESCRIPTION_CHARS = 256

    private const val CHECKPOINT_MASK = 0xFF
    private const val APPLIED = "APPLIED_APPROVAL_ASSIGNMENT"
    private const val CC_DESIGN = "CC_DESIGN_APPROVAL"
    private const val FORMATION = "PRODUCT_DEFINITION_FORMATION"

    fun notRead(reason: String): RevisionRead =
        RevisionRead(
            emptyMap(),
            emptyMap(),
            ImportedRevisions(RevisionReadStatus.NOT_READ, 0, 0, 0, truncated = false, reason = reason),
        )

    /** Throws only [StepImporter.LimitExceeded] from [deadline]; any other failure gives `NOT_READ`. */
    fun examine(
        instances: List<Part21EntityInstance>,
        deadline: ImportDeadline?,
    ): RevisionRead =
        try {
            read(instances) { deadline?.check() }
        } catch (e: StepImporter.LimitExceeded) {
            throw e
        } catch (e: RuntimeException) {
            notRead("the revisions of the file could not be read")
        }

    // what the approvals of one formation add up to, without keeping them
    private class Approvals {
        var count = 0
        var normalised = ""
        var shown = ""
        var conflicting = false

        fun add(
            text: String,
            shownText: String,
        ) {
            if (count == 0) {
                normalised = text
                shown = shownText
            } else if (text != normalised) {
                conflicting = true
            }
            if (count < Int.MAX_VALUE) count++
        }
    }

    fun read(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit = {},
    ): RevisionRead {
        var steps = 0
        val tick = { if ((steps++ and CHECKPOINT_MASK) == 0) checkpoint() }

        val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        for (i in instances) {
            tick()
            byId[i.id] = i
        }

        val approvals = HashMap<Int, Approvals>()
        var assignments = 0
        var notEvaluated = 0
        var unrecognised = 0
        var truncated = false
        for (instance in instances) {
            tick()
            if (!isAssignment(instance)) continue
            if (++assignments > MAX_ASSIGNMENTS) {
                truncated = true
                break
            }
            val assignment = instance as? Part21SimpleInstance
            val approval = assignment?.let { target(byId, it, 0, "APPROVAL") }
            val status = approval?.let { target(byId, it, 0, "APPROVAL_STATUS") }
            val raw = status?.let { text(it, 0) }
            val items = (assignment?.args?.getOrNull(1) as? Part21Value.ListValue)?.items
            // the size is checked before the list is walked; a skipped list may hold a contradicting approval
            if (items != null && items.size > MAX_ITEMS_PER_ASSIGNMENT) {
                truncated = true
                unrecognised++
                continue
            }
            if (raw == null || items == null || items.isEmpty()) {
                unrecognised++
                continue
            }
            val shownText = shown(raw, MAX_STATUS_CHARS)
            // a shortened long text can never equal one of the four short statuses
            val normalised = RevisionStatus.normalised(raw.take(MAX_STATUS_CHARS))
            val counted = HashSet<Int>()
            for (item in items) {
                tick()
                val named = (item as? Part21Value.Ref)?.let { byId[it.id] } as? Part21SimpleInstance
                when {
                    named == null -> unrecognised++
                    !isFormation(named) -> notEvaluated++
                    productOf(byId, named) == null -> unrecognised++
                    counted.add(named.id) -> approvals.getOrPut(named.id) { Approvals() }.add(normalised, shownText)
                }
            }
        }

        // products and their formations, to attribute a revision to a part
        val formationsOf = HashMap<Int, Int>()
        val productsNamed = HashMap<String, Int>()
        for (i in instances) {
            tick()
            if (i !is Part21SimpleInstance) continue
            if (i.entityName == "PRODUCT") {
                productName(i)?.let { productsNamed.merge(it, 1, Int::plus) }
            } else if (isFormation(i)) {
                productOf(byId, i)?.let { formationsOf.merge(it.id, 1, Int::plus) }
            }
        }

        val byFormation = HashMap<Int, ImportedRevision>()
        val byProductName = HashMap<String, ImportedRevision>()
        var unassigned = 0
        for (i in instances) {
            tick()
            if (i !is Part21SimpleInstance || !isFormation(i)) continue
            val product = productOf(byId, i) ?: continue
            val found = approvals[i.id]
            val id = statedId(text(i, 0), text(product, 0))
            if (id == null && found == null) continue
            val revision = revisionOf(id, text(i, 1), found, truncated)
            byFormation[i.id] = revision
            val name = productName(product)
            if (name != null && productsNamed[name] == 1 && formationsOf[product.id] == 1) {
                byProductName[name] = revision
            } else {
                unassigned++
            }
        }

        val nothing = byFormation.isEmpty() && notEvaluated == 0 && unrecognised == 0 && !truncated
        return RevisionRead(
            byProductName,
            byFormation,
            ImportedRevisions(
                if (nothing) RevisionReadStatus.NONE else RevisionReadStatus.READ,
                notEvaluated,
                unassigned,
                unrecognised,
                truncated,
                reason = null,
            ),
        )
    }

    private fun revisionOf(
        id: String?,
        description: String?,
        found: Approvals?,
        truncated: Boolean,
    ): ImportedRevision {
        val known = found?.let { RevisionStatus.ofStepText(it.normalised) }
        val state =
            when {
                // without an approval read, "none" can only be said if every assignment was read
                found == null && !truncated -> ImportedApprovalState.NONE
                found == null -> ImportedApprovalState.UNKNOWN
                found.conflicting -> ImportedApprovalState.CONFLICTING
                // an approval that was not read could contradict this one
                truncated || known == null -> ImportedApprovalState.UNKNOWN
                else -> ImportedApprovalState.READ
            }
        return ImportedRevision(
            id = id,
            description = description?.let { shown(it, MAX_DESCRIPTION_CHARS) }?.takeIf { it.isNotEmpty() },
            approvalState = state,
            status = known.takeIf { state == ImportedApprovalState.READ },
            statusText =
                found?.shown.takeIf {
                    state == ImportedApprovalState.READ || (state == ImportedApprovalState.UNKNOWN && !truncated)
                },
            approvals = found?.count ?: 0,
        )
    }

    // Empty and the placeholder "<productId>-F" mean "no revision stated". Lengths are compared first: a long product
    // id may be shared by very many formations.
    private fun statedId(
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
        return shown(raw, MAX_ID_CHARS).takeIf { it.isNotEmpty() }
    }

    // the copy is bounded: one long text may be read very often
    private fun shown(
        raw: String,
        max: Int,
    ): String {
        val cleaned = StepInputValidation.sanitize(raw.take(max))
        return if (cleaned.isNotEmpty() && cleaned.last().isHighSurrogate()) cleaned.dropLast(1) else cleaned
    }

    private fun isAssignment(instance: Part21EntityInstance): Boolean =
        when (instance) {
            is Part21SimpleInstance -> instance.entityName == APPLIED || instance.entityName == CC_DESIGN
            is Part21ComplexInstance -> instance.parts.any { it.entityName == APPLIED || it.entityName == CC_DESIGN }
        }

    // PRODUCT_DEFINITION_FORMATION_RELATIONSHIP shares the prefix but is not a formation.
    private fun isFormation(instance: Part21SimpleInstance): Boolean =
        instance.entityName == FORMATION || instance.entityName.startsWith("${FORMATION}_WITH_")

    private fun productOf(
        byId: Map<Int, Part21EntityInstance>,
        formation: Part21SimpleInstance,
    ): Part21SimpleInstance? = target(byId, formation, 2, "PRODUCT")

    private fun target(
        byId: Map<Int, Part21EntityInstance>,
        instance: Part21SimpleInstance,
        index: Int,
        entity: String,
    ): Part21SimpleInstance? {
        val id = (instance.args.getOrNull(index) as? Part21Value.Ref)?.id ?: return null
        return (byId[id] as? Part21SimpleInstance)?.takeIf { it.entityName == entity }
    }

    private fun text(
        instance: Part21SimpleInstance,
        index: Int,
    ): String? = (instance.args.getOrNull(index) as? Part21Value.Str)?.text

    private fun productName(product: Part21SimpleInstance): String? =
        text(product, 1)?.takeIf { it.isNotEmpty() } ?: text(product, 0)
}
