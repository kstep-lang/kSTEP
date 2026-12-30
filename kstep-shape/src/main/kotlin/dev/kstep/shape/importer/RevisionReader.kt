package dev.kstep.shape.importer

import dev.kstep.shape.RevisionStatus
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.time.DateTimeException
import java.time.LocalDate

/** The revisions of a file, by product name (for the importer) and by formation instance id (for the writer). */
internal class RevisionRead(
    /**
     * Only products whose name is unique and that have a current formation: the only formation of the product, or the
     * only one a product definition points to (ADR-0236).
     */
    val byProductName: Map<String, ImportedRevision>,
    /** Every formation that states a revision, has an approval or (the current one) states a sequence. */
    val byFormation: Map<Int, ImportedRevision>,
    val summary: ImportedRevisions,
)

/**
 * Reads revisions and their approvals (ADR-0232), the approver and date of the approvals (ADR-0235) and the sequence of
 * earlier revisions (ADR-0236). Pure, linear in the number of instances, no recursion. Instances
 * and texts may be shared by very many others, so every text is shortened before it is copied or normalised and every
 * list is measured before it is walked. No text of the file appears in any reason.
 */
internal object RevisionReader {
    const val MAX_ASSIGNMENTS = 30_000
    const val MAX_ITEMS_PER_ASSIGNMENT = 1024
    const val MAX_ID_CHARS = 64
    const val MAX_STATUS_CHARS = 64
    const val MAX_DESCRIPTION_CHARS = 256
    const val MAX_APPROVAL_DETAILS = 30_000
    const val MAX_PERSON_ID_CHARS = 64
    const val MAX_NAME_CHARS = 128
    const val MAX_ROLE_CHARS = 64
    const val MAX_RELATIONSHIPS = 30_000
    const val MAX_SEQUENCE = 256
    private const val MAX_RELATIONSHIP_NAME_CHARS = 32
    private const val SEQUENCE_NAME = "sequence"
    private const val RELATIONSHIP = "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP"
    private const val DEFINITION = "PRODUCT_DEFINITION"
    private const val DEFINITION_WITH_DOCUMENTS = "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS"
    private const val MAX_NUMBER_CHARS = 10

    // the schema requires a year above 1581
    private const val MIN_YEAR = 1582
    private const val MAX_YEAR = 9999
    private const val PERSON_ORGANIZATION = "APPROVAL_PERSON_ORGANIZATION"
    private const val DATE_TIME = "APPROVAL_DATE_TIME"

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

    // the approver or the date of one approval: the first value and whether the others agree, never a list
    private class Detail<T : Any> {
        var state = ImportedApprovalDetailState.NONE
        var value: T? = null

        fun add(found: T?) {
            when {
                found == null -> {
                    state = ImportedApprovalDetailState.UNREADABLE
                    value = null
                }
                state == ImportedApprovalDetailState.NONE -> {
                    state = ImportedApprovalDetailState.READ
                    value = found
                }
                state == ImportedApprovalDetailState.READ && value != found -> {
                    state = ImportedApprovalDetailState.AMBIGUOUS
                    value = null
                }
            }
        }
    }

    // a data class only for the comparison; never printed
    private data class Person(
        val personId: String?,
        val lastName: String?,
        val firstName: String?,
        val organization: String?,
        val role: String?,
    ) {
        override fun toString(): String = "Person(values not shown)"
    }

    private class Details {
        val approver = Detail<Person>()
        val date = Detail<LocalDate>()
    }

    // what the approvals of one formation add up to, without keeping them
    private class Approvals {
        var count = 0
        var normalised = ""
        var shown = ""
        var conflicting = false
        private var firstApproval = 0
        var firstDetails: Details? = null
        var severalApprovals = false
        var anyApprover = false
        var anyDate = false

        fun add(
            text: String,
            shownText: String,
            approvalId: Int,
            details: Details?,
        ) {
            if (count == 0) {
                firstApproval = approvalId
                firstDetails = details
            } else if (approvalId != firstApproval) {
                severalApprovals = true
            }
            if (details != null) {
                if (details.approver.state != ImportedApprovalDetailState.NONE) anyApprover = true
                if (details.date.state != ImportedApprovalDetailState.NONE) anyDate = true
            }
            if (count == 0) {
                normalised = text
                shown = shownText
            } else if (text != normalised) {
                conflicting = true
            }
            if (count < Int.MAX_VALUE) count++
        }
    }

    // what the sequence relationships say about the predecessor of one formation, without keeping lists
    private sealed interface Predecessor {
        data class One(
            val id: Int,
        ) : Predecessor

        data object Several : Predecessor

        data object Broken : Predecessor
    }

    private class Sequences {
        val predecessors = HashMap<Int, Predecessor>()
        val withSuccessor = HashSet<Int>()
        var notEvaluated = 0
        var unrecognised = 0
        var truncated = false

        fun broken(formation: Int) {
            predecessors[formation] = Predecessor.Broken
        }

        fun add(
            later: Int,
            earlier: Int,
        ) {
            when (val known = predecessors[later]) {
                null -> predecessors[later] = Predecessor.One(earlier)
                is Predecessor.One -> if (known.id != earlier) predecessors[later] = Predecessor.Several
                Predecessor.Several, Predecessor.Broken -> Unit
            }
            withSuccessor.add(earlier)
        }
    }

    private class Chain(
        val state: ImportedSequenceState,
        val earlier: List<Int>,
    )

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

        // ADR-0235: approver and date by approval instance id
        val details = HashMap<Int, Details>()
        var records = 0
        var detailsTruncated = false
        var approverRead = false
        var dateRead = false
        for (instance in instances) {
            tick()
            if (!isDetail(instance)) continue
            if (++records > MAX_APPROVAL_DETAILS) {
                detailsTruncated = true
                break
            }
            val record = instance as? Part21SimpleInstance
            val approval = record?.let { target(byId, it, 1, "APPROVAL") }
            if (record == null || approval == null) {
                unrecognised++
                continue
            }
            val found = details.getOrPut(approval.id) { Details() }
            if (record.entityName == PERSON_ORGANIZATION) {
                found.approver.add(approverOf(byId, record))
                approverRead = true
            } else {
                found.date.add(dateOf(byId, record))
                dateRead = true
            }
        }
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
                    counted.add(named.id) ->
                        approvals
                            .getOrPut(named.id) { Approvals() }
                            .add(normalised, shownText, approval.id, details[approval.id])
                }
            }
        }

        val sequences = sequencesOf(instances, byId, tick)

        // products, their formations and the formations a definition points to, to attribute a revision to a part
        val formationsOf = HashMap<Int, MutableList<Int>>()
        val productsNamed = HashMap<String, Int>()
        val defined = HashSet<Int>()
        for (i in instances) {
            tick()
            definedFormation(byId, i)?.let { defined.add(it) }
            if (i !is Part21SimpleInstance) continue
            if (i.entityName == "PRODUCT") {
                productName(i)?.let { productsNamed.merge(it, 1, Int::plus) }
            } else if (isFormation(i)) {
                productOf(byId, i)?.let { formationsOf.getOrPut(it.id) { ArrayList(1) }.add(i.id) }
            }
        }

        // the current formation of a product; never the start of a chain or the "highest" id
        val currentOf = HashMap<Int, Int>()
        for ((product, formations) in formationsOf) {
            tick()
            val current =
                formations.singleOrNull()
                    ?: formations
                        .filter {
                            tick()
                            it in defined
                        }.singleOrNull()
            if (current != null) currentOf[product] = current
        }

        // walked from the current formations only, so linear in the size of the file
        val chains = HashMap<Int, Chain>()
        val coveredByChain = HashSet<Int>()
        for ((productId, current) in currentOf) {
            tick()
            val chain = walk(sequences, current, tick)
            chains[current] = chain
            val name = (byId[productId] as? Part21SimpleInstance)?.let { productName(it) }
            if (name != null && productsNamed[name] == 1) coveredByChain.addAll(chain.earlier)
        }

        fun revisionAt(
            formation: Part21SimpleInstance,
            product: Part21SimpleInstance,
            sequence: ImportedRevisionSequence,
        ): ImportedRevision {
            val found = approvals[formation.id]
            // a cut-off assignment list hides only what records exist for (or may exist beyond their limit)
            val approverHidden = detailsTruncated && found != null || truncated && (approverRead || detailsTruncated)
            val dateHidden = detailsTruncated && found != null || truncated && (dateRead || detailsTruncated)
            return revisionOf(
                statedId(text(formation, 0), text(product, 0)),
                text(formation, 1),
                found,
                truncated,
                approverHidden,
                dateHidden,
                sequence,
            )
        }

        fun sequenceOf(formationId: Int): ImportedRevisionSequence {
            val chain = chains[formationId]
            val later = chain != null && formationId in sequences.withSuccessor
            if (sequences.truncated) {
                return ImportedRevisionSequence(ImportedSequenceState.UNREADABLE, laterStated = later)
            }
            if (chain == null) return ImportedRevisionSequence(ImportedSequenceState.NONE)
            val earlier =
                chain.earlier.map { id ->
                    tick()
                    val formation = byId.getValue(id) as Part21SimpleInstance
                    revisionAt(
                        formation,
                        requireNotNull(productOf(byId, formation)),
                        ImportedRevisionSequence(ImportedSequenceState.NONE),
                    )
                }
            return ImportedRevisionSequence(chain.state, earlier, later)
        }

        val byFormation = HashMap<Int, ImportedRevision>()
        val byProductName = HashMap<String, ImportedRevision>()
        var unassigned = 0
        for (i in instances) {
            tick()
            if (i !is Part21SimpleInstance || !isFormation(i)) continue
            val product = productOf(byId, i) ?: continue
            val current = currentOf[product.id] == i.id
            val stated =
                current && (i.id in sequences.predecessors || i.id in sequences.withSuccessor)
            if (statedId(text(i, 0), text(product, 0)) == null && approvals[i.id] == null && !stated) continue
            val sequence = sequenceOf(i.id)
            val revision = revisionAt(i, product, sequence)
            byFormation[i.id] = revision
            val name = productName(product)
            if (current && name != null && productsNamed[name] == 1) {
                byProductName[name] = revision
            } else if (i.id !in coveredByChain) {
                unassigned++
            }
        }

        val nothing =
            byFormation.isEmpty() &&
                notEvaluated == 0 &&
                unrecognised == 0 &&
                !truncated &&
                !detailsTruncated &&
                sequences.notEvaluated == 0 &&
                sequences.unrecognised == 0 &&
                !sequences.truncated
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
                detailsTruncated = detailsTruncated,
                relationshipsNotEvaluated = sequences.notEvaluated,
                relationshipsUnrecognised = sequences.unrecognised,
                sequenceTruncated = sequences.truncated,
            ),
        )
    }

    // ADR-0236: relating = earlier, related = later. One pass, one map entry per later formation.
    private fun sequencesOf(
        instances: List<Part21EntityInstance>,
        byId: Map<Int, Part21EntityInstance>,
        tick: () -> Unit,
    ): Sequences {
        val result = Sequences()
        var count = 0
        for (instance in instances) {
            tick()
            if (!isRelationship(instance)) continue
            if (++count > MAX_RELATIONSHIPS) {
                result.truncated = true
                break
            }
            if (instance !is Part21SimpleInstance) {
                result.unrecognised++
                // the later end, if it can be seen, must not look like a revision without a predecessor
                (instance as Part21ComplexInstance)
                    .parts
                    .firstOrNull {
                        tick()
                        it.entityName == RELATIONSHIP
                    }?.let { formationRef(byId, it.args.getOrNull(4)) }
                    ?.let { result.broken(it.id) }
                continue
            }
            val name = text(instance, 1)
            if (name != null && !isSequenceName(name)) {
                result.notEvaluated++
                continue
            }
            val earlier = formationRef(byId, instance.args.getOrNull(3))
            val later = formationRef(byId, instance.args.getOrNull(4))
            val earlierProduct = earlier?.let { productOf(byId, it) }
            val laterProduct = later?.let { productOf(byId, it) }
            if (name == null ||
                earlier == null ||
                later == null ||
                earlier.id == later.id ||
                earlierProduct == null ||
                laterProduct == null ||
                earlierProduct.id != laterProduct.id
            ) {
                result.unrecognised++
                later?.let { result.broken(it.id) }
                continue
            }
            result.add(later.id, earlier.id)
        }
        return result
    }

    // a long text is never copied: it is not the name
    private fun isSequenceName(name: String): Boolean =
        name.length <= MAX_RELATIONSHIP_NAME_CHARS && name.trim().equals(SEQUENCE_NAME, ignoreCase = true)

    private fun formationRef(
        byId: Map<Int, Part21EntityInstance>,
        value: Part21Value?,
    ): Part21SimpleInstance? {
        val id = (value as? Part21Value.Ref)?.id ?: return null
        return (byId[id] as? Part21SimpleInstance)?.takeIf { isFormation(it) }
    }

    // the formation a product definition points to, also as a part of a complex instance
    private fun definedFormation(
        byId: Map<Int, Part21EntityInstance>,
        instance: Part21EntityInstance,
    ): Int? {
        val args =
            when (instance) {
                is Part21SimpleInstance ->
                    instance.args.takeIf {
                        instance.entityName == DEFINITION || instance.entityName == DEFINITION_WITH_DOCUMENTS
                    }
                is Part21ComplexInstance -> instance.parts.firstOrNull { it.entityName == DEFINITION }?.args
            }
        return formationRef(byId, args?.getOrNull(2))?.id
    }

    // iterative, bounded; the visited set ends a cycle
    private fun walk(
        sequences: Sequences,
        start: Int,
        tick: () -> Unit,
    ): Chain {
        val visited = hashSetOf(start)
        val earlier = ArrayList<Int>()
        var current = start
        while (true) {
            tick()
            when (val predecessor = sequences.predecessors[current]) {
                null -> break
                Predecessor.Broken -> return Chain(ImportedSequenceState.INVALID, emptyList())
                Predecessor.Several -> return Chain(ImportedSequenceState.AMBIGUOUS, emptyList())
                is Predecessor.One -> {
                    if (!visited.add(predecessor.id)) return Chain(ImportedSequenceState.INVALID, emptyList())
                    if (earlier.size == MAX_SEQUENCE) return Chain(ImportedSequenceState.UNREADABLE, emptyList())
                    earlier.add(predecessor.id)
                    current = predecessor.id
                }
            }
        }
        val state = if (earlier.isEmpty()) ImportedSequenceState.NONE else ImportedSequenceState.READ
        return Chain(state, earlier)
    }

    private fun revisionOf(
        id: String?,
        description: String?,
        found: Approvals?,
        truncated: Boolean,
        approverHidden: Boolean,
        dateHidden: Boolean,
        sequence: ImportedRevisionSequence,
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
        // hidden: without all records read, or all assignments, nothing can be said about who and when
        val approverState = detailState(approverHidden, found, found?.anyApprover == true) { it.approver.state }
        val dateState = detailState(dateHidden, found, found?.anyDate == true) { it.date.state }
        val person =
            found
                ?.firstDetails
                ?.approver
                ?.value
                .takeIf { approverState == ImportedApprovalDetailState.READ }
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
            approverState = approverState,
            approver =
                person?.let {
                    ImportedApprover(it.personId, it.lastName, it.firstName, it.organization, it.role)
                },
            approvalDateState = dateState,
            approvalDate =
                found
                    ?.firstDetails
                    ?.date
                    ?.value
                    .takeIf { dateState == ImportedApprovalDetailState.READ },
            sequence = sequence,
        )
    }

    private fun detailState(
        unreadable: Boolean,
        found: Approvals?,
        stated: Boolean,
        single: (Details) -> ImportedApprovalDetailState,
    ): ImportedApprovalDetailState =
        when {
            unreadable -> ImportedApprovalDetailState.UNREADABLE
            found == null || !stated -> ImportedApprovalDetailState.NONE
            found.severalApprovals -> ImportedApprovalDetailState.AMBIGUOUS
            else -> found.firstDetails?.let(single) ?: ImportedApprovalDetailState.NONE
        }

    // `null`: stated, but not readable. Fixed depth, no recursion.
    private fun approverOf(
        byId: Map<Int, Part21EntityInstance>,
        record: Part21SimpleInstance,
    ): Person? {
        val role = target(byId, record, 2, "APPROVAL_ROLE") ?: return null
        val roleName = text(role, 0) ?: return null
        val both = target(byId, record, 0, "PERSON_AND_ORGANIZATION")
        val person =
            if (both != null) {
                target(byId, both, 0, "PERSON") ?: return null
            } else {
                target(byId, record, 0, "PERSON")
            }
        val organization =
            if (both != null) {
                target(byId, both, 1, "ORGANIZATION") ?: return null
            } else {
                target(byId, record, 0, "ORGANIZATION")
            }
        if (person == null && organization == null) return null
        var personId: String? = null
        var lastName: String? = null
        var firstName: String? = null
        if (person != null) {
            personId = text(person, 0) ?: return null
            if (!isOptionalText(person, 1) || !isOptionalText(person, 2)) return null
            lastName = text(person, 1)
            firstName = text(person, 2)
        }
        val organizationName = organization?.let { text(it, 1) ?: return null }
        val shownId = personId?.let { stated(it, MAX_PERSON_ID_CHARS) }
        val shownLast = lastName?.let { stated(it, MAX_NAME_CHARS) }
        val shownFirst = firstName?.let { stated(it, MAX_NAME_CHARS) }
        val shownOrganization = organizationName?.let { stated(it, MAX_NAME_CHARS) }
        if (shownId == null && shownLast == null && shownFirst == null && shownOrganization == null) return null
        return Person(shownId, shownLast, shownFirst, shownOrganization, stated(roleName, MAX_ROLE_CHARS))
    }

    // only CALENDAR_DATE (year, DAY, month); a date is never guessed from another kind
    private fun dateOf(
        byId: Map<Int, Part21EntityInstance>,
        record: Part21SimpleInstance,
    ): LocalDate? {
        val date = target(byId, record, 0, "CALENDAR_DATE") ?: return null
        val year = number(date, 0) ?: return null
        val day = number(date, 1) ?: return null
        val month = number(date, 2) ?: return null
        if (year < MIN_YEAR || year > MAX_YEAR) return null
        return try {
            LocalDate.of(year, month, day)
        } catch (e: DateTimeException) {
            null
        }
    }

    // the length is checked before the lexeme is looked at; only ASCII digits
    private fun number(
        instance: Part21SimpleInstance,
        index: Int,
    ): Int? {
        val lexeme = (instance.args.getOrNull(index) as? Part21Value.Num)?.lexeme ?: return null
        if (lexeme.length > MAX_NUMBER_CHARS || !lexeme.all { it in '0'..'9' }) return null
        return lexeme.toIntOrNull()
    }

    private fun isOptionalText(
        instance: Part21SimpleInstance,
        index: Int,
    ): Boolean = instance.args.getOrNull(index).let { it is Part21Value.Str || it == Part21Value.Unset }

    private fun stated(
        raw: String,
        max: Int,
    ): String? = shown(raw, max).takeIf { it.isNotEmpty() }

    private fun isDetail(instance: Part21EntityInstance): Boolean =
        when (instance) {
            is Part21SimpleInstance -> instance.entityName == PERSON_ORGANIZATION || instance.entityName == DATE_TIME
            is Part21ComplexInstance ->
                instance.parts.any { it.entityName == PERSON_ORGANIZATION || it.entityName == DATE_TIME }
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

    private fun isRelationship(instance: Part21EntityInstance): Boolean =
        when (instance) {
            is Part21SimpleInstance -> instance.entityName == RELATIONSHIP
            is Part21ComplexInstance -> instance.parts.any { it.entityName == RELATIONSHIP }
        }

    // PRODUCT_DEFINITION_FORMATION_RELATIONSHIP shares the prefix but is not a formation.
    fun isFormation(instance: Part21SimpleInstance): Boolean =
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
