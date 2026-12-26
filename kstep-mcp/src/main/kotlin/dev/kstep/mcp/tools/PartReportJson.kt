package dev.kstep.mcp.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/*
 * The `partReport` of the worker is hostile input (ADR-0193): a script can steer what the worker prints. Every object is
 * rebuilt from known keys, numbers must be finite JSON numbers, text is cut and stripped of control characters and the
 * lists are capped. Part id, part name and key stay verbatim otherwise, so that a reported key can be used again.
 */

private const val MAX_PARTS = 64
private const val MAX_PARAMETERS_PER_PART = 64
private const val MAX_FEATURES = 512
internal const val MAX_PART_ID_CHARS = 200
internal const val MAX_PART_NAME_CHARS = 256
private const val MAX_FEATURE_NAME_CHARS = 128
private const val MAX_FEATURE_MESSAGE_CHARS = 200
private const val MAX_UNIT_CHARS = 16
private const val MAX_OMITTED = 1_000_000

internal const val MAX_MATERIAL_NAME_CHARS = 128
private const val MIN_DENSITY = 1.0
private const val MAX_DENSITY = 25_000.0
private const val MAX_REASON_CHARS = 32

internal val MASS_REASONS =
    setOf(
        "no_material",
        "measurement_failed",
        "invalid_shape",
        "no_solid",
        "multiple_solids",
        "no_volume",
        "out_of_range",
    )

private val PARAMETER_NAME = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")

internal class CleanParameter(
    val partId: String,
    val name: String,
    val json: JsonObject,
    val overridden: Boolean,
    val standard: CleanStandard? = null,
) {
    val key: String get() = "$partId.$name"
}

internal class CleanPart(
    val id: String,
    val name: String,
    val parameters: List<CleanParameter>,
    val features: List<JsonObject>,
    val material: JsonObject?,
    val massKg: Double?,
    val massUnavailable: String?,
)

internal class CleanPartReport(
    val parts: List<CleanPart>,
    val partsOmitted: Int,
    val featuresOmitted: Int,
)

/** The rebuilt report, or `null` when [element] is not the documented form. */
internal fun cleanPartReport(element: JsonElement?): CleanPartReport? {
    val report = element as? JsonObject ?: return null
    val raw = report["parts"] as? JsonArray ?: return null
    var featuresLeft = MAX_FEATURES
    var featuresOmitted = omitted(report["featuresOmitted"])
    var partsOmitted = omitted(report["partsOmitted"])
    val parts = ArrayList<CleanPart>()
    for (entry in raw) {
        val part = entry as? JsonObject
        val features = part?.get("features") as? JsonArray
        val id = cleanText(part?.get("id"), MAX_PART_ID_CHARS)
        if (part == null || id == null || parts.size >= MAX_PARTS) {
            partsOmitted++
            featuresOmitted += features?.size ?: 0
            continue
        }
        val parameters =
            (part["parameters"] as? JsonArray)
                .orEmpty()
                .asSequence()
                .mapNotNull { cleanParameter(id, it) }
                .take(MAX_PARAMETERS_PER_PART)
                .toList()
        val clean =
            features
                .orEmpty()
                .asSequence()
                .mapNotNull { cleanFeature(it) }
                .take(featuresLeft)
                .toList()
        featuresLeft -= clean.size
        featuresOmitted += (features?.size ?: 0) - clean.size
        val material = cleanMaterial(part["material"])
        val massKg = material?.let { cleanMassKg(part["massKg"]) }
        parts +=
            CleanPart(
                id,
                cleanText(part["name"], MAX_PART_NAME_CHARS) ?: "",
                parameters,
                clean,
                material,
                massKg,
                if (massKg == null) cleanMassReason(part) else null,
            )
    }
    return CleanPartReport(parts, partsOmitted, featuresOmitted)
}

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

private fun omitted(element: JsonElement?): Int =
    ((element as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: 0).coerceIn(0, MAX_OMITTED)

// Rebuilt from name and density; `inStep` is set here, not taken from the worker (ADR-0194).
private fun cleanMaterial(element: JsonElement?): JsonObject? {
    val o = element as? JsonObject ?: return null
    val name = cleanText(o["name"], MAX_MATERIAL_NAME_CHARS)?.takeIf { it.isNotBlank() } ?: return null
    val density =
        finiteNumber(o["densityKgPerM3"])?.doubleOrNull?.takeIf { it in MIN_DENSITY..MAX_DENSITY } ?: return null
    return buildJsonObject {
        put("name", name)
        put("densityKgPerM3", density)
        put("inStep", false)
    }
}

private fun cleanMassKg(element: JsonElement?): Double? = finiteNumber(element)?.doubleOrNull?.takeIf { it > 0.0 }

// Why there is no mass. Only known ids; "no_material" only when the worker sent neither a material nor a reason.
private fun cleanMassReason(part: JsonObject): String {
    val reason = cleanText(part["massUnavailable"], MAX_REASON_CHARS)
    val nothingSent = isAbsent(part["material"]) && isAbsent(part["massUnavailable"])
    return when {
        reason != null && reason in MASS_REASONS -> reason
        nothingSent -> "no_material"
        else -> "unknown"
    }
}

private fun isAbsent(element: JsonElement?): Boolean = element == null || element is JsonNull

private fun cleanParameter(
    partId: String,
    element: JsonElement,
): CleanParameter? {
    val o = element as? JsonObject ?: return null
    val name = cleanText(o["name"], MAX_PARAMETER_KEY_CHARS)?.takeIf { PARAMETER_NAME.matches(it) } ?: return null
    val type = cleanText(o["type"], 8)?.takeIf { it == "double" || it == "int" } ?: return null

    fun number(key: String): JsonPrimitive? {
        val d = finiteNumber(o[key])?.doubleOrNull ?: return null
        if (type == "double") return JsonPrimitive(d)
        val whole = d >= Int.MIN_VALUE && d <= Int.MAX_VALUE && d == kotlin.math.floor(d)
        return if (whole) JsonPrimitive(d.toInt()) else null
    }
    val value = number("value") ?: return null
    val default = number("default") ?: return null
    val overridden = (o["overridden"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
    val standard = cleanStandard(o["standard"], value.double, o["deviates"])
    val json =
        buildJsonObject {
            put("name", name)
            put("key", "$partId.$name")
            put("type", type)
            put("value", value)
            put("default", default)
            put("min", number("min") ?: JsonNull)
            put("max", number("max") ?: JsonNull)
            put("unit", cleanText(o["unit"], MAX_UNIT_CHARS) ?: "")
            put("overridden", overridden)
            if (standard != null) {
                put("standard", standard.json)
                put("deviates", standard.deviates?.let { JsonPrimitive(it) } ?: JsonNull)
            }
        }
    return CleanParameter(partId, name, json, overridden, standard)
}

private fun cleanFeature(element: JsonElement): JsonObject? {
    val o = element as? JsonObject ?: return null
    val name = cleanText(o["name"], MAX_FEATURE_NAME_CHARS) ?: return null
    val index = (o["index"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
    val outcome = cleanText(o["outcome"], 8)?.takeIf { it == "ok" || it == "failed" } ?: return null
    return buildJsonObject {
        put("name", name)
        put("index", index)
        put("outcome", outcome)
        if (outcome == "failed") {
            val message = cleanText(o["message"], MAX_FEATURE_MESSAGE_CHARS).orEmpty()
            put("message", plainText(message, MAX_FEATURE_MESSAGE_CHARS))
        }
    }
}
