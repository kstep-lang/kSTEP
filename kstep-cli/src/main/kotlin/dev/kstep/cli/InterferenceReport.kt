package dev.kstep.cli

import dev.kstep.geometry.OcctKernel
import dev.kstep.shape.CheckedPair
import dev.kstep.shape.PairRelation
import dev.kstep.shape.UncheckedPart
import dev.kstep.shape.kinematics.SolvedPosition
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.math.BigDecimal
import java.math.MathContext

// The report of `kstep interference` (ADR-0216): interference-report/0 and its text form. No time stamp and no script
// path, so two runs of the same script give the same bytes. Nothing is shortened.

internal const val INTERFERENCE_SCHEMA = "interference-report/0"
private const val SIGNIFICANT_DIGITS = 6
private const val PAIR_OVERHEAD = 96
private const val LINE_OVERHEAD = 48
private const val DECLARED_OVERHEAD = 32

/** One placed instance; [path] is the usage path, `root` for a shaped top assembly. */
internal data class ReportInstance(
    val path: String,
    val partNumber: String,
)

/** Everything a report says. The pairs refer to [instances] by position (0-based; the report counts from 1). */
internal class InterferenceResult(
    val clearanceMm: Double,
    val instances: List<ReportInstance>,
    val pairs: List<CheckedPair>,
    val boxSeparatedPairs: Int,
    val boxSeparatedMinimumMm: Double,
    val unchecked: List<UncheckedPart>,
    /** The checked position (ADR-0218); `null` = the `place(...)` position. */
    val position: SolvedPosition? = null,
    /** The mechanism name of [position], cleaned for display. */
    val mechanismName: String = position?.mechanism?.name.orEmpty(),
) {
    val findings: Int = pairs.count { it.finding }
    val notCheckedPairs: Int = pairs.count { it.relation is PairRelation.NotChecked }
    val complete: Boolean = unchecked.isEmpty() && notCheckedPairs == 0
    val verdict: InterferenceVerdict =
        when {
            findings > 0 -> InterferenceVerdict.FINDINGS
            !complete -> InterferenceVerdict.INCOMPLETE
            else -> InterferenceVerdict.CLEAR
        }
}

/** This result as the check of [position]. */
internal fun InterferenceResult.at(
    position: SolvedPosition,
    mechanismName: String,
): InterferenceResult =
    InterferenceResult(
        clearanceMm,
        instances,
        pairs,
        boxSeparatedPairs,
        boxSeparatedMinimumMm,
        unchecked,
        position,
        mechanismName,
    )

private fun PairRelation.state(): String =
    when (this) {
        is PairRelation.Overlap -> "overlap"
        PairRelation.Contact -> "contact"
        is PairRelation.Separate -> "separate"
        is PairRelation.NotChecked -> "not_checked"
    }

/** Six significant digits, plain notation, always with a decimal point. */
internal fun rounded(value: Double): String = plain(BigDecimal(value).round(MathContext(SIGNIFICANT_DIGITS)))

internal fun full(value: Double): String = plain(BigDecimal.valueOf(value))

internal fun plain(value: BigDecimal): String {
    val text = if (value.signum() == 0) "0" else value.stripTrailingZeros().toPlainString()
    return if ('.' in text) text else "$text.0"
}

/** A distance below the demanded clearance is never shown as a value that would satisfy it. */
private fun distanceText(
    pair: CheckedPair,
    distance: Double,
    clearanceMm: Double,
): String {
    val short = rounded(distance)
    return if (pair.finding && short.toDouble() >= clearanceMm) full(distance) else short
}

@OptIn(ExperimentalSerializationApi::class)
internal fun number(text: String?): JsonElement = if (text == null) JsonNull else JsonUnquotedLiteral(text)

internal fun interferenceJson(result: InterferenceResult): String {
    val document =
        buildJsonObject {
            put("schema", INTERFERENCE_SCHEMA)
            put("verdict", result.verdict.id)
            put("complete", result.complete)
            put("clearanceMm", number(full(result.clearanceMm)))
            put("contactToleranceMm", number(full(OcctKernel.CONTACT_TOLERANCE_MM)))
            result.position?.let { put("position", positionJson(it, result.mechanismName)) }
            put("instanceCount", result.instances.size)
            put("pairCount", result.pairs.size + result.boxSeparatedPairs)
            putJsonArray("instances") {
                result.instances.forEachIndexed { index, instance ->
                    addJsonObject {
                        put("index", index + 1)
                        put("path", instance.path)
                        put("partNumber", instance.partNumber)
                    }
                }
            }
            putJsonArray("pairs") {
                for (pair in result.pairs) {
                    addJsonObject {
                        val relation = pair.relation
                        put("first", pair.first + 1)
                        put("second", pair.second + 1)
                        put("state", relation.state())
                        put("finding", pair.finding)
                        if (pair.contactDeclared) put("contactDeclared", true)
                        val volume = (relation as? PairRelation.Overlap)?.volumeMm3
                        put("volumeMm3", number(volume?.let { rounded(it) }))
                        val distance = (relation as? PairRelation.Separate)?.distanceMm
                        put("distanceMm", number(distance?.let { distanceText(pair, it, result.clearanceMm) }))
                        put("reason", (relation as? PairRelation.NotChecked)?.reason)
                    }
                }
            }
            put("boxSeparatedPairs", result.boxSeparatedPairs)
            put("boxSeparatedMinimumMm", number(full(result.boxSeparatedMinimumMm)))
            putJsonArray("uncheckedParts") {
                for (part in result.unchecked) {
                    add(
                        buildJsonObject {
                            put("label", part.label)
                            put("partNumber", part.partNumber)
                            put("reason", part.reason)
                        },
                    )
                }
            }
        }
    return asciiJson(document.toString()) + "\n"
}

private fun clean(text: String): String = printableReport(text, keepBreaks = false)

private fun InterferenceResult.label(index: Int): String {
    val instance = instances[index]
    return "#${index + 1} ${clean(instance.path)} (${clean(instance.partNumber)})"
}

/** An upper estimate of the characters of the report, computed without building it. */
internal fun estimatedReportLength(
    result: InterferenceResult,
    json: Boolean,
): Long {
    val labels = result.instances.map { (it.path.length + it.partNumber.length + LINE_OVERHEAD).toLong() }
    var length = labels.sum()
    length += result.unchecked.sumOf { (it.label.length + (it.partNumber?.length ?: 0) + LINE_OVERHEAD).toLong() }
    result.position?.let { position ->
        length += result.mechanismName.length + LINE_OVERHEAD
        length += position.values.keys.sumOf { (it.length + PAIR_OVERHEAD).toLong() }
    }
    // The JSON names an instance once, the text repeats its label on every pair.
    length +=
        result.pairs.sumOf {
            PAIR_OVERHEAD + (if (it.contactDeclared) DECLARED_OVERHEAD else 0) +
                if (json) 0L else labels[it.first] + labels[it.second]
        }
    return length
}

internal fun interferenceText(result: InterferenceResult): String {
    val lines = ArrayList<String>()
    lines +=
        "kstep interference: clearance ${full(result.clearanceMm)} mm, contact tolerance " +
        "${full(OcctKernel.CONTACT_TOLERANCE_MM)} mm (mean thickness)"
    result.position?.let {
        lines += "Position (mechanism '${clean(result.mechanismName)}'): ${positionValuesText(it)}"
    }
    lines += "Instances: ${result.instances.size}, pairs: ${result.pairs.size + result.boxSeparatedPairs}"
    result.instances.indices.forEach { lines += "  ${result.label(it)}" }
    lines += "Pairs checked exactly: ${result.pairs.size}"
    for (pair in result.pairs) {
        val relation = pair.relation
        val detail =
            when (relation) {
                is PairRelation.Overlap ->
                    relation.volumeMm3?.let { "volume ${rounded(it)} mm^3" } ?: "volume not determined"
                PairRelation.Contact -> "touching"
                is PairRelation.Separate -> "distance ${distanceText(pair, relation.distanceMm, result.clearanceMm)} mm"
                is PairRelation.NotChecked -> clean(relation.reason)
            }
        val mark = if (pair.finding) "FINDING " else ""
        val declared = if (pair.contactDeclared) " (contact declared)" else ""
        lines +=
            "  $mark${relation.state()}: ${result.label(pair.first)} <-> ${result.label(pair.second)}: $detail$declared"
    }
    lines +=
        "Pairs only compared by bounding box: ${result.boxSeparatedPairs}, each more than " +
        "${full(result.boxSeparatedMinimumMm)} mm apart"
    if (result.unchecked.isNotEmpty()) {
        lines += "Parts not checked:"
        for (part in result.unchecked) {
            val number = part.partNumber?.let { " (${clean(it)})" }.orEmpty()
            lines += "  ${clean(part.label)}$number: ${part.reason}"
        }
    }
    val open = "${result.unchecked.size} part(s) and ${result.notCheckedPairs} pair(s) not checked"
    lines +=
        when (result.verdict) {
            InterferenceVerdict.CLEAR -> "Result: no interference found"
            InterferenceVerdict.INCOMPLETE -> "Result: incomplete, $open"
            InterferenceVerdict.FINDINGS ->
                "Result: ${result.findings} finding(s)" + if (result.complete) "" else "; incomplete, $open"
        }
    lines += "Verdict: ${result.verdict.id}"
    return lines.joinToString("\n") + "\n"
}
