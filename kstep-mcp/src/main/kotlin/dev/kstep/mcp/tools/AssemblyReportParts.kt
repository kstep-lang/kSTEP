package dev.kstep.mcp.tools

import dev.kstep.geometry.UndeterminedReason
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * What `interference-report/0` (ADR-0216) and `motion-report/0` (ADR-0219) share: the instances, the unchecked parts and
 * the limits of the check. Hostile input, like the rest of the document.
 */

// The limits of the check (`AssemblyInterference` in kstep-shape, no dependency of this module); a test keeps them equal.
internal const val MAX_INSTANCES = 256
internal const val MAX_PAIRS = 2_000
internal const val NEAR_DISTANCE_MM = 10.0

private const val MAX_UNCHECKED_PARTS = 4096
private const val MAX_LABEL_CHARS = 1024
private const val TIME_BUDGET = "time_budget"
internal const val UNKNOWN_REASON = "unknown"

internal val PAIR_REASONS: Set<String> = UndeterminedReason.entries.map { it.id }.toSet() + TIME_BUDGET

internal val PART_REASONS =
    setOf("no_shape", "unsupported_usage", "no_solid", "invalid_shape", "geometry_error", "not_in_assembly")

internal class CleanUncheckedPart(
    val label: String,
    val partNumber: String?,
    val reason: String,
)

/** The `instances` of [o], [count] of them; [labels] gets one `path (part number)` each. */
internal fun rebuildInstances(
    o: JsonObject,
    count: Int,
    labels: MutableList<String>,
    texts: WorkerTexts,
): JsonArray =
    buildJsonArray {
        val entries = array(o["instances"])
        if (entries.size != count) bad()
        entries.forEachIndexed { position, element ->
            val instance = obj(element)
            val index = int(instance["index"], 1, count.toLong())
            if (index != position + 1L) bad()
            val path = requiredText(texts, instance, "path", MAX_LABEL_CHARS)
            val partNumber = requiredText(texts, instance, "partNumber", MAX_PART_ID_CHARS)
            labels += "$path ($partNumber)"
            addJsonObject {
                put("index", index)
                put("path", path)
                put("partNumber", partNumber)
            }
        }
    }

/** The `uncheckedParts` of [o]; [out] gets the rebuilt entries. */
internal fun rebuildUncheckedParts(
    o: JsonObject,
    out: MutableList<CleanUncheckedPart>,
    texts: WorkerTexts,
): JsonArray =
    buildJsonArray {
        val entries = array(o["uncheckedParts"])
        if (entries.size > MAX_UNCHECKED_PARTS) bad()
        for (element in entries) {
            val part = obj(element)
            val label = requiredText(texts, part, "label", MAX_LABEL_CHARS)
            val partNumber =
                if (part["partNumber"] is JsonNull) {
                    null
                } else {
                    requiredText(texts, part, "partNumber", MAX_PART_ID_CHARS)
                }
            val sent = string(part["reason"])
            val reason = if (sent in PART_REASONS) sent else UNKNOWN_REASON
            out += CleanUncheckedPart(label, partNumber, reason)
            add(
                buildJsonObject {
                    put("label", label)
                    put("partNumber", partNumber)
                    put("reason", reason)
                },
            )
        }
    }

/** A string, also an empty one; never JSON null. */
internal fun requiredText(
    texts: WorkerTexts,
    o: JsonObject,
    key: String,
    max: Int,
): String {
    string(o[key])
    return texts.text(o, key, max).orEmpty()
}
