package dev.kstep.mcp.tools

import dev.kstep.rules.pack.RuleUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

// The `standard` field of a worker parameter (ADR-0203). Hostile input: every object is rebuilt from known keys. A
// field that is there but unreadable becomes `{"omitted": true, ...}`, it is never dropped.

private const val MAX_STANDARD_CHARS = 64
private const val MAX_ROW_KEYS = 4
private const val MAX_OPEN_POINTS = 3
private const val MAX_OPEN_POINT_CHARS = 200

private val SHA256 = Regex("[0-9a-f]{64}")
private val UNITS = RuleUnit.entries.map { it.id }.toSet()

internal class CleanStandard(
    val json: JsonObject,
    /** `null` if it could not be told. */
    val deviates: Boolean?,
)

/**
 * `null` only if the parameter has no `standard` field. [value] is the cleaned value of the parameter; [workerDeviates]
 * is only used when the standard value itself cannot be read.
 */
internal fun cleanStandard(
    element: JsonElement?,
    value: Double,
    workerDeviates: JsonElement?,
): CleanStandard? {
    if (element == null) return null
    val o = element as? JsonObject
    val full = o?.let { rebuild(it) }
    if (full != null) return CleanStandard(full.first, value != full.second)
    val flags = listOf(flag(workerDeviates), flag(o?.get("deviates")))
    val deviates = if (flags.any { it == true }) true else flags.firstOrNull { it != null }
    val applies = flag(o?.get("applies"))
    val omitted =
        buildJsonObject {
            put("omitted", true)
            put("deviates", deviates?.let { JsonPrimitive(it) } ?: JsonNull)
            put("applies", applies?.let { JsonPrimitive(it) } ?: JsonNull)
        }
    return CleanStandard(omitted, deviates)
}

private fun flag(element: JsonElement?): Boolean? = (element as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun shortText(element: JsonElement?): String? =
    cleanText(element, MAX_STANDARD_CHARS)?.takeIf { it.isNotBlank() }

// The object and its value, or null if any part is not of the documented form.
private fun rebuild(o: JsonObject): Pair<JsonObject, Double>? {
    val packageId = shortText(o["package"]) ?: return null
    val edition = shortText(o["edition"]) ?: return null
    val sha256 = shortText(o["sha256"])?.takeIf { SHA256.matches(it) } ?: return null
    val table = shortText(o["table"]) ?: return null
    val column = shortText(o["column"]) ?: return null
    val value = finiteNumber(o["value"])?.doubleOrNull ?: return null
    val unit = shortText(o["unit"])?.takeIf { it in UNITS } ?: return null
    val row = cleanRow(o["row"]) ?: return null
    val points = cleanPoints(o["openPoints"]) ?: return null
    val applies = flag(o["applies"]) ?: return null
    val json =
        buildJsonObject {
            put("package", packageId)
            put("edition", edition)
            put("sha256", sha256)
            put("table", table)
            put("row", row)
            put("column", column)
            put("value", value)
            put("unit", unit)
            put("applies", applies && points.isEmpty())
            put("openPoints", JsonArray(points))
        }
    return json to value
}

private fun cleanRow(element: JsonElement?): JsonObject? {
    val row = element as? JsonObject ?: return null
    if (row.size > MAX_ROW_KEYS) return null
    val cells = LinkedHashMap<String, JsonElement>()
    for ((key, cell) in row) {
        val name = shortText(JsonPrimitive(key)) ?: return null
        cells[name] = JsonPrimitive(cleanText(cell, MAX_STANDARD_CHARS) ?: return null)
    }
    return JsonObject(cells)
}

private fun cleanPoints(element: JsonElement?): List<JsonElement>? {
    val points = element as? JsonArray ?: return null
    return points.take(MAX_OPEN_POINTS).map {
        JsonPrimitive(plainText(cleanText(it, MAX_OPEN_POINT_CHARS) ?: return null, MAX_OPEN_POINT_CHARS))
    }
}

/** The addition to the text line of a parameter bound to a standard value; printable ASCII only. */
internal fun standardSuffix(standard: CleanStandard?): String {
    if (standard == null) return ""

    fun field(key: String) = (standard.json[key] as? JsonPrimitive)?.content.orEmpty()
    val source =
        if ("omitted" in standard.json) {
            ", standard value omitted"
        } else {
            ", standard ${field("value")} ${field("unit")} from " +
                plainText("${field("package")}@${field("edition")}#${field("table")}", 3 * MAX_STANDARD_CHARS + 2)
        }
    return source + if (standard.deviates == true) " DEVIATES" else ""
}
