package dev.kstep.cli

import dev.kstep.shape.importer.ImportedApprovalState
import dev.kstep.shape.importer.ImportedRevision
import dev.kstep.shape.importer.ImportedRevisions
import dev.kstep.shape.importer.RevisionReadStatus
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

// The revision block of `kstep import` (ADR-0232), text and JSON. All texts were sanitised by the reader.

private const val NOT_EXAMINED = "not examined"

/** The line under a part or assembly, or `null` when the file states nothing about its revision. */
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
    return "    revision $id" + status?.let { "  $it" }.orEmpty()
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
        )
    return if (omitted.isEmpty()) null else "Revisions: ${omitted.joinToString(", ")}"
}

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
                },
            )
        }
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
    }

private fun jsonText(value: String?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)
