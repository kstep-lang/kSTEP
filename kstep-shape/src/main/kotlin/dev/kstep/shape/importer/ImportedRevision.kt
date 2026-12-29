package dev.kstep.shape.importer

import dev.kstep.shape.RevisionStatus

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
)

/** How much of the revision data of an imported file was read. Experimental until 1.0. */
enum class RevisionReadStatus { READ, NONE, NOT_READ }

/** Totals of the revision data of an imported file (ADR-0232). Experimental until 1.0. */
class ImportedRevisions(
    val status: RevisionReadStatus,
    /** Items of approval assignments that are not revisions (for example a product definition). */
    val notEvaluated: Int,
    /** Revisions that state something but cannot be attributed to exactly one part or assembly. */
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
)
