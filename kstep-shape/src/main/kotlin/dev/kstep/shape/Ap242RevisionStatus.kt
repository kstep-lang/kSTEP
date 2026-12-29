package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * Writes the release status of revisions as approvals of their formations (ADR-0232). No OCCT here.
 */
internal object Ap242RevisionStatus {
    /** `approval.level` may not be empty (kSTEP rule `kstep_wr1`), and a script states no level. */
    const val LEVEL = "unspecified"

    /**
     * To be called before the first OCCT call.
     *
     * @throws ShapeExportException if two assignments name the same formation (by identity).
     */
    fun check(assignments: List<RevisionStatusAssignment>) {
        val seen = java.util.IdentityHashMap<ProductDefinitionFormation, Boolean>()
        for (a in assignments) {
            if (seen.put(a.productDefinition.formation, true) != null) {
                throw ShapeExportException(
                    "more than one revision status for the formation of product definition " +
                        "'${a.productDefinition.id.take(MAX_ECHOED_ID).map { if (it in ' '..'~') it else '?' }
                            .joinToString("")}'",
                )
            }
        }
    }

    /**
     * One `APPROVAL_STATUS` per status (in the order of first use), then per assignment one `APPROVAL` and one
     * `APPLIED_APPROVAL_ASSIGNMENT` on the formation. Ids from [startId]; [formationId] is the id of a formation in the
     * file being written.
     */
    fun build(
        assignments: List<RevisionStatusAssignment>,
        startId: Int,
        formationId: (ProductDefinitionFormation) -> Int,
    ): List<Part21SimpleInstance> {
        if (assignments.isEmpty()) return emptyList()
        val out = ArrayList<Part21SimpleInstance>()
        var next: Int? = startId

        fun add(
            entity: String,
            vararg args: Part21Value,
        ): Part21Value.Ref {
            val id = next ?: throw ShapeExportException("revision-entity id allocation overflowed a 32-bit Int")
            next = if (id == Int.MAX_VALUE) null else id + 1
            out += Part21SimpleInstance(id, entity, args.toList())
            return Part21Value.Ref(id)
        }

        val statuses = LinkedHashMap<RevisionStatus, Part21Value.Ref>()
        for (a in assignments) {
            statuses.getOrPut(a.status) { add("APPROVAL_STATUS", Part21Value.Str(a.status.stepText)) }
        }
        for (a in assignments) {
            val approval = add("APPROVAL", statuses.getValue(a.status), Part21Value.Str(LEVEL))
            add(
                "APPLIED_APPROVAL_ASSIGNMENT",
                approval,
                Part21Value.ListValue(listOf(Part21Value.Ref(formationId(a.productDefinition.formation)))),
            )
        }
        return out
    }

    private const val MAX_ECHOED_ID = 80
}
