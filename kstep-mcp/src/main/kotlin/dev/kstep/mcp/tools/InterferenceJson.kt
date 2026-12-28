package dev.kstep.mcp.tools

import dev.kstep.geometry.OcctKernel
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.MathContext
import java.nio.file.Path

/*
 * The `interference-report/0` document of the worker is hostile input (ADR-0216): a script can steer what the worker
 * writes. Every object is rebuilt from known keys in the order of the command line output, one bad entry rejects the
 * whole document, and the verdict is computed again from the rebuilt entries. The walk is flat, never recursive.
 */

private const val SCHEMA = "interference-report/0"

private const val SIGNIFICANT_DIGITS = 6

private const val VERDICT_CLEAR = "clear"
private const val VERDICT_FINDINGS = "findings"
private const val VERDICT_INCOMPLETE = "incomplete"

private const val OVERLAP = "overlap"
private const val CONTACT = "contact"
private const val SEPARATE = "separate"
private const val NOT_CHECKED = "not_checked"

/** A rebuilt pair; [first] and [second] count from 1, the numbers are kept as written. */
internal class CleanInterferencePair(
    val first: Int,
    val second: Int,
    val state: String,
    val finding: Boolean,
    val volume: String?,
    val distance: String?,
    val reason: String?,
    /** The script declared this contact (ADR-0219). */
    val contactDeclared: Boolean = false,
)

internal class CleanInterference(
    /** `null` when a text is too long: the report is then left out. */
    val json: JsonObject?,
    val verdict: String,
    val complete: Boolean,
    val clearanceMm: JsonPrimitive,
    /** One per instance, `path (part number)`. */
    val labels: List<String>,
    val pairCount: Int,
    val pairs: List<CleanInterferencePair>,
    val unchecked: List<CleanUncheckedPart>,
) {
    val findingCount: Int get() = pairs.count { it.finding }
    val notCheckedPairCount: Int get() = pairs.count { it.state == NOT_CHECKED }
}

/** The rebuilt report, or `null` when [document] is not the documented form for [requestedClearanceMm]. */
internal fun cleanInterference(
    document: JsonObject,
    requestedClearanceMm: Double,
    hostRoots: List<Path>,
): CleanInterference? =
    try {
        InterferenceRebuild(requestedClearanceMm, hostRoots).document(document)
    } catch (_: BadDocument) {
        null
    }

private class InterferenceRebuild(
    private val clearanceMm: Double,
    hostRoots: List<Path>,
) {
    private val texts = WorkerTexts(hostRoots)

    fun document(o: JsonObject): CleanInterference {
        if (string(o["schema"]) != SCHEMA) bad()
        // ADR-0218: the tool never asks for a position, so a report of one does not belong to this call.
        if ("position" in o) bad()
        val verdict = string(o["verdict"])
        val complete = boolean(o["complete"])
        // The report belongs to this call only with the clearance that was asked for.
        val clearance = reportNumber(o["clearanceMm"])
        if (clearance.value != clearanceMm) bad()
        val tolerance = reportNumber(o["contactToleranceMm"])
        if (tolerance.value != OcctKernel.CONTACT_TOLERANCE_MM) bad()
        val instanceCount = int(o["instanceCount"], 1, MAX_INSTANCES.toLong()).toInt()
        val maxPairs = instanceCount.toLong() * (instanceCount - 1) / 2
        val pairCount = int(o["pairCount"], 0, maxPairs)
        val labels = ArrayList<String>()
        val instances = rebuildInstances(o, instanceCount, labels, texts)
        val pairs = ArrayList<CleanInterferencePair>()
        val rebuiltPairs = pairs(o, instanceCount, pairs)
        val boxSeparated = int(o["boxSeparatedPairs"], 0, maxPairs)
        val boxMinimum = reportNumber(o["boxSeparatedMinimumMm"])
        if (boxMinimum.value != maxOf(NEAR_DISTANCE_MM, clearanceMm)) bad()
        val unchecked = ArrayList<CleanUncheckedPart>()
        val rebuiltUnchecked = rebuildUncheckedParts(o, unchecked, texts)
        if (pairCount != pairs.size + boxSeparated) bad()
        // Without an unchecked part every pair of instances must appear, otherwise one was lost silently.
        if (unchecked.isEmpty() && pairCount != maxPairs) bad()

        // Computed again from the rebuilt entries; the sent values must agree.
        val findings = pairs.any { it.finding }
        val allChecked = unchecked.isEmpty() && pairs.none { it.state == NOT_CHECKED }
        val computed =
            when {
                findings -> VERDICT_FINDINGS
                !allChecked -> VERDICT_INCOMPLETE
                else -> VERDICT_CLEAR
            }
        if (verdict != computed || complete != allChecked) bad()

        val json =
            buildJsonObject {
                put("schema", SCHEMA)
                put("verdict", computed)
                put("complete", allChecked)
                put("clearanceMm", clearance.json)
                put("contactToleranceMm", tolerance.json)
                put("instanceCount", instanceCount)
                put("pairCount", pairCount)
                put("instances", instances)
                put("pairs", rebuiltPairs)
                put("boxSeparatedPairs", boxSeparated)
                put("boxSeparatedMinimumMm", boxMinimum.json)
                put("uncheckedParts", rebuiltUnchecked)
            }
        return CleanInterference(
            json.takeUnless { texts.tooLong },
            computed,
            allChecked,
            clearance.json,
            labels,
            pairCount.toInt(),
            pairs,
            unchecked,
        )
    }

    private fun pairs(
        o: JsonObject,
        instanceCount: Int,
        rebuilt: MutableList<CleanInterferencePair>,
    ) = buildJsonArray {
        val entries = array(o["pairs"])
        if (entries.size > MAX_PAIRS) bad()
        var previous = 0L
        for (element in entries) {
            val pair = obj(element)
            val first = int(pair["first"], 1, instanceCount.toLong()).toInt()
            val second = int(pair["second"], 1, instanceCount.toLong()).toInt()
            if (first >= second) bad()
            // Strictly ascending, so that no pair appears twice.
            val order = first.toLong() * (MAX_INSTANCES + 1) + second
            if (order <= previous) bad()
            previous = order
            add(pair(pair, first, second, rebuilt))
        }
    }

    private fun pair(
        o: JsonObject,
        first: Int,
        second: Int,
        rebuilt: MutableList<CleanInterferencePair>,
    ): JsonObject {
        val state = string(o["state"])
        val finding = boolean(o["finding"])
        // Only written when true (ADR-0219).
        val declared = o["contactDeclared"]?.let { boolean(it) } ?: false
        val volume = optionalReportNumber(o["volumeMm3"])
        val distance = optionalReportNumber(o["distanceMm"])
        val sentReason = o["reason"] ?: bad()
        var reason: String? = null
        when (state) {
            OVERLAP -> {
                if (!finding || distance != null || sentReason !is JsonNull) bad()
            }
            CONTACT -> {
                if (finding != (!declared && clearanceMm > 0.0)) bad()
                if (volume != null || distance != null || sentReason !is JsonNull) bad()
            }
            SEPARATE -> {
                if (volume != null || sentReason !is JsonNull) bad()
                val measured = distance?.value ?: bad()
                if (measured < OcctKernel.CONTACT_TOLERANCE_MM) bad()
                // The command line shows six digits, so a distance without a finding may be rounded just below a long
                // clearance value.
                val agrees =
                    when {
                        finding -> !declared && measured < clearanceMm
                        declared -> true
                        else -> measured >= roundedClearance()
                    }
                if (!agrees) bad()
            }
            NOT_CHECKED -> {
                if (finding || volume != null || distance != null) bad()
                val sent = string(sentReason)
                reason = if (sent in PAIR_REASONS) sent else UNKNOWN_REASON
            }
            else -> bad()
        }
        rebuilt +=
            CleanInterferencePair(first, second, state, finding, volume?.text, distance?.text, reason, declared)
        return buildJsonObject {
            put("first", first)
            put("second", second)
            put("state", state)
            put("finding", finding)
            if (declared) put("contactDeclared", true)
            put("volumeMm3", volume?.json ?: JsonNull)
            put("distanceMm", distance?.json ?: JsonNull)
            put("reason", reason)
        }
    }

    private fun roundedClearance(): Double = BigDecimal(clearanceMm).round(MathContext(SIGNIFICANT_DIGITS)).toDouble()
}
