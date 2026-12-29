package dev.kstep.cli

import dev.kstep.shape.importer.ImportedApprovalDetailState
import dev.kstep.shape.importer.ImportedApprovalState
import dev.kstep.shape.importer.ImportedRevision
import dev.kstep.shape.importer.ImportedRevisionSequence
import dev.kstep.shape.importer.ImportedRevisions
import dev.kstep.shape.importer.ImportedSequenceState
import dev.kstep.shape.importer.RevisionReadStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

// The revision block of `kstep import` (ADR-0232), text and JSON. All texts were sanitised by the reader.

private const val NOT_EXAMINED = "not examined"
private const val MAX_EARLIER_SHOWN = 16

/**
 * The line under a part or assembly, followed by one for approver and date (ADR-0235) and by those for the sequence of
 * earlier revisions (ADR-0236), or `null` when the file states nothing about its revision.
 */
internal fun revisionText(revision: ImportedRevision?): String? {
    if (revision == null) return null
    val id = revision.id ?: "(not stated)"
    val status =
        when (revision.approvalState) {
            ImportedApprovalState.NONE -> null
            ImportedApprovalState.READ -> "status ${revision.status?.stepText} (stated in the file)"
            ImportedApprovalState.UNKNOWN ->
                if (revision.approvals == 0) {
                    "status unknown (not all approvals were read)"
                } else {
                    "status unknown" + revision.statusText?.let { " '$it'" }.orEmpty() + " (stated in the file)"
                }
            ImportedApprovalState.CONFLICTING -> "status conflicting (${revision.approvals} approvals in the file)"
        }
    val line = "    revision $id" + status?.let { "  $it" }.orEmpty()
    return (listOf(line) + listOfNotNull(approvalDetailText(revision)) + sequenceText(revision.sequence))
        .joinToString("\n        ")
}

// ADR-0236: fixed texts for what could not be read; the ids only, never the approver of an earlier revision
private fun sequenceText(sequence: ImportedRevisionSequence): List<String> =
    buildList {
        when (sequence.state) {
            ImportedSequenceState.NONE -> Unit
            ImportedSequenceState.READ -> {
                val shown = sequence.earlier.take(MAX_EARLIER_SHOWN).joinToString(", ") { it.id ?: "(not stated)" }
                val more = sequence.earlier.size - MAX_EARLIER_SHOWN
                val rest = if (more > 0) " and $more more" else ""
                add("earlier revisions $shown$rest (stated in the file)")
            }
            ImportedSequenceState.AMBIGUOUS -> add("earlier revisions ambiguous")
            ImportedSequenceState.INVALID -> add("earlier revisions invalid")
            ImportedSequenceState.UNREADABLE -> add("earlier revisions unreadable")
        }
        if (sequence.laterStated) add("a later revision is stated in the file")
    }

// ADR-0235: fixed texts for what could not be read; values only for what was read
private fun approvalDetailText(revision: ImportedRevision): String? {
    val approver =
        when (revision.approverState) {
            ImportedApprovalDetailState.NONE -> emptyList()
            ImportedApprovalDetailState.AMBIGUOUS -> listOf("approver ambiguous")
            ImportedApprovalDetailState.UNREADABLE -> listOf("approver unreadable")
            ImportedApprovalDetailState.READ -> {
                val read = revision.approver
                val name = listOfNotNull(read?.firstName, read?.lastName).joinToString(" ")
                val who =
                    listOfNotNull(
                        name.takeIf { it.isNotEmpty() }?.let { "'$it'" },
                        read?.personId?.let { "(id '$it')" },
                    ).joinToString(" ")
                listOfNotNull(
                    who.takeIf { it.isNotEmpty() }?.let { "by $it" },
                    read?.organization?.let { "organization '$it'" },
                    read?.role?.let { "role '$it'" },
                )
            }
        }
    val date =
        when (revision.approvalDateState) {
            ImportedApprovalDetailState.NONE -> null
            ImportedApprovalDetailState.AMBIGUOUS -> "date ambiguous"
            ImportedApprovalDetailState.UNREADABLE -> "date unreadable"
            ImportedApprovalDetailState.READ -> "date ${revision.approvalDate}"
        }
    val parts = approver + listOfNotNull(date)
    return if (parts.isEmpty()) null else "approval ${parts.joinToString(", ")} (stated in the file)"
}

/** One summary line, only when something was left out. */
internal fun revisionSummaryText(revisions: ImportedRevisions?): String? {
    if (revisions == null) return null
    if (revisions.status == RevisionReadStatus.NOT_READ) return "Revisions: not read (${revisions.reason})"
    val omitted =
        listOfNotNull(
            revisions.notEvaluated.takeIf { it > 0 }?.let { "$it approval item(s) not on a revision" },
            revisions.unassigned.takeIf { it > 0 }?.let { "$it revision(s) not assigned to a part" },
            revisions.unrecognised.takeIf { it > 0 }?.let { "$it approval(s) not recognised" },
            "truncated".takeIf { revisions.truncated },
            "approvers and dates not read".takeIf { revisions.detailsTruncated },
            counted(revisions.relationshipsNotEvaluated, "formation relationship(s) not a sequence"),
            counted(revisions.relationshipsUnrecognised, "sequence relationship(s) not recognised"),
            "revision sequences truncated".takeIf { revisions.sequenceTruncated },
        )
    return if (omitted.isEmpty()) null else "Revisions: ${omitted.joinToString(", ")}"
}

private fun counted(
    count: Int,
    what: String,
): String? = if (count > 0) "$count $what" else null

/** `parts[].revision` and `assemblies[].revision`: `null` when the file states nothing. */
internal fun jsonRevision(revision: ImportedRevision?): JsonElement =
    if (revision == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("id", jsonText(revision.id))
            put("description", jsonText(revision.description))
            put(
                "approval",
                buildJsonObject {
                    put("state", revision.approvalState.name.lowercase(Locale.ROOT))
                    put("status", jsonText(revision.status?.stepText))
                    put("text", jsonText(revision.statusText))
                    put("count", revision.approvals)
                    // ADR-0235: only when the file states something, so other documents stay as they were
                    if (revision.approverState != ImportedApprovalDetailState.NONE) {
                        put("approver", jsonApprover(revision))
                    }
                    if (revision.approvalDateState != ImportedApprovalDetailState.NONE) {
                        put(
                            "date",
                            buildJsonObject {
                                put("state", revision.approvalDateState.name.lowercase(Locale.ROOT))
                                put("value", jsonText(revision.approvalDate?.toString()))
                            },
                        )
                    }
                },
            )
            // ADR-0236: only when the file states something
            val sequence = revision.sequence
            if (sequence.state != ImportedSequenceState.NONE || sequence.laterStated) {
                put(
                    "sequence",
                    buildJsonObject {
                        put("state", sequence.state.name.lowercase(Locale.ROOT))
                        put("earlier", JsonArray(sequence.earlier.map { jsonRevision(it) }))
                        put("laterStated", sequence.laterStated)
                    },
                )
            }
        }
    }

private fun jsonApprover(revision: ImportedRevision): JsonObject =
    buildJsonObject {
        put("state", revision.approverState.name.lowercase(Locale.ROOT))
        put("personId", jsonText(revision.approver?.personId))
        put("lastName", jsonText(revision.approver?.lastName))
        put("firstName", jsonText(revision.approver?.firstName))
        put("organization", jsonText(revision.approver?.organization))
        put("role", jsonText(revision.approver?.role))
    }

/** The top-level `revisions` object of the JSON report; always present. */
internal fun jsonRevisions(revisions: ImportedRevisions?): JsonObject =
    buildJsonObject {
        put("status", (revisions?.status ?: RevisionReadStatus.NOT_READ).name.lowercase(Locale.ROOT))
        (if (revisions == null) NOT_EXAMINED else revisions.reason)?.let { put("reason", it) }
        put("notEvaluated", revisions?.notEvaluated ?: 0)
        put("unassigned", revisions?.unassigned ?: 0)
        put("unrecognised", revisions?.unrecognised ?: 0)
        put("truncated", revisions?.truncated ?: false)
        if (revisions?.detailsTruncated == true) put("detailsTruncated", true)
        // ADR-0236: only when there is something to tell
        revisions?.relationshipsNotEvaluated?.takeIf { it > 0 }?.let { put("relationshipsNotEvaluated", it) }
        revisions?.relationshipsUnrecognised?.takeIf { it > 0 }?.let { put("relationshipsUnrecognised", it) }
        if (revisions?.sequenceTruncated == true) put("sequenceTruncated", true)
    }

private fun jsonText(value: String?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)
