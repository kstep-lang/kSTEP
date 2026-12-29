package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.time.LocalDate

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
     * `APPLIED_APPROVAL_ASSIGNMENT` on the formation. Behind all of them, for every assignment that names an approver
     * or a date (ADR-0235): `PERSON`, `ORGANIZATION`, `PERSON_AND_ORGANIZATION`, `APPROVAL_ROLE`,
     * `APPROVAL_PERSON_ORGANIZATION`, `CALENDAR_DATE` and `APPROVAL_DATE_TIME`; equal values are written once. Without
     * any of them the block is exactly the one written before, and that one is always a prefix. Ids from [startId];
     * [formationId] is the id of a formation in the file being written.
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
        val approvals = ArrayList<Part21Value.Ref>(assignments.size)
        for (a in assignments) {
            val approval = add("APPROVAL", statuses.getValue(a.status), Part21Value.Str(LEVEL))
            approvals += approval
            add(
                "APPLIED_APPROVAL_ASSIGNMENT",
                approval,
                Part21Value.ListValue(listOf(Part21Value.Ref(formationId(a.productDefinition.formation)))),
            )
        }
        addDetails(assignments, approvals) { entity, args -> add(entity, *args) }
        return out
    }

    // ADR-0235: behind everything of ADR-0232, so that block stays a prefix of this one.
    private fun addDetails(
        assignments: List<RevisionStatusAssignment>,
        approvals: List<Part21Value.Ref>,
        add: (String, Array<out Part21Value>) -> Part21Value.Ref,
    ) {
        fun entity(
            name: String,
            vararg args: Part21Value,
        ): Part21Value.Ref = add(name, args)

        fun optional(value: String?): Part21Value = value?.let { Part21Value.Str(it) } ?: Part21Value.Unset

        fun number(value: Int): Part21Value = Part21Value.Num(value.toString())

        val persons = LinkedHashMap<Triple<String, String?, String?>, Part21Value.Ref>()
        val organizations = LinkedHashMap<String, Part21Value.Ref>()
        val pairs = LinkedHashMap<Pair<Part21Value.Ref, Part21Value.Ref>, Part21Value.Ref>()
        val roles = LinkedHashMap<String, Part21Value.Ref>()
        val dates = LinkedHashMap<LocalDate, Part21Value.Ref>()
        for ((index, a) in assignments.withIndex()) {
            val approval = approvals[index]
            a.approver?.let { approver ->
                val person =
                    persons.getOrPut(Triple(approver.personId, approver.lastName, approver.firstName)) {
                        entity(
                            "PERSON",
                            Part21Value.Str(approver.personId),
                            optional(approver.lastName),
                            optional(approver.firstName),
                            Part21Value.Unset,
                            Part21Value.Unset,
                            Part21Value.Unset,
                        )
                    }
                val organization =
                    organizations.getOrPut(approver.organization) {
                        entity(
                            "ORGANIZATION",
                            Part21Value.Unset,
                            Part21Value.Str(approver.organization),
                            Part21Value.Unset,
                        )
                    }
                val both =
                    pairs.getOrPut(person to organization) {
                        entity("PERSON_AND_ORGANIZATION", person, organization)
                    }
                val role =
                    roles.getOrPut(approver.role) { entity("APPROVAL_ROLE", Part21Value.Str(approver.role)) }
                entity("APPROVAL_PERSON_ORGANIZATION", both, approval, role)
            }
            a.approvalDate?.let { date ->
                // the order of the attributes is year, DAY, month
                val calendar =
                    dates.getOrPut(date) {
                        entity("CALENDAR_DATE", number(date.year), number(date.dayOfMonth), number(date.monthValue))
                    }
                entity("APPROVAL_DATE_TIME", calendar, approval)
            }
        }
    }

    private const val MAX_ECHOED_ID = 80
}
