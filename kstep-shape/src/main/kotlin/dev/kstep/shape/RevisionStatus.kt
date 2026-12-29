package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition
import java.util.Locale

/**
 * The release status a script states for a revision of a part (ADR-0232). It is a statement of the script author, not
 * a signature. Experimental until 1.0.
 */
enum class RevisionStatus(
    /** The text written as `APPROVAL_STATUS.name`. */
    val stepText: String,
) {
    NOT_YET_APPROVED("not_yet_approved"),
    APPROVED("approved"),
    DISAPPROVED("disapproved"),
    WITHDRAWN("withdrawn"),
    ;

    companion object {
        /** The status with exactly this text, ignoring case and reading `_` as a space; `null` otherwise. */
        internal fun ofStepText(text: String): RevisionStatus? {
            val wanted = normalised(text)
            return entries.firstOrNull { normalised(it.stepText) == wanted }
        }

        internal fun normalised(text: String): String = text.lowercase(Locale.ROOT).replace('_', ' ')
    }
}

/**
 * Who a script names for an approval (ADR-0235): a person in an organization, in a role. Personal data: it is written
 * unencrypted into the exported file. It is a statement of the script author, not a signature. Experimental until 1.0.
 */
data class RevisionApprover(
    val personId: String,
    val organization: String,
    val role: String,
    val lastName: String? = null,
    val firstName: String? = null,
) {
    /** Never the values: they are personal data and must not reach a log through a containing object. */
    override fun toString(): String = "RevisionApprover(values not shown)"
}

/**
 * The status stated for the formation (revision) of [productDefinition], and optionally who approved it and when
 * (ADR-0235). Experimental until 1.0.
 */
class RevisionStatusAssignment(
    val productDefinition: ProductDefinition,
    val status: RevisionStatus,
    val approver: RevisionApprover? = null,
    val approvalDate: java.time.LocalDate? = null,
)
