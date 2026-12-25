package dev.kstep.cli

import dev.kstep.script.FeatureOutcome
import dev.kstep.script.FeatureRecord
import dev.kstep.script.ParamInfo
import dev.kstep.script.ParamType
import dev.kstep.script.PartSummary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val MAX_REPORTED_PARTS = 64

/** Across all parts. */
internal const val MAX_REPORTED_FEATURES = 512

/**
 * The encoded size all feature entries together may take. The count alone is not enough: 512 features with non-ASCII
 * names and messages would exceed the 1 MiB the reader of the worker's output accepts.
 */
internal const val MAX_REPORTED_FEATURE_BYTES = 256 * 1024

private const val MAX_FEATURE_MESSAGE_CHARS = 200

/**
 * The `partReport` object of a worker result (ADR-0193): the parts of the run with their parameters and feature
 * protocol. Every part with parameters is listed (at most 8 by the host's limit), the others fill up to
 * [MAX_REPORTED_PARTS], in run order; parameters are never cut. `millis` is left out, it is not deterministic.
 */
internal fun partReportJson(
    parts: List<PartSummary>,
    parameters: List<ParamInfo>,
): JsonObject {
    val byPart = parameters.groupBy { it.partId }
    var others = MAX_REPORTED_PARTS - parts.count { it.id in byPart }
    var featureCount = 0
    var featureBytes = 0
    var featuresFull = false
    var partsOmitted = 0
    var featuresOmitted = 0
    val listed = ArrayList<JsonObject>()
    for (part in parts) {
        val own = byPart[part.id]
        if (own == null && others-- <= 0) {
            partsOmitted++
            featuresOmitted += part.features.size
            continue
        }
        val features = ArrayList<JsonObject>()
        for (record in part.features) {
            val entry = if (featuresFull || featureCount >= MAX_REPORTED_FEATURES) null else featureJson(record)
            val size = entry?.let { asciiJson(it.toString()).length } ?: 0
            if (entry == null || featureBytes + size > MAX_REPORTED_FEATURE_BYTES) {
                featuresFull = true
                featuresOmitted++
                continue
            }
            featureCount++
            featureBytes += size
            features += entry
        }
        listed +=
            buildJsonObject {
                put("id", part.id)
                put("name", part.name)
                put("parameters", JsonArray(own.orEmpty().map(::parameterJson)))
                put("features", JsonArray(features))
            }
    }
    return buildJsonObject {
        put("parts", JsonArray(listed))
        put("partsOmitted", partsOmitted)
        put("featuresOmitted", featuresOmitted)
    }
}

private fun parameterJson(info: ParamInfo): JsonObject =
    buildJsonObject {
        put("name", info.name)
        put("type", if (info.type == ParamType.INT) "int" else "double")
        put("value", JsonPrimitive(info.value))
        put("default", JsonPrimitive(info.default))
        put("min", info.min?.let { JsonPrimitive(it) } ?: JsonNull)
        put("max", info.max?.let { JsonPrimitive(it) } ?: JsonNull)
        put("unit", info.unit)
        put("overridden", info.overridden)
    }

private fun featureJson(record: FeatureRecord): JsonObject =
    buildJsonObject {
        put("name", record.name)
        put("index", record.index)
        when (val outcome = record.outcome) {
            FeatureOutcome.Ok -> put("outcome", "ok")
            is FeatureOutcome.Failed -> {
                put("outcome", "failed")
                put("message", outcome.message.filter { !it.isISOControl() }.take(MAX_FEATURE_MESSAGE_CHARS))
            }
        }
    }

/**
 * [json] with every non-ASCII char written as `\uXXXX` (UTF-16 units, so a lone surrogate survives). In a JSON text
 * such a char can only stand inside a string, so the document means the same.
 */
internal fun asciiJson(json: String): String {
    if (json.all { it.code < ASCII_LIMIT }) return json
    val out = StringBuilder(json.length + json.length / 2)
    for (c in json) {
        if (c.code < ASCII_LIMIT) {
            out.append(c)
        } else {
            out.append("\\u").append(c.code.toString(HEX).padStart(UNICODE_DIGITS, '0'))
        }
    }
    return out.toString()
}

private const val ASCII_LIMIT = 0x80
private const val HEX = 16
private const val UNICODE_DIGITS = 4
