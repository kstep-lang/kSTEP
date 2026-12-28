package dev.kstep.mcp.tools

import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.MotionRunRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.max

/*
 * The `motion-report/0` document of the worker is hostile input (ADR-0226): a script can steer what the worker writes.
 * Every object is rebuilt from known keys in the order of the command line output, one bad entry rejects the whole
 * document, and the verdict is computed again from the rebuilt entries. The walk is flat, never recursive.
 */

private const val SCHEMA = "motion-report/0"

// Copies of `TravelProof` and `KinematicsLimits` in kstep-shape, no dependency of this module; a test keeps them equal.
private const val MARGIN_MM = 1e-4
private const val MAX_SAMPLES_PER_PAIR = 4096
private const val MAX_JOINTS = 64
private const val MAX_HELD_JOINTS = 8 * MAX_JOINTS
private const val MAX_MECHANISM_CHARS = 200

// A position is rounded to nine digits, so it may lie a hair outside of the travel.
private const val POSITION_TOLERANCE = 1e-8

private const val VERDICT_CLEAR = "clear"
private const val VERDICT_FINDINGS = "findings"
private const val VERDICT_INCOMPLETE = "incomplete"
private const val VERDICT_UNPROVEN = "unproven"

private const val SEPARATE = "separate"
private const val CONTACT = "contact"
private const val OVERLAP = "overlap"
private const val UNPROVEN = "unproven"
private const val NOT_CHECKED = "not_checked"

private const val SLAB = "slab"
private val METHODS = setOf("constant", SLAB, "sampled")
private val UNITS = setOf("mm", "deg")
private val MOTION_REASONS: Set<String> = PAIR_REASONS + setOf("sample_budget", "touching", "too_close")

/** The travel of the report; [from] and [to] as written. */
internal class CleanTravel(
    val joint: String,
    val unit: String,
    val from: ReportNumber,
    val to: ReportNumber,
    val limitedJoints: List<String>,
    val heldJoints: List<String>,
)

/** A rebuilt pair; [first] and [second] count from 1, the numbers are kept as written. */
internal class CleanMotionPair(
    val first: Int,
    val second: Int,
    val state: String,
    val finding: Boolean,
    val contactDeclared: Boolean,
    val foundAt: String?,
    val unprovenFrom: String?,
    val unprovenTo: String?,
    val reason: String?,
)

internal class CleanMotion(
    /** `null` when a text is too long: the report is then left out. */
    val json: JsonObject?,
    val verdict: String,
    val complete: Boolean,
    val travel: CleanTravel,
    /** One per instance, `path (part number)`. */
    val labels: List<String>,
    val pairCount: Int,
    val pairs: List<CleanMotionPair>,
    val unchecked: List<CleanUncheckedPart>,
) {
    val findingCount: Int get() = pairs.count { it.finding }
    val unprovenPairCount: Int get() = pairs.count { it.state == UNPROVEN }
    val notCheckedPairCount: Int get() = pairs.count { it.state == NOT_CHECKED }
}

/** The rebuilt report, or `null` when [document] is not the documented form for [requestedJoint]. */
internal fun cleanMotion(
    document: JsonObject,
    requestedJoint: String?,
    hostRoots: List<Path>,
): CleanMotion? =
    try {
        MotionRebuild(requestedJoint, hostRoots).document(document)
    } catch (_: BadDocument) {
        null
    }

private class RebuiltTravel(
    val travel: CleanTravel,
    val json: JsonObject,
)

private class MotionRebuild(
    private val requestedJoint: String?,
    hostRoots: List<Path>,
) {
    private val texts = WorkerTexts(hostRoots)

    fun document(o: JsonObject): CleanMotion {
        if (string(o["schema"]) != SCHEMA) bad()
        val verdict = string(o["verdict"])
        val complete = boolean(o["complete"])
        val tolerance = reportNumber(o["contactToleranceMm"])
        if (tolerance.value != OcctKernel.CONTACT_TOLERANCE_MM) bad()
        val margin = reportNumber(o["marginMm"])
        if (margin.value != MARGIN_MM) bad()
        val travel = travel(obj(o["travel"]))
        val instanceCount = int(o["instanceCount"], 1, MAX_INSTANCES.toLong()).toInt()
        val maxPairs = instanceCount.toLong() * (instanceCount - 1) / 2
        val pairCount = int(o["pairCount"], 0, maxPairs)
        val labels = ArrayList<String>()
        val instances = rebuildInstances(o, instanceCount, labels, texts)
        val pairs = ArrayList<CleanMotionPair>()
        val rebuiltPairs = pairs(o, instanceCount, travel.travel, pairs)
        val boxSeparated = int(o["boxSeparatedPairs"], 0, maxPairs)
        val boxMinimum = reportNumber(o["boxSeparatedMinimumMm"])
        if (boxMinimum.value != NEAR_DISTANCE_MM) bad()
        val unchecked = ArrayList<CleanUncheckedPart>()
        val rebuiltUnchecked = rebuildUncheckedParts(o, unchecked, texts)
        if (pairCount != pairs.size + boxSeparated) bad()
        // Without an unchecked part every pair of instances must appear, otherwise one was lost silently.
        if (unchecked.isEmpty() && pairCount != maxPairs) bad()

        // Computed again from the rebuilt entries, in the order of the command line; the sent values must agree.
        val allChecked = unchecked.isEmpty() && pairs.none { it.state == NOT_CHECKED }
        val computed =
            when {
                pairs.any { it.finding } -> VERDICT_FINDINGS
                !allChecked -> VERDICT_INCOMPLETE
                pairs.any { it.state == UNPROVEN } || travel.travel.heldJoints.isNotEmpty() -> VERDICT_UNPROVEN
                else -> VERDICT_CLEAR
            }
        if (verdict != computed || complete != allChecked) bad()

        val json =
            buildJsonObject {
                put("schema", SCHEMA)
                put("verdict", computed)
                put("complete", allChecked)
                put("contactToleranceMm", tolerance.json)
                put("marginMm", margin.json)
                put("travel", travel.json)
                put("instanceCount", instanceCount)
                put("pairCount", pairCount)
                put("instances", instances)
                put("pairs", rebuiltPairs)
                put("boxSeparatedPairs", boxSeparated)
                put("boxSeparatedMinimumMm", boxMinimum.json)
                put("uncheckedParts", rebuiltUnchecked)
            }
        return CleanMotion(
            json.takeUnless { texts.tooLong },
            computed,
            allChecked,
            travel.travel,
            labels,
            pairCount.toInt(),
            pairs,
            unchecked,
        )
    }

    private fun travel(o: JsonObject): RebuiltTravel {
        val mechanism = requiredText(texts, o, "mechanism", MAX_MECHANISM_CHARS)
        val joint = jointId(o["joint"])
        if (requestedJoint != null && joint != requestedJoint) bad()
        val unit = unit(o["unit"])
        val from = reportNumber(o["from"], signed = true)
        val to = reportNumber(o["to"], signed = true)
        if (!(from.value < to.value && from.value <= 0.0 && 0.0 <= to.value)) bad()
        val ids = LinkedHashSet<String>()
        var named = false
        val entries = array(o["joints"])
        if (entries.isEmpty() || entries.size > MAX_JOINTS) bad()
        val joints =
            buildJsonArray {
                for (element in entries) {
                    val entry = obj(element)
                    val id = jointId(entry["id"])
                    if (!ids.add(id)) bad()
                    val entryUnit = unit(entry["unit"])
                    // A coupled joint may run backwards: its from may be larger than its to.
                    val entryFrom = reportNumber(entry["from"], signed = true)
                    val entryTo = reportNumber(entry["to"], signed = true)
                    if (id == joint) {
                        if (entryUnit != unit || entryFrom.value != from.value || entryTo.value != to.value) bad()
                        named = true
                    }
                    addJsonObject {
                        put("id", id)
                        put("unit", entryUnit)
                        put("from", entryFrom.json)
                        put("to", entryTo.json)
                    }
                }
            }
        if (!named) bad()
        val limited = idList(o["limitedJoints"], MAX_JOINTS)
        if (!ids.containsAll(limited)) bad()
        val held = idList(o["heldJoints"], MAX_HELD_JOINTS)
        if (held.any { it in ids }) bad()
        // Without a chosen joint there is only one freedom, else the worker had to report KSTEP-T-002.
        if (requestedJoint == null && held.isNotEmpty()) bad()
        return RebuiltTravel(
            CleanTravel(joint, unit, from, to, limited, held),
            buildJsonObject {
                put("mechanism", mechanism)
                put("joint", joint)
                put("unit", unit)
                put("from", from.json)
                put("to", to.json)
                put("joints", joints)
                put("limitedJoints", JsonArray(limited.map { JsonPrimitive(it) }))
                put("heldJoints", JsonArray(held.map { JsonPrimitive(it) }))
            },
        )
    }

    private fun jointId(element: JsonElement?): String =
        string(element).also { if (!MotionRunRequest.isJointId(it)) bad() }

    private fun unit(element: JsonElement?): String = string(element).also { if (it !in UNITS) bad() }

    private fun idList(
        element: JsonElement?,
        max: Int,
    ): List<String> {
        val entries = array(element)
        if (entries.size > max) bad()
        val ids = LinkedHashSet<String>()
        for (entry in entries) if (!ids.add(jointId(entry))) bad()
        return ids.toList()
    }

    private fun pairs(
        o: JsonObject,
        instanceCount: Int,
        travel: CleanTravel,
        rebuilt: MutableList<CleanMotionPair>,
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
            add(pair(pair, first, second, travel, rebuilt))
        }
    }

    private fun pair(
        o: JsonObject,
        first: Int,
        second: Int,
        travel: CleanTravel,
        rebuilt: MutableList<CleanMotionPair>,
    ): JsonObject {
        val columns = Columns(o, travel)
        columns.check()
        rebuilt +=
            CleanMotionPair(
                first,
                second,
                columns.state,
                columns.finding,
                columns.declared,
                columns.foundAt?.text,
                columns.unprovenFrom?.text,
                columns.unprovenTo?.text,
                columns.reason,
            )
        return buildJsonObject {
            put("first", first)
            put("second", second)
            put("state", columns.state)
            put("finding", columns.finding)
            put("contactDeclared", columns.declared)
            put("method", columns.method)
            put("distanceLowerBoundMm", columns.lowerBound?.json ?: JsonNull)
            put("smallestSampledMm", columns.smallest?.json ?: JsonNull)
            put("foundAt", columns.foundAt?.json ?: JsonNull)
            put("clearBefore", columns.clearBefore?.json ?: JsonNull)
            put("unprovenFrom", columns.unprovenFrom?.json ?: JsonNull)
            put("unprovenTo", columns.unprovenTo?.json ?: JsonNull)
            put("reason", columns.reason)
            put("samples", columns.samples)
        }
    }

    /** The columns of one pair; all must be there, also as `null`. */
    private class Columns(
        o: JsonObject,
        private val travel: CleanTravel,
    ) {
        val state = string(o["state"])
        val finding = boolean(o["finding"])
        val declared = boolean(o["contactDeclared"])
        val method: String? = optionalString(o["method"])?.also { if (it !in METHODS) bad() }
        val lowerBound = optionalReportNumber(o["distanceLowerBoundMm"])
        val smallest = optionalReportNumber(o["smallestSampledMm"])
        val foundAt = position(o["foundAt"])
        val clearBefore = position(o["clearBefore"])
        val unprovenFrom = position(o["unprovenFrom"])
        val unprovenTo = position(o["unprovenTo"])
        private val sentReason = optionalString(o["reason"])
        val reason: String? = sentReason?.let { if (it in MOTION_REASONS) it else UNKNOWN_REASON }
        val samples = int(o["samples"], 0, MAX_SAMPLES_PER_PAIR.toLong())

        private fun optionalString(element: JsonElement?): String? {
            if (element == null) bad()
            return if (element is JsonNull) null else string(element)
        }

        private fun position(element: JsonElement?): ReportNumber? {
            val number = optionalReportNumber(element, signed = true) ?: return null
            val slack = POSITION_TOLERANCE * max(1.0, max(abs(travel.from.value), abs(travel.to.value)))
            if (number.value < travel.from.value - slack || number.value > travel.to.value + slack) bad()
            return number
        }

        fun check() {
            // A position before the finding only goes with the finding.
            if (clearBefore != null && (foundAt == null || clearBefore.value > foundAt.value)) bad()
            val distances = lowerBound != null || smallest != null
            val gap = unprovenFrom != null || unprovenTo != null
            val ok =
                when (state) {
                    SEPARATE ->
                        !finding &&
                            method != null &&
                            lowerBound != null &&
                            lowerBound.value >= MARGIN_MM &&
                            foundAt == null &&
                            !gap &&
                            sentReason == null
                    CONTACT ->
                        finding == !declared &&
                            method != null &&
                            (foundAt != null) == finding &&
                            (method != SLAB || declared) &&
                            !distances &&
                            !gap &&
                            sentReason == null
                    OVERLAP ->
                        finding && foundAt != null && method == null && !distances && !gap && sentReason == null
                    UNPROVEN ->
                        !finding &&
                            method == null &&
                            lowerBound == null &&
                            foundAt == null &&
                            unprovenFrom != null &&
                            unprovenTo != null &&
                            unprovenFrom.value <= unprovenTo.value &&
                            sentReason != null
                    NOT_CHECKED ->
                        !finding && method == null && !distances && foundAt == null && !gap && sentReason != null
                    else -> false
                }
            if (!ok) bad()
        }
    }
}
