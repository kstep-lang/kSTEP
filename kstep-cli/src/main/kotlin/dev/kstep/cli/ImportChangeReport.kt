package dev.kstep.cli

import dev.kstep.shape.importer.ChangeReadStatus
import dev.kstep.shape.importer.ImportedAffectedRevision
import dev.kstep.shape.importer.ImportedApprovalDetailState
import dev.kstep.shape.importer.ImportedChangeRequest
import dev.kstep.shape.importer.ImportedChanges
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Locale

// The change block of `kstep import` (ADR-0239), text and JSON. All texts were sanitised by the reader. Nothing is
// printed for a file that states no change, so such a report stays as it was.

private const val MAX_SHOWN = 32
private const val MAX_REVISIONS_SHOWN = 16

/** List entries (requests, orders, revisions, named requests) of the JSON report, against the worker output limit. */
internal const val MAX_JSON_CHANGE_ENTRIES = 5_000

/** The block `Change requests (stated in the file):`, or `null` when the file states nothing. */
internal fun changeText(changes: ImportedChanges?): String? {
    if (changes == null || changes.status == ChangeReadStatus.NONE) return null
    if (changes.status == ChangeReadStatus.NOT_READ) return "Change requests: not read (${changes.reason})"
    val lines = ArrayList<String>()
    lines += "Change requests (stated in the file):"
    for (request in changes.requests.take(MAX_SHOWN)) lines += requestLines(request)
    val moreRequests = changes.requests.size - MAX_SHOWN
    if (moreRequests > 0) lines += "  and $moreRequests more"
    for (order in changes.orders.take(MAX_SHOWN)) {
        val description = order.description?.let { "  $it" }.orEmpty()
        val named = order.requests.take(MAX_REVISIONS_SHOWN).joinToString(", ")
        val more = (order.requests.size - MAX_REVISIONS_SHOWN).takeIf { it > 0 }?.let { " and $it more" }.orEmpty()
        lines += "  order [${order.id}]$description"
        lines += "    requests ${named.ifEmpty { "none read" }}$more"
    }
    val moreOrders = changes.orders.size - MAX_SHOWN
    if (moreOrders > 0) lines += "  and $moreOrders more order(s)"
    val omitted =
        listOfNotNull(
            changes.notEvaluated.takeIf { it > 0 }?.let { "$it not evaluated" },
            changes.unrecognised.takeIf { it > 0 }?.let { "$it not recognised" },
            "truncated".takeIf { changes.truncated },
        )
    if (omitted.isNotEmpty()) lines += "  omitted: ${omitted.joinToString(", ")}"
    return lines.joinToString("\n")
}

private fun requestLines(request: ImportedChangeRequest): List<String> {
    val lines = ArrayList<String>()
    val description = request.description?.let { "  $it" }.orEmpty()
    lines += "  request [${request.id}]$description"
    request.version?.let { lines += "    version $it" }
    request.purpose?.let { lines += "    purpose $it" }
    for (revision in request.revisions.take(MAX_REVISIONS_SHOWN)) {
        val stated = revision.revision?.let { "revision $it" } ?: "no revision stated"
        lines += "    affects ${revision.productId}  $stated"
    }
    val more = request.revisions.size - MAX_REVISIONS_SHOWN
    if (more > 0) lines += "    and $more more"
    requesterText(request)?.let { lines += "    requester $it" }
    return lines
}

private fun requesterText(request: ImportedChangeRequest): String? =
    when (request.requesterState) {
        ImportedApprovalDetailState.NONE -> null
        ImportedApprovalDetailState.READ -> {
            val who = request.requester
            listOfNotNull(
                listOfNotNull(who?.firstName, who?.lastName).joinToString(" ").takeIf { it.isNotEmpty() },
                who?.personId?.let { "[$it]" },
                who?.organization?.let { "of $it" },
            ).joinToString(" ")
        }
        ImportedApprovalDetailState.AMBIGUOUS -> "ambiguous"
        ImportedApprovalDetailState.UNREADABLE -> "not readable"
    }

/** The top-level `changes` object, or `null` when the file states nothing (the key is then left out). */
internal fun jsonChanges(changes: ImportedChanges?): JsonObject? {
    if (changes == null || changes.status == ChangeReadStatus.NONE) return null
    var budget = MAX_JSON_CHANGE_ENTRIES
    var cut = false

    fun <T> within(list: List<T>): List<T> {
        val kept = list.take(budget)
        budget -= kept.size
        if (kept.size < list.size) cut = true
        return kept
    }

    val requests =
        buildJsonArray {
            for (request in within(changes.requests)) add(requestObject(request, within(request.revisions)))
        }
    val orders =
        buildJsonArray {
            for (order in within(changes.orders)) {
                val named = within(order.requests)
                add(
                    buildJsonObject {
                        put("id", order.id)
                        order.description?.let { put("description", it) }
                        put("requests", buildJsonArray { for (id in named) add(JsonPrimitive(id)) })
                    },
                )
            }
        }
    return buildJsonObject {
        put("status", changes.status.name.lowercase(Locale.ROOT))
        changes.reason?.let { put("reason", it) }
        put("requests", requests)
        put("orders", orders)
        put("notEvaluated", changes.notEvaluated)
        put("unrecognised", changes.unrecognised)
        put("truncated", changes.truncated || cut)
    }
}

private fun requestObject(
    request: ImportedChangeRequest,
    revisions: List<ImportedAffectedRevision>,
): JsonObject =
    buildJsonObject {
        put("id", request.id)
        request.version?.let { put("version", it) }
        request.purpose?.let { put("purpose", it) }
        request.description?.let { put("description", it) }
        put(
            "revisions",
            buildJsonArray {
                for (revision in revisions) {
                    add(
                        buildJsonObject {
                            put("productId", revision.productId)
                            revision.revision?.let { put("revision", it) }
                        },
                    )
                }
            },
        )
        if (request.requesterState != ImportedApprovalDetailState.NONE) {
            putJsonObject("requester") {
                put("state", request.requesterState.name.lowercase(Locale.ROOT))
                request.requester?.let { who ->
                    who.personId?.let { put("personId", it) }
                    who.lastName?.let { put("lastName", it) }
                    who.firstName?.let { put("firstName", it) }
                    who.organization?.let { put("organization", it) }
                }
            }
        }
    }
