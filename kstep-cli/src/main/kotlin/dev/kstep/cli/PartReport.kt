package dev.kstep.cli

import dev.kstep.script.FeatureOutcome
import dev.kstep.script.FeatureRecord
import dev.kstep.script.MassReason
import dev.kstep.script.ParamInfo
import dev.kstep.script.ParamType
import dev.kstep.script.PartMass
import dev.kstep.script.PartSummary
import dev.kstep.script.StandardValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.MathContext

internal const val MAX_REPORTED_PARTS = 64

/** Across all parts. */
internal const val MAX_REPORTED_FEATURES = 512

/**
 * The encoded size all feature entries together may take. The count alone is not enough: 512 features with non-ASCII
 * names and messages would exceed the 1 MiB the reader of the worker's output accepts.
 */
internal const val MAX_REPORTED_FEATURE_BYTES = 256 * 1024

private const val MAX_FEATURE_MESSAGE_CHARS = 200

/** The encoded size the `parts` list of a plain `export --output json` may take (ADR-0194). */
internal const val MAX_REPORTED_MASS_BYTES = 64 * 1024

private const val TEXT_DIGITS = 6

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
    val standardBudget = StandardBudget()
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
                put("parameters", JsonArray(own.orEmpty().map { parameterJson(it, standardBudget) }))
                put("features", JsonArray(features))
                putMass(part)
            }
    }
    return buildJsonObject {
        put("parts", JsonArray(listed))
        put("partsOmitted", partsOmitted)
        put("featuresOmitted", featuresOmitted)
    }
}

/** Material and mass of one part (ADR-0194). The material is never part of the STEP file, hence `inStep`. */
internal fun JsonObjectBuilder.putMass(part: PartSummary) {
    val material = part.material
    put(
        "material",
        if (material == null) {
            JsonNull
        } else {
            buildJsonObject {
                put("name", material.name)
                put("densityKgPerM3", material.densityKgPerM3)
                put("inStep", false)
            }
        },
    )
    when (val mass = part.mass) {
        is PartMass.Computed -> {
            put("massKg", mass.kg)
            put("massUnavailable", JsonNull)
        }
        is PartMass.NotSpecified -> {
            put("massKg", JsonNull)
            put("massUnavailable", mass.reason.id)
        }
    }
}

/**
 * The `parts` of a plain `export --output json` and the number of parts left out: at most [MAX_REPORTED_PARTS] and
 * [MAX_REPORTED_MASS_BYTES] after [asciiJson]. `null` when no part has a material, so that the output of scripts
 * without one does not change.
 */
internal fun partMassesJson(parts: List<PartSummary>): Pair<JsonArray, Int>? {
    if (parts.none { it.material != null }) return null
    val listed = ArrayList<JsonObject>()
    var bytes = 0
    for (part in parts.take(MAX_REPORTED_PARTS)) {
        val entry =
            buildJsonObject {
                put("id", part.id)
                put("name", part.name)
                putMass(part)
            }
        bytes += asciiJson(entry.toString()).length + 1
        if (bytes > MAX_REPORTED_MASS_BYTES) break
        listed += entry
    }
    return JsonArray(listed) to parts.size - listed.size
}

/** The mass lines of the text output of `export`; empty when no part has a material. */
internal fun partMassLines(parts: List<PartSummary>): List<String> {
    if (parts.none { it.material != null }) return emptyList()
    val lines = parts.take(MAX_REPORTED_PARTS).mapTo(ArrayList()) { massLine(it) }
    if (parts.size > MAX_REPORTED_PARTS) lines += "... and ${parts.size - MAX_REPORTED_PARTS} more part(s)"
    return lines
}

private fun massLine(part: PartSummary): String {
    val material = part.material
    val mass = part.mass
    val result =
        when (mass) {
            is PartMass.Computed -> "mass ${decimal(mass.kg)} kg"
            is PartMass.NotSpecified -> "mass not specified (${reasonText(mass.reason)})"
        }
    val made =
        material?.let { "material '${printable(it.name)}' (${decimal(it.densityKgPerM3)} kg/m3), " }.orEmpty()
    return "Part ${printable(part.id)}: $made$result"
}

private fun reasonText(reason: MassReason): String =
    when (reason) {
        MassReason.NO_MATERIAL -> "no material"
        MassReason.MEASUREMENT_FAILED -> "the shape could not be measured"
        MassReason.INVALID_SHAPE -> "invalid shape"
        MassReason.NO_SOLID -> "no solid"
        MassReason.MULTIPLE_SOLIDS -> "more than one solid"
        MassReason.NO_VOLUME -> "no volume"
        MassReason.OUT_OF_RANGE -> "mass out of range"
    }

// Independent of the locale, six significant digits, never in exponent form.
private fun decimal(value: Double): String =
    BigDecimal
        .valueOf(value)
        .round(MathContext(TEXT_DIGITS))
        .stripTrailingZeros()
        .toPlainString()

// A part id may hold format characters such as bidi overrides: none of them reaches the terminal.
internal fun printable(text: String): String {
    val out = StringBuilder()
    text.codePoints().forEach { if (Character.getType(it) !in UNPRINTABLE) out.appendCodePoint(it) }
    return out.toString()
}

private val UNPRINTABLE =
    setOf(
        Character.CONTROL.toInt(),
        Character.FORMAT.toInt(),
        Character.LINE_SEPARATOR.toInt(),
        Character.PARAGRAPH_SEPARATOR.toInt(),
        Character.SURROGATE.toInt(),
    )

// The encoded size left for the `standard` fields of one report (ADR-0203).
private class StandardBudget {
    private var left = MAX_REPORTED_STANDARD_BYTES

    // The full object, or a short one that still says that the parameter deviates.
    fun entry(
        standard: StandardValue,
        deviates: Boolean,
    ): JsonObject {
        val full = standardValueJson(standard)
        val size = asciiJson(full.toString()).length
        if (size <= left) {
            left -= size
            return full
        }
        left = 0
        return buildJsonObject {
            put("omitted", true)
            put("deviates", deviates)
            put("applies", standard.applies)
        }
    }
}

private fun parameterJson(
    info: ParamInfo,
    standardBudget: StandardBudget,
): JsonObject =
    buildJsonObject {
        put("name", info.name)
        put("type", if (info.type == ParamType.INT) "int" else "double")
        // ADR-0205: not reachable over MCP (values files are never loaded there), only a safeguard.
        if (info.standard?.withheld == true) {
            put("value", JsonNull)
            put("default", JsonNull)
            // ADR-0210: a limit bound to the value would be the value.
            put("min", JsonNull)
            put("max", JsonNull)
            put("redacted", true)
        } else {
            put("value", JsonPrimitive(info.value))
            put("default", JsonPrimitive(info.default))
            put("min", info.min?.let { JsonPrimitive(it) } ?: JsonNull)
            put("max", info.max?.let { JsonPrimitive(it) } ?: JsonNull)
        }
        put("unit", info.unit)
        put("overridden", info.overridden)
        info.standard?.let {
            put("standard", standardBudget.entry(it, info.deviates))
            put("deviates", info.deviates)
        }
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
