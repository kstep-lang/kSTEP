package dev.kstep.shape.importer

import dev.kstep.shape.RevisionStatus
import java.time.LocalDate

/** What the approvals of a revision in an imported file amount to. Experimental until 1.0. */
enum class ImportedApprovalState {
    /** No approval is assigned to the revision. */
    NONE,

    /** All assigned approvals state the same status kSTEP knows. */
    READ,

    /**
     * All assigned approvals state the same text, which is none of the four statuses kSTEP knows, or a limit stopped
     * the reader ([ImportedRevisions.truncated]).
     */
    UNKNOWN,

    /** The assigned approvals state different statuses. */
    CONFLICTING,
}

/** What a file states about the approver, or the date, of the approvals of a revision (ADR-0235). Experimental until 1.0. */
enum class ImportedApprovalDetailState {
    /** The file states none. */
    NONE,

    /** Exactly one statement, or several equal ones for one approval, understood. */
    READ,

    /** Several different statements for one approval, or the revision has several approvals. */
    AMBIGUOUS,

    /** Stated, but broken, of a kind kSTEP does not read, or a limit stopped the reader. */
    UNREADABLE,
}

/**
 * The approver an imported file names (ADR-0235). Personal data, sanitised and shortened; nothing of it is verified.
 * Deliberately not a `data class`, so the values stay out of `toString`. Experimental until 1.0.
 */
class ImportedApprover(
    val personId: String?,
    val lastName: String?,
    val firstName: String?,
    val organization: String?,
    val role: String?,
)

/** What a file states about the earlier revisions of a revision (ADR-0236). Experimental until 1.0. */
enum class ImportedSequenceState {
    /** No earlier revision is stated. */
    NONE,

    /** One unbroken chain of predecessors, understood. */
    READ,

    /** A revision of the chain has several different predecessors. */
    AMBIGUOUS,

    /** The chain runs into itself or a predecessor relationship is broken. */
    INVALID,

    /** A limit stopped the reader. */
    UNREADABLE,
}

/** The earlier revisions of a revision as the file states them (ADR-0236). Experimental until 1.0. */
class ImportedRevisionSequence(
    val state: ImportedSequenceState,
    /** Newest first; only for [ImportedSequenceState.READ]. Their own sequence is always `NONE`. */
    val earlier: List<ImportedRevision> = emptyList(),
    /** The file names a later revision than this one. */
    val laterStated: Boolean = false,
)

/**
 * The revision of one part or assembly as the file states it (ADR-0232). Nothing of it is verified: a status is what
 * the file says, not a proof that somebody approved anything. All texts are sanitised and shortened.
 * Experimental until 1.0.
 */
class ImportedRevision(
    /** `product_definition_formation.id`; `null` if the file states no revision (empty or `<productId>-F`). */
    val id: String?,
    val description: String?,
    val approvalState: ImportedApprovalState,
    /** Set only for [ImportedApprovalState.READ]. */
    val status: RevisionStatus?,
    /** The stated text, set for [ImportedApprovalState.READ] and [ImportedApprovalState.UNKNOWN]. */
    val statusText: String?,
    /** Number of approval assignments that name this revision. */
    val approvals: Int,
    val approverState: ImportedApprovalDetailState = ImportedApprovalDetailState.NONE,
    /** Set only for [approverState] [ImportedApprovalDetailState.READ]. */
    val approver: ImportedApprover? = null,
    val approvalDateState: ImportedApprovalDetailState = ImportedApprovalDetailState.NONE,
    /** Set only for [approvalDateState] [ImportedApprovalDetailState.READ]. */
    val approvalDate: LocalDate? = null,
    val sequence: ImportedRevisionSequence = ImportedRevisionSequence(ImportedSequenceState.NONE),
)

/** How much of the revision data of an imported file was read. Experimental until 1.0. */
enum class RevisionReadStatus { READ, NONE, NOT_READ }

/** Totals of the revision data of an imported file (ADR-0232). Experimental until 1.0. */
class ImportedRevisions(
    val status: RevisionReadStatus,
    /** Items of approval assignments that are not revisions (for example a product definition). */
    val notEvaluated: Int,
    /**
     * Revisions that state something but cannot be attributed to exactly one part or assembly. The earlier revisions of
     * a read and attributed sequence (ADR-0236) do not count.
     */
    val unassigned: Int,
    /** Approval assignments or items of them that could not be followed. */
    val unrecognised: Int,
    /**
     * A limit (number of approval assignments, or items of one assignment) stopped the reader. No status is then
     * reported as [ImportedApprovalState.READ] and no revision as [ImportedApprovalState.NONE]; a part without a stated
     * revision and without an approval that was read still has no revision entry.
     */
    val truncated: Boolean,
    val reason: String?,
    /**
     * The limit on approver and date records stopped the reader (ADR-0235): the approver and date of every revision
     * with an approval are then [ImportedApprovalDetailState.UNREADABLE]; the status is not affected.
     */
    val detailsTruncated: Boolean = false,
    /** Relationships between formations that are not a revision sequence (ADR-0236). */
    val relationshipsNotEvaluated: Int = 0,
    /** Revision sequence relationships that could not be followed. */
    val relationshipsUnrecognised: Int = 0,
    /** The limit on relationships stopped the reader: every sequence is then [ImportedSequenceState.UNREADABLE]. */
    val sequenceTruncated: Boolean = false,
)
