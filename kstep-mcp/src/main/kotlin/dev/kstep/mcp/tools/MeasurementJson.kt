package dev.kstep.mcp.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/*
 * The measurement documents of the workers are hostile input (ADR-0188): a script or a STEP file can steer what a worker
 * prints. Nothing is passed on as it is. The tools rebuild every object from known keys; numbers must be finite JSON
 * numbers (a string such as "NaN" is dropped), text is cut and stripped of control characters, lists are capped.
 */

internal const val MAX_MEASURED_SHAPES_REPORTED = 64
internal const val MAX_MEASURED_NAME_CHARS = 200
private const val MAX_REASON_CHARS = 200
private val CENTROID_KINDS = setOf("volume", "surface")

internal fun cleanText(
    element: JsonElement?,
    max: Int,
): String? =
    (element as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.filter { !it.isISOControl() }
        ?.take(max)

/** A finite JSON number as a number, else `null` (never a string, NaN or Infinity). */
internal fun finiteNumber(element: JsonElement?): JsonPrimitive? {
    val p = element as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    val d = p.doubleOrNull ?: return null
    return if (d.isFinite()) JsonPrimitive(d) else null
}

internal fun cleanBox(element: JsonElement?): JsonObject? {
    val o = element as? JsonObject ?: return null
    val keys = listOf("minX", "minY", "minZ", "maxX", "maxY", "maxZ")
    val values = keys.map { finiteNumber(o[it]) ?: return null }
    return buildJsonObject { keys.zip(values).forEach { (k, v) -> put(k, v) } }
}

private fun cleanCentroid(element: JsonElement?): JsonObject? {
    val o = element as? JsonObject ?: return null
    val x = finiteNumber(o["x"]) ?: return null
    val y = finiteNumber(o["y"]) ?: return null
    val z = finiteNumber(o["z"]) ?: return null
    return buildJsonObject {
        put("x", x)
        put("y", y)
        put("z", z)
    }
}

/** One measured shape or part: known keys only. [idKey] is the name of the identifier key (`productDefinitionId` or `productId`). */
internal fun cleanMeasuredEntry(
    entry: JsonObject,
    idKey: String,
): JsonObject =
    buildJsonObject {
        put("name", cleanText(entry["name"], MAX_MEASURED_NAME_CHARS) ?: "")
        cleanText(entry[idKey], MAX_MEASURED_NAME_CHARS)?.let { put(idKey, it) }
        finiteInt(entry["line"])?.let { put("line", it) }
        val error = cleanText(entry["error"], MAX_REASON_CHARS)
        if (error != null) {
            put("error", error)
            return@buildJsonObject
        }
        put("volume", finiteNumber(entry["volume"]) ?: JsonNull)
        put("area", finiteNumber(entry["area"]) ?: JsonNull)
        put("boundingBox", cleanBox(entry["boundingBox"]) ?: JsonNull)
        put("centroid", cleanCentroid(entry["centroid"]) ?: JsonNull)
        val kind = cleanText(entry["centroidKind"], 16)?.takeIf { it in CENTROID_KINDS }
        put("centroidKind", kind?.let { JsonPrimitive(it) } ?: JsonNull)
        val valid = (entry["valid"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        put("valid", valid?.let { JsonPrimitive(it) } ?: JsonNull)
        finiteInt(entry["solidCount"])?.let { put("solidCount", it) }
    }

private fun finiteInt(element: JsonElement?): Int? = (element as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

/**
 * The `measurements` block `run_script` reports, rebuilt from the worker's `measurements` object; `null` when the worker
 * sent none or something that is not the documented form. [maxShapes] cuts the list further (size bound of the answer).
 */
internal fun cleanMeasurements(
    element: JsonElement?,
    maxShapes: Int = MAX_MEASURED_SHAPES_REPORTED,
): JsonObject? {
    val o = element as? JsonObject ?: return null
    val available = (o["available"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
    if (!available) {
        return buildJsonObject {
            put("available", false)
            put("reason", cleanText(o["reason"], MAX_REASON_CHARS) ?: "measurements are not available")
        }
    }
    val all = (o["shapes"] as? JsonArray).orEmptyList().mapNotNull { it as? JsonObject }
    val limit = maxShapes.coerceIn(0, MAX_MEASURED_SHAPES_REPORTED)
    val shapes = all.take(limit).map { cleanMeasuredEntry(it, "productDefinitionId") }
    val reportedTruncated = (o["shapesTruncated"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
    val totals = o["totals"] as? JsonObject
    return buildJsonObject {
        put("available", true)
        put("unit", "mm")
        put("shapes", JsonArray(shapes))
        put("shapesTruncated", reportedTruncated || all.size > shapes.size)
        put(
            "totals",
            buildJsonObject {
                put("volume", finiteNumber(totals?.get("volume")) ?: JsonNull)
                put("area", finiteNumber(totals?.get("area")) ?: JsonNull)
                put("boundingBox", cleanBox(totals?.get("boundingBox")) ?: JsonNull)
                val allValid = (totals?.get("allValid") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                put("allValid", allValid?.let { JsonPrimitive(it) } ?: JsonNull)
            },
        )
    }
}

private fun JsonArray?.orEmptyList(): List<JsonElement> = this ?: emptyList()

private const val MAX_EXPECTATIONS_REPORTED = 32
private val EXPECTATION_CHECKS = setOf("volume_between", "area_between", "bbox_within", "centroid_near", "valid")
private val EXPECTATION_NUMBER_KEYS = listOf("value", "min", "max", "tolerance", "x", "y", "z")

private fun cleanExpectationValue(element: JsonElement?): JsonObject {
    val o = element as? JsonObject ?: return JsonObject(emptyMap())
    return buildJsonObject {
        for (key in EXPECTATION_NUMBER_KEYS) {
            val p = o[key] as? JsonPrimitive ?: continue
            if (p is JsonNull) {
                if (key == "value") put(key, JsonNull)
                continue
            }
            if (!p.isString) {
                (finiteNumber(p) ?: p.booleanOrNull?.let { JsonPrimitive(it) })?.let { put(key, it) }
            }
        }
        if (o["boundingBox"] != null) put("boundingBox", cleanBox(o["boundingBox"]) ?: JsonNull)
        cleanText(o["unavailable"], MAX_REASON_CHARS)?.let { put("unavailable", it) }
    }
}

/** The `expectations` array of a `KSTEP-S-020` error (ADR-0188), rebuilt from known keys, at most 32 entries. */
internal fun cleanExpectations(element: JsonElement?): JsonArray? {
    val array = element as? JsonArray ?: return null
    return JsonArray(
        array.take(MAX_EXPECTATIONS_REPORTED).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val check = cleanText(o["check"], 32)?.takeIf { it in EXPECTATION_CHECKS } ?: return@mapNotNull null
            buildJsonObject {
                put("label", cleanText(o["label"], MAX_MEASURED_NAME_CHARS) ?: "")
                finiteInt(o["line"])?.let { put("line", it) }
                put("check", check)
                put("actual", cleanExpectationValue(o["actual"]))
                put("expected", cleanExpectationValue(o["expected"]))
            }
        },
    )
}
