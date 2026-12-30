package dev.kstep.shape.importer

/** Whether the change requests of a file were read, none are stated, or they could not be read. Experimental until 1.0. */
enum class ChangeReadStatus { READ, NONE, NOT_READ }

/**
 * A revision that a change request names. [revision] is `null` when the file states none (an empty id or the
 * placeholder `<productId>-F`). Experimental until 1.0.
 */
class ImportedAffectedRevision(
    val productId: String,
    val revision: String?,
)

/**
 * Who a file names as the requester of a change (ADR-0239). Personal data, sanitised and shortened; nothing of it is
 * verified. Deliberately not a `data class`, so the values stay out of `toString`. Experimental until 1.0.
 */
class ImportedChangeRequester(
    val personId: String?,
    val lastName: String?,
    val firstName: String?,
    val organization: String?,
) {
    override fun toString(): String = "ImportedChangeRequester(values not shown)"
}

/**
 * A change request as stated in the file (ADR-0239). [version] and [purpose] are `null` when empty, [purpose] also for
 * the placeholder `unspecified`. [requester] is set only for [requesterState] [ImportedApprovalDetailState.READ].
 * Experimental until 1.0.
 */
class ImportedChangeRequest(
    val id: String,
    val version: String?,
    val purpose: String?,
    val description: String?,
    val revisions: List<ImportedAffectedRevision>,
    val requesterState: ImportedApprovalDetailState,
    val requester: ImportedChangeRequester?,
)

/** A change order as stated in the file (ADR-0239): [requests] are the ids of the requests that could be read. Experimental until 1.0. */
class ImportedChangeOrder(
    val id: String,
    val description: String?,
    val requests: List<String>,
)

/**
 * The change requests and orders of a file (ADR-0239). [notEvaluated] counts complex instances, related entities that
 * kSTEP does not read and references to them, [unrecognised] instances with a shape that is not understood or a
 * reference that does not fit. [reason] is set for `NOT_READ` and holds no file text. Experimental until 1.0.
 */
class ImportedChanges(
    val status: ChangeReadStatus,
    val requests: List<ImportedChangeRequest>,
    val orders: List<ImportedChangeOrder>,
    val notEvaluated: Int,
    val unrecognised: Int,
    val truncated: Boolean,
    val reason: String?,
)
