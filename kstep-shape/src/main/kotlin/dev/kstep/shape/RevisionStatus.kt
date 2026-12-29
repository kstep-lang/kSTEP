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

/** The status stated for the formation (revision) of [productDefinition]. Experimental until 1.0. */
class RevisionStatusAssignment(
    val productDefinition: ProductDefinition,
    val status: RevisionStatus,
)
