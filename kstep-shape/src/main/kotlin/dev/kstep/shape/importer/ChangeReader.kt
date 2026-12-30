package dev.kstep.shape.importer

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * The changes of a file and, for the read-back of the writer, the instance ids: per request of
 * [ImportedChanges.requests] its own id and the formation ids of its revisions, per order the ids of its requests.
 */
internal class ChangeRead(
    val summary: ImportedChanges,
    val requestInstances: List<Int>,
    val requestFormations: List<List<Int>>,
    val orderRequestInstances: List<List<Int>>,
)

/**
 * Reads change requests, their requesters and change orders (ADR-0239). Only simple instances are evaluated; complex
 * ones are counted. The order of the instances in the file does not matter. Pure, linear in the size of the file, no
 * recursion; every text is shortened before it is copied. No text of the file appears in any reason.
 */
internal object ChangeReader {
    /** The requests, change requests and orders of a full export, with a margin for entities that are only counted. */
    const val MAX_INSTANCES = 33_000
    const val MAX_PERSON_ASSIGNMENTS = 30_000
    const val MAX_REQUESTS = 1_000
    const val MAX_ORDERS = 1_000
    const val MAX_REVISIONS_PER_REQUEST = 1_000
    const val MAX_REVISIONS_TOTAL = 30_000
    const val MAX_REQUESTS_PER_ORDER = 1_000
    const val MAX_REQUESTS_TOTAL = 30_000
    const val MAX_ID_CHARS = 64
    const val MAX_TEXT_CHARS = 256
    const val MAX_PERSON_ID_CHARS = 64
    const val MAX_NAME_CHARS = 128
    private const val CHECKPOINT_MASK = 0xFF
    private const val REQUEST = "VERSIONED_ACTION_REQUEST"
    private const val CHANGE_REQUEST = "CHANGE_REQUEST"
    private const val DIRECTIVE = "ACTION_DIRECTIVE"
    private const val DESIGN_ASSIGNMENT = "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT"
    private const val APPLIED_ASSIGNMENT = "APPLIED_PERSON_AND_ORGANIZATION_ASSIGNMENT"
    private const val PAIR = "PERSON_AND_ORGANIZATION"
    private const val PERSON = "PERSON"
    private const val ORGANIZATION = "ORGANIZATION"
    private const val ROLE = "PERSON_AND_ORGANIZATION_ROLE"
    private const val INITIATOR = "initiator"
    private const val UNSPECIFIED = "unspecified"
    private const val PERSON_ARGS = 6
    private const val ORGANIZATION_ARGS = 3

    private val EVALUATED = setOf(REQUEST, CHANGE_REQUEST, DIRECTIVE)

    // related statements that kSTEP does not read: counted, never dropped silently
    private val NOT_EVALUATED =
        setOf(
            "APPLIED_ACTION_REQUEST_ASSIGNMENT",
            "ACTION_REQUEST_STATUS",
            "ACTION_REQUEST_SOLUTION",
            "START_REQUEST",
            "START_WORK",
            "CHANGE",
            "DIRECTED_ACTION",
            "VERSIONED_ACTION_REQUEST_RELATIONSHIP",
            "ACTION_DIRECTIVE_RELATIONSHIP",
        )
    private val ASSIGNMENTS = setOf(DESIGN_ASSIGNMENT, APPLIED_ASSIGNMENT)

    fun notRead(reason: String): ChangeRead =
        ChangeRead(
            ImportedChanges(
                ChangeReadStatus.NOT_READ,
                emptyList(),
                emptyList(),
                0,
                0,
                truncated = false,
                reason = reason,
            ),
            emptyList(),
            emptyList(),
            emptyList(),
        )

    /** Throws only [StepImporter.LimitExceeded] from [deadline]; any other failure gives `NOT_READ`. */
    fun examine(
        instances: List<Part21EntityInstance>,
        deadline: ImportDeadline?,
    ): ChangeRead = read(instances) { deadline?.check() }

    fun read(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit = {},
    ): ChangeRead =
        try {
            readAll(instances, checkpoint)
        } catch (e: StepImporter.LimitExceeded) {
            throw e
        } catch (e: RuntimeException) {
            notRead("the change requests of the file could not be read")
        }

    private data class Who(
        val personId: String?,
        val lastName: String?,
        val firstName: String?,
        val organization: String?,
    )

    private class Request(
        val id: String,
        val version: String?,
        val purpose: String?,
        val description: String?,
    ) {
        val revisions = ArrayList<ImportedAffectedRevision>()
        val formations = LinkedHashSet<Int>()
        var requesterState = ImportedApprovalDetailState.NONE
        var who: Who? = null

        // a broken statement is stronger than a disagreement, which is stronger than a value
        fun requester(found: Who?) {
            when {
                requesterState == ImportedApprovalDetailState.UNREADABLE -> Unit
                found == null -> {
                    requesterState = ImportedApprovalDetailState.UNREADABLE
                    who = null
                }
                requesterState == ImportedApprovalDetailState.NONE -> {
                    requesterState = ImportedApprovalDetailState.READ
                    who = found
                }
                requesterState == ImportedApprovalDetailState.READ && who != found -> {
                    requesterState = ImportedApprovalDetailState.AMBIGUOUS
                    who = null
                }
            }
        }
    }

    private class Order(
        val id: String,
        val description: String?,
    ) {
        val requests = LinkedHashSet<Int>()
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

        val requests = LinkedHashMap<Int, Request>()
        val orders = ArrayList<Order>()

        // the request instance of every CHANGE_REQUEST instance that names a read request
        private val changes = HashMap<Int, Int>()
        private val references = FormationReferences(byId)
        private val affected = HashMap<Int, ImportedAffectedRevision?>()
        private var totalRevisions = 0
        private var totalRequests = 0

        private fun simple(
            value: Part21Value?,
            entity: String,
        ): Part21SimpleInstance? {
            val id = (value as? Part21Value.Ref)?.id ?: return null
            return (byId[id] as? Part21SimpleInstance)?.takeIf { it.entityName == entity }
        }

        private fun target(value: Part21Value?): Part21EntityInstance? =
            (value as? Part21Value.Ref)?.let { byId[it.id] }

        private fun isComplex(value: Part21Value?): Boolean = target(value) is Part21ComplexInstance

        private fun text(
            value: Part21Value?,
            max: Int,
        ): String? = (value as? Part21Value.Str)?.let { FormationReferences.shown(it.text, max) }

        private fun optional(
            value: Part21Value,
            max: Int,
        ): Optional? =
            when (value) {
                is Part21Value.Unset -> Optional(null)
                is Part21Value.Str -> Optional(FormationReferences.shown(value.text, max).takeIf { it.isNotEmpty() })
                else -> null
            }

        fun request(instance: Part21SimpleInstance) {
            val args = instance.args
            val id = text(args.getOrNull(0), MAX_ID_CHARS)?.takeIf { it.isNotEmpty() }
            val version = args.getOrNull(1)?.let { optional(it, MAX_ID_CHARS) }
            val purpose = text(args.getOrNull(2), MAX_TEXT_CHARS)
            val description = args.getOrNull(3)?.let { optional(it, MAX_TEXT_CHARS) }
            if (args.size != 4 || id == null || version == null || purpose == null || description == null) {
                unrecognised++
                return
            }
            if (requests.size == MAX_REQUESTS) {
                truncated = true
                return
            }
            requests[instance.id] =
                Request(
                    id,
                    version.text,
                    purpose.takeIf { it.isNotEmpty() && it != UNSPECIFIED },
                    description.text,
                )
        }

        fun change(instance: Part21SimpleInstance) {
            val args = instance.args
            val items = (args.getOrNull(1) as? Part21Value.ListValue)?.items
            val named = args.getOrNull(0)
            val requestId = (named as? Part21Value.Ref)?.id
            val request = requestId?.let { requests[it] }
            if (request == null) {
                // a request that was not read was counted where it was seen; here only a reference that does not fit
                when {
                    isComplex(named) -> notEvaluated++
                    simple(named, REQUEST) == null -> unrecognised++
                }
                return
            }
            changes[instance.id] = requestId
            if (args.size != 2 || items.isNullOrEmpty()) {
                unrecognised++
                return
            }
            for (item in items) {
                tick()
                revision(request, item)
            }
        }

        private fun revision(
            request: Request,
            item: Part21Value,
        ) {
            val formation = references.formation(item)
            val revision = formation?.let { affectedRevision(it) }
            if (formation == null || revision == null) {
                if (isComplex(item)) notEvaluated++ else unrecognised++
                return
            }
            if (formation.id in request.formations) return
            if (request.revisions.size == MAX_REVISIONS_PER_REQUEST || totalRevisions == MAX_REVISIONS_TOTAL) {
                truncated = true
                return
            }
            request.formations.add(formation.id)
            request.revisions.add(revision)
            totalRevisions++
        }

        private fun affectedRevision(formation: Part21SimpleInstance): ImportedAffectedRevision? =
            affected.getOrPut(formation.id) {
                references.revisionOf(formation)?.let { ImportedAffectedRevision(it.productId, it.revision) }
            }

        /**
         * A person assignment. One without a relation to a request is not counted: every AP203 file has such
         * assignments.
         */
        fun assignment(instance: Part21SimpleInstance) {
            val args = instance.args
            val items = (args.getOrNull(2) as? Part21Value.ListValue)?.items ?: return
            val applied = instance.entityName == APPLIED_ASSIGNMENT
            var counted = false
            var who: Who? = null
            var looked = false
            for (item in items) {
                tick()
                val itemId = (item as? Part21Value.Ref)?.id ?: continue
                val viaChange = changes[itemId]?.let { requests[it] }
                if (viaChange == null && itemId !in requests) continue
                val role = simple(args.getOrNull(1), ROLE)
                val roleName = role?.args?.singleOrNull() as? Part21Value.Str
                when {
                    applied || viaChange == null || (roleName != null && roleName.text != INITIATOR) ->
                        if (!counted) {
                            notEvaluated++
                            counted = true
                        }
                    roleName == null -> viaChange.requester(null)
                    else -> {
                        if (!looked) {
                            who = who(args.getOrNull(0)).takeIf { args.size == 3 }
                            looked = true
                        }
                        viaChange.requester(who)
                    }
                }
            }
        }

        // a complex person assignment: counted only if it refers to a request
        fun complexAssignment(instance: Part21ComplexInstance) {
            for (part in instance.parts) {
                for (arg in part.args) {
                    tick()
                    val items = (arg as? Part21Value.ListValue)?.items ?: listOf(arg)
                    for (item in items) {
                        tick()
                        val id = (item as? Part21Value.Ref)?.id ?: continue
                        if (id in changes || id in requests) {
                            notEvaluated++
                            return
                        }
                    }
                }
            }
        }

        private fun who(value: Part21Value?): Who? {
            val pair = simple(value, PAIR)?.takeIf { it.args.size == 2 } ?: return null
            val person = simple(pair.args[0], PERSON)?.takeIf { it.args.size == PERSON_ARGS } ?: return null
            val organization =
                simple(pair.args[1], ORGANIZATION)?.takeIf { it.args.size == ORGANIZATION_ARGS } ?: return null
            val personId = optional(person.args[0], MAX_PERSON_ID_CHARS) ?: return null
            val last = optional(person.args[1], MAX_NAME_CHARS) ?: return null
            val first = optional(person.args[2], MAX_NAME_CHARS) ?: return null
            val name = optional(organization.args[1], MAX_NAME_CHARS) ?: return null
            return Who(personId.text, last.text, first.text, name.text)
        }

        fun order(instance: Part21SimpleInstance) {
            val args = instance.args
            val id = text(args.getOrNull(0), MAX_ID_CHARS)?.takeIf { it.isNotEmpty() }
            val description = args.getOrNull(1)?.let { optional(it, MAX_TEXT_CHARS) }
            val named = (args.getOrNull(4) as? Part21Value.ListValue)?.items
            val textsStated = args.getOrNull(2) is Part21Value.Str && args.getOrNull(3) is Part21Value.Str
            if (args.size != 5 || id == null || description == null || !textsStated || named.isNullOrEmpty()) {
                unrecognised++
                return
            }
            if (orders.size == MAX_ORDERS) {
                truncated = true
                return
            }
            val order = Order(id, description.text)
            for (item in named) {
                tick()
                val requestId = (item as? Part21Value.Ref)?.id
                if (requestId == null || requestId !in requests) {
                    if (isComplex(item)) notEvaluated++ else unrecognised++
                    continue
                }
                if (requestId in order.requests) continue
                if (order.requests.size == MAX_REQUESTS_PER_ORDER || totalRequests == MAX_REQUESTS_TOTAL) {
                    truncated = true
                    continue
                }
                order.requests.add(requestId)
                totalRequests++
            }
            orders.add(order)
        }
    }

    private class Candidates {
        val requests = ArrayList<Part21SimpleInstance>()
        val changes = ArrayList<Part21SimpleInstance>()
        val orders = ArrayList<Part21SimpleInstance>()
        val assignments = ArrayList<Part21EntityInstance>()
        var count = 0
        var notEvaluated = 0
        var truncated = false
        var assignmentsTruncated = false

        fun add(
            instance: Part21EntityInstance,
            tick: () -> Unit,
        ) {
            val names = names(instance, tick)
            if (names.any { it in EVALUATED || it in NOT_EVALUATED }) {
                if (count == MAX_INSTANCES) {
                    truncated = true
                    return
                }
                count++
                if (instance !is Part21SimpleInstance || instance.entityName in NOT_EVALUATED) {
                    notEvaluated++
                    return
                }
                when (instance.entityName) {
                    REQUEST -> requests.add(instance)
                    CHANGE_REQUEST -> changes.add(instance)
                    DIRECTIVE -> orders.add(instance)
                }
            } else if (names.any { it in ASSIGNMENTS }) {
                if (assignments.size == MAX_PERSON_ASSIGNMENTS) {
                    truncated = true
                    assignmentsTruncated = true
                } else {
                    assignments.add(instance)
                }
            }
        }

        private fun names(
            instance: Part21EntityInstance,
            tick: () -> Unit,
        ): List<String> =
            when (instance) {
                is Part21SimpleInstance -> listOf(instance.entityName)
                is Part21ComplexInstance ->
                    instance.parts.map {
                        tick()
                        it.entityName
                    }
            }
    }

    private fun readAll(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit,
    ): ChangeRead {
        var steps = 0
        val tick = { if ((steps++ and CHECKPOINT_MASK) == 0) checkpoint() }
        val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        for (i in instances) {
            tick()
            byId[i.id] = i
        }

        val candidates = Candidates()
        for (instance in instances) {
            tick()
            candidates.add(instance, tick)
        }
        // person assignments alone state no change: a file without any change entity stays NONE
        val none = candidates.count == 0
        val reading = Reading(byId, tick)
        for (instance in candidates.requests) {
            tick()
            reading.request(instance)
        }
        for (instance in candidates.changes) {
            tick()
            reading.change(instance)
        }
        if (reading.requests.isNotEmpty()) {
            for (instance in candidates.assignments) {
                tick()
                when (instance) {
                    is Part21SimpleInstance -> reading.assignment(instance)
                    is Part21ComplexInstance -> reading.complexAssignment(instance)
                }
            }
        }
        for (instance in candidates.orders) {
            tick()
            reading.order(instance)
        }

        val requests =
            reading.requests.values.map {
                tick()
                // an assignment that was not read could contradict any of those seen
                val state =
                    if (candidates.assignmentsTruncated) ImportedApprovalDetailState.UNREADABLE else it.requesterState
                val who = it.who.takeIf { _ -> state == ImportedApprovalDetailState.READ }
                ImportedChangeRequest(
                    it.id,
                    it.version,
                    it.purpose,
                    it.description,
                    it.revisions.toList(),
                    state,
                    who?.let { w -> ImportedChangeRequester(w.personId, w.lastName, w.firstName, w.organization) },
                )
            }
        val orders =
            reading.orders.map { order ->
                tick()
                ImportedChangeOrder(
                    order.id,
                    order.description,
                    order.requests.map {
                        tick()
                        reading.requests.getValue(it).id
                    },
                )
            }
        return ChangeRead(
            ImportedChanges(
                if (none) ChangeReadStatus.NONE else ChangeReadStatus.READ,
                requests,
                orders,
                candidates.notEvaluated + reading.notEvaluated,
                reading.unrecognised,
                !none && (candidates.truncated || reading.truncated),
                reason = null,
            ),
            reading.requests.keys.toList(),
            reading.requests.values.map { it.formations.toList() },
            reading.orders.map { it.requests.toList() },
        )
    }
}
