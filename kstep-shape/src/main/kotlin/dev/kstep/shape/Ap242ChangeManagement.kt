package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * Writes change requests and change orders (ADR-0239):
 *
 * ```
 * VERSIONED_ACTION_REQUEST(id, '', 'unspecified', description)
 * CHANGE_REQUEST(#request, (#formation, ...))
 * PERSON, ORGANIZATION, PERSON_AND_ORGANIZATION, PERSON_AND_ORGANIZATION_ROLE('initiator')
 * CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT(#pair, #role, (#change_request))
 * ACTION_DIRECTIVE(id, description|$, 'unspecified', 'unspecified', (#request, ...))
 * ```
 *
 * No OCCT here. `version` is written as `''` and never as `$`: OCCT 8.0.2 reports a check failure for an unset one.
 */
internal object Ap242ChangeManagement {
    const val REQUEST = "VERSIONED_ACTION_REQUEST"
    const val CHANGE_REQUEST = "CHANGE_REQUEST"
    const val DIRECTIVE = "ACTION_DIRECTIVE"
    const val ASSIGNMENT = "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT"
    const val ROLE = "PERSON_AND_ORGANIZATION_ROLE"
    const val INITIATOR = "initiator"

    /** The text for attributes that the schema requires and a script does not state. */
    const val UNSPECIFIED = "unspecified"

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
     * @throws ShapeExportException if a text is blank, too long or holds characters that cannot be written, an id
     *   repeats, a list is empty or repeats an entry, an order names a request that is not exported, a requester has
     *   neither a last nor a first name, or a limit is exceeded.
     */
    fun check(
        requests: List<ChangeRequest>,
        orders: List<ChangeOrder>,
    ) {
        checkRequests(requests)
        checkOrders(requests, orders)
    }

    private fun checkRequests(requests: List<ChangeRequest>) {
        if (requests.size > ChangeRequest.MAX_REQUESTS) {
            throw ShapeExportException("more than ${ChangeRequest.MAX_REQUESTS} change requests")
        }
        val ids = HashSet<String>()
        var total = 0
        for (request in requests) {
            require(request.id, ChangeRequest.MAX_ID_CHARS, "change request id")
            require(request.description, ChangeRequest.MAX_TEXT_CHARS, "change request description")
            if (!ids.add(request.id)) throw ShapeExportException("a change request id is repeated")
            if (request.revisions.isEmpty()) throw ShapeExportException("a change request names no revision")
            if (request.revisions.size > ChangeRequest.MAX_REVISIONS_PER_REQUEST) {
                throw ShapeExportException(
                    "a change request names more than ${ChangeRequest.MAX_REVISIONS_PER_REQUEST} revisions",
                )
            }
            total += request.revisions.size
            if (total > ChangeRequest.MAX_REVISIONS_TOTAL) {
                throw ShapeExportException(
                    "more than ${ChangeRequest.MAX_REVISIONS_TOTAL} revisions in change requests",
                )
            }
            val formations = java.util.IdentityHashMap<ProductDefinitionFormation, Boolean>()
            for (revision in request.revisions) {
                if (formations.put(revision.formation, true) != null) {
                    throw ShapeExportException("a change request names one revision twice")
                }
            }
            request.requester?.let { checkRequester(it) }
        }
    }

    private fun checkRequester(requester: ChangeRequester) {
        require(requester.personId, ChangeRequest.MAX_PERSON_ID_CHARS, "requester person id")
        requester.lastName?.let { require(it, ChangeRequest.MAX_NAME_CHARS, "requester last name") }
        requester.firstName?.let { require(it, ChangeRequest.MAX_NAME_CHARS, "requester first name") }
        require(requester.organization, ChangeRequest.MAX_NAME_CHARS, "requester organization")
        if (requester.lastName == null && requester.firstName == null) {
            throw ShapeExportException("a requester needs a last name or a first name")
        }
    }

    private fun checkOrders(
        requests: List<ChangeRequest>,
        orders: List<ChangeOrder>,
    ) {
        if (orders.size > ChangeOrder.MAX_ORDERS) {
            throw ShapeExportException("more than ${ChangeOrder.MAX_ORDERS} change orders")
        }
        val known = java.util.IdentityHashMap<ChangeRequest, Boolean>()
        requests.forEach { known[it] = true }
        val ids = HashSet<String>()
        var total = 0
        for (order in orders) {
            require(order.id, ChangeRequest.MAX_ID_CHARS, "change order id")
            order.description?.let { require(it, ChangeRequest.MAX_TEXT_CHARS, "change order description") }
            if (!ids.add(order.id)) throw ShapeExportException("a change order id is repeated")
            if (order.requests.isEmpty()) throw ShapeExportException("a change order names no request")
            if (order.requests.size > ChangeOrder.MAX_REQUESTS_PER_ORDER) {
                throw ShapeExportException(
                    "a change order names more than ${ChangeOrder.MAX_REQUESTS_PER_ORDER} requests",
                )
            }
            total += order.requests.size
            if (total > ChangeOrder.MAX_REQUESTS_TOTAL) {
                throw ShapeExportException("more than ${ChangeOrder.MAX_REQUESTS_TOTAL} requests in change orders")
            }
            val named = java.util.IdentityHashMap<ChangeRequest, Boolean>()
            for (request in order.requests) {
                if (!known.containsKey(request)) {
                    throw ShapeExportException("a change order names a request that is not exported")
                }
                if (named.put(request, true) != null) {
                    throw ShapeExportException("a change order names one request twice")
                }
            }
        }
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
     * First per request the request and its `CHANGE_REQUEST`, then the requesters (equal persons, organizations, pairs
     * and the role are written once), then the orders. Ids from [startId]; empty for no requests. [check] must have
     * passed.
     */
    fun build(
        requests: List<ChangeRequest>,
        orders: List<ChangeOrder>,
        startId: Int,
        formationId: (ProductDefinitionFormation) -> Int,
    ): List<Part21SimpleInstance> {
        var next: Int? = startId
        val block = ArrayList<Part21SimpleInstance>()

        fun add(
            entity: String,
            vararg args: Part21Value,
        ): Part21Value.Ref {
            val id = next ?: throw ShapeExportException("change-entity id allocation overflowed a 32-bit Int")
            next = if (id == Int.MAX_VALUE) null else id + 1
            block += Part21SimpleInstance(id, entity, args.toList())
            return Part21Value.Ref(id)
        }

        fun optional(text: String?): Part21Value = text?.let { Part21Value.Str(it) } ?: Part21Value.Unset

        val requestRefs = java.util.IdentityHashMap<ChangeRequest, Part21Value.Ref>()
        val changeRefs = java.util.IdentityHashMap<ChangeRequest, Part21Value.Ref>()
        for (request in requests) {
            val versioned =
                add(
                    REQUEST,
                    Part21Value.Str(request.id),
                    Part21Value.Str(""),
                    Part21Value.Str(UNSPECIFIED),
                    Part21Value.Str(request.description),
                )
            requestRefs[request] = versioned
            changeRefs[request] =
                add(
                    CHANGE_REQUEST,
                    versioned,
                    Part21Value.ListValue(request.revisions.map { Part21Value.Ref(formationId(it.formation)) }),
                )
        }

        val persons = HashMap<Triple<String, String?, String?>, Part21Value.Ref>()
        val organizations = HashMap<String, Part21Value.Ref>()
        val pairs = HashMap<Pair<Part21Value.Ref, Part21Value.Ref>, Part21Value.Ref>()
        var role: Part21Value.Ref? = null
        for (request in requests) {
            val requester = request.requester ?: continue
            val person =
                persons.getOrPut(Triple(requester.personId, requester.lastName, requester.firstName)) {
                    add(
                        "PERSON",
                        Part21Value.Str(requester.personId),
                        optional(requester.lastName),
                        optional(requester.firstName),
                        Part21Value.Unset,
                        Part21Value.Unset,
                        Part21Value.Unset,
                    )
                }
            val organization =
                organizations.getOrPut(requester.organization) {
                    add(
                        "ORGANIZATION",
                        Part21Value.Unset,
                        Part21Value.Str(requester.organization),
                        Part21Value.Unset,
                    )
                }
            val both =
                pairs.getOrPut(person to organization) { add("PERSON_AND_ORGANIZATION", person, organization) }
            val initiator = role ?: add(ROLE, Part21Value.Str(INITIATOR)).also { role = it }
            add(ASSIGNMENT, both, initiator, Part21Value.ListValue(listOf(changeRefs.getValue(request))))
        }

        for (order in orders) {
            add(
                DIRECTIVE,
                Part21Value.Str(order.id),
                optional(order.description),
                Part21Value.Str(UNSPECIFIED),
                Part21Value.Str(UNSPECIFIED),
                Part21Value.ListValue(order.requests.map { requestRefs.getValue(it) }),
            )
        }
        return block
    }
}
