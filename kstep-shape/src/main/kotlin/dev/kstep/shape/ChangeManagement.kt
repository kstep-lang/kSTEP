package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition

/**
 * Who a script names as the requester of a change (ADR-0239): a person in an organization. Personal data: it is written
 * unencrypted into the exported file. It is a statement of the script author, not a signature. Experimental until 1.0.
 */
class ChangeRequester(
    val personId: String,
    val organization: String,
    val lastName: String? = null,
    val firstName: String? = null,
) {
    /** Never the values: they are personal data and must not reach a log through a containing object. */
    override fun toString(): String = "ChangeRequester(values not shown)"
}

/**
 * A change request (ADR-0239): of every entry of [revisions] the formation (the revision) is named, not the product
 * definition. kSTEP states the request and does nothing with it. Experimental until 1.0.
 */
class ChangeRequest(
    val id: String,
    val description: String,
    val revisions: List<ProductDefinition>,
    val requester: ChangeRequester? = null,
) {
    companion object {
        /** Longest writable id of a request or an order (UTF-16 characters). */
        const val MAX_ID_CHARS = 64

        /** Longest writable description. */
        const val MAX_TEXT_CHARS = 256

        /** Longest writable person id of a requester. */
        const val MAX_PERSON_ID_CHARS = 64

        /** Longest writable last name, first name or organization of a requester. */
        const val MAX_NAME_CHARS = 128

        /** Change requests of one export. */
        const val MAX_REQUESTS = 1_000

        /** Revisions of one request. */
        const val MAX_REVISIONS_PER_REQUEST = 1_000

        /** Revisions of all requests together. */
        const val MAX_REVISIONS_TOTAL = 30_000
    }
}

/**
 * A change order (ADR-0239): an action directive that names change requests. The order id is written as the name of the
 * directive, which has no id of its own. Experimental until 1.0.
 */
class ChangeOrder(
    val id: String,
    val requests: List<ChangeRequest>,
    val description: String? = null,
) {
    companion object {
        /** Change orders of one export. */
        const val MAX_ORDERS = 1_000

        /** Requests of one order. */
        const val MAX_REQUESTS_PER_ORDER = 1_000

        /** Requests of all orders together. */
        const val MAX_REQUESTS_TOTAL = 30_000
    }
}
