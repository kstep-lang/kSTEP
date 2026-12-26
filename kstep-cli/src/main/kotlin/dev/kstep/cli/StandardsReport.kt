package dev.kstep.cli

import dev.kstep.script.ParamInfo
import dev.kstep.script.StandardValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// The provenance of `standard(...)` values in the output of `export`, `render` and the worker report (ADR-0203).

/** The encoded size all `standard` fields of the parameters of a `partReport` may take. */
internal const val MAX_REPORTED_STANDARD_BYTES = 128 * 1024

/** The encoded size the `standards` object of `export` and `render` may take (its lists, after [asciiJson]). */
internal const val MAX_EXPORT_STANDARD_BYTES = 64 * 1024

private const val MAX_TEXT_VALUES = 20
private const val MAX_TEXT_DEVIATIONS = 64

internal fun standardValueJson(value: StandardValue): JsonObject =
    buildJsonObject {
        put("package", value.packageId)
        put("edition", value.edition)
        put("sha256", value.packageSha256)
        put("table", value.table)
        putJsonObject("row") { value.row.forEach { (key, cell) -> put(key, cell) } }
        put("column", value.column)
        // ADR-0205: a value of a values file is never written.
        if (value.withheld) {
            put("redacted", true)
            put("verification", value.verification)
        } else {
            put("value", value.value)
        }
        put("unit", value.unit)
        put("applies", value.applies)
        putJsonArray("openPoints") { value.openPoints.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
    }

/**
 * The `standards` object: deviations first (they take the budget before the values), `deviationCount` is always exact.
 * `null` when the run read no standard value, so that the output of scripts without one does not change.
 */
internal fun standardsJson(
    values: List<StandardValue>,
    parameters: List<ParamInfo>,
): JsonObject? {
    if (values.isEmpty()) return null
    val deviating = parameters.filter { it.deviates }
    var budget = MAX_EXPORT_STANDARD_BYTES

    fun take(entry: JsonObject): Boolean {
        val size = asciiJson(entry.toString()).length + 1
        if (size > budget) {
            budget = 0
            return false
        }
        budget -= size
        return true
    }

    val deviations = ArrayList<JsonObject>()
    for (parameter in deviating) {
        val standard = checkNotNull(parameter.standard)
        val entry =
            buildJsonObject {
                put("key", parameter.key)
                if (standard.withheld) {
                    put("redacted", true)
                } else {
                    put("value", parameter.value.toDouble())
                    put("standardValue", standard.value)
                }
                put("unit", standard.unit)
                put("source", standard.source())
            }
        if (!take(entry)) break
        deviations += entry
    }
    val listed = ArrayList<JsonObject>()
    for (value in values) {
        val entry = standardValueJson(value)
        if (!take(entry)) break
        listed += entry
    }
    return buildJsonObject {
        put("deviations", JsonArray(deviations))
        put("deviationCount", deviating.size)
        put("values", JsonArray(listed))
        put("valuesOmitted", values.size - listed.size)
    }
}

/** The text lines of the values and deviations; empty when the run read no standard value. */
internal fun standardLines(
    values: List<StandardValue>,
    parameters: List<ParamInfo>,
): List<String> {
    val lines = ArrayList<String>()
    values.take(MAX_TEXT_VALUES).forEach { value ->
        val row = value.row.entries.joinToString(", ") { "${it.key}=${it.value}" }
        val open = if (value.applies) "" else " (${value.openPoints.joinToString("; ")})"
        val method = value.verification?.let { ", verified by $it" }.orEmpty()
        val number = if (value.withheld) "value withheld$method" else "${value.value} ${value.unit}"
        lines += printable("Standard value ${value.source()} row $row column ${value.column}: $number$open")
    }
    if (values.size > MAX_TEXT_VALUES) lines += "... and ${values.size - MAX_TEXT_VALUES} more standard value(s)"
    val deviating = parameters.filter { it.deviates }
    deviating.take(MAX_TEXT_DEVIATIONS).forEach { parameter ->
        val standard = checkNotNull(parameter.standard)
        lines +=
            printable(
                if (standard.withheld) {
                    "Deviation: ${parameter.key} differs from the standard value from ${standard.source()} " +
                        "(value withheld)"
                } else {
                    "Deviation: ${parameter.key} = ${parameter.value.toDouble()} ${standard.unit}, " +
                        "standard ${standard.value} ${standard.unit} from ${standard.source()}"
                },
            )
    }
    if (deviating.size > MAX_TEXT_DEVIATIONS) {
        lines += "... and ${deviating.size - MAX_TEXT_DEVIATIONS} more deviation(s)"
    }
    return lines
}
