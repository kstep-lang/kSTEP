package dev.kstep.script

import dev.kstep.shape.RevisionStatus

/**
 * The revision a script declares for a part with [PartScope.revision] (ADR-0232). The status is a statement of the
 * script author, not a signature. Experimental until 1.0.
 */
data class RevisionInfo(
    val id: String,
    val description: String? = null,
    val status: RevisionStatus? = null,
) {
    internal fun cleaned(display: DisplayText): RevisionInfo =
        copy(id = display.clean(id), description = description?.let { display.clean(it) })
}
