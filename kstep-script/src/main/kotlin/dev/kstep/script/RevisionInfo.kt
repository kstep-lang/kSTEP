package dev.kstep.script

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.EarlierRevision
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.RevisionStatus
import java.time.LocalDate

/**
 * The revision a script declares for a part with [PartScope.revision] (ADR-0232). The status is a statement of the
 * script author, not a signature. [approver] and [approvalDate] (ADR-0235) are personal data and a statement, too.
 * Experimental until 1.0.
 */
data class RevisionInfo(
    val id: String,
    val description: String? = null,
    val status: RevisionStatus? = null,
    val approver: RevisionApprover? = null,
    val approvalDate: LocalDate? = null,
    /** The earlier revisions of a part, newest first (ADR-0236, `earlierRevision(...)`). */
    val earlier: List<EarlierRevision> = emptyList(),
) {
    internal fun cleaned(display: DisplayText): RevisionInfo =
        copy(
            id = display.clean(id),
            description = description?.let { display.clean(it) },
            approver =
                approver?.let { a ->
                    RevisionApprover(
                        personId = display.clean(a.personId),
                        organization = display.clean(a.organization),
                        role = display.clean(a.role),
                        lastName = a.lastName?.let { display.clean(it) },
                        firstName = a.firstName?.let { display.clean(it) },
                    )
                },
            earlier =
                earlier.map { e ->
                    EarlierRevision(display.clean(e.id), e.description?.let { display.clean(it) })
                },
        )
}

/**
 * A revision declared for [productDefinition] (ADR-0234): with [PartScope.revision] ([fromPart] is `true`) or with
 * [KStepModelBuilder.revision] for an assembly or a raw product definition. Experimental until 1.0.
 */
data class DeclaredRevision(
    val productDefinition: ProductDefinition,
    val info: RevisionInfo,
    val fromPart: Boolean,
)

/**
 * The declared revision of [definition], `null` when none was declared. It belongs to the formation, compared by
 * identity: a raw formation always has an id, so only a declaration counts. Experimental until 1.0.
 */
fun KStepModel.declaredRevisionOf(definition: ProductDefinition): DeclaredRevision? =
    revisions.firstOrNull { it.productDefinition.formation === definition.formation }
