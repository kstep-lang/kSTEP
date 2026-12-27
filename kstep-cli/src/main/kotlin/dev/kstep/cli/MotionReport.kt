package dev.kstep.cli

import dev.kstep.geometry.OcctKernel
import dev.kstep.shape.UncheckedPart
import dev.kstep.shape.kinematics.Travel
import dev.kstep.shape.kinematics.TravelPair
import dev.kstep.shape.kinematics.TravelProof
import dev.kstep.shape.kinematics.TravelRelation
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

// The report of `kstep motion` (ADR-0219): motion-report/0 and its text form. No time stamp and no script path, so two
// runs of the same script give the same bytes. A bound is rounded towards the side that claims less.

internal const val MOTION_SCHEMA = "motion-report/0"
private const val DISTANCE_DIGITS = 6
private const val POSITION_DIGITS = 9
private const val PAIR_OVERHEAD = 420
private const val LINE_OVERHEAD = 64

internal class ReportJoint(
    val id: String,
    val unit: String,
    val from: Double,
    val to: Double,
)

internal class ReportTravel(
    val mechanism: String,
    val joint: String,
    val unit: String,
    val from: Double,
    val to: Double,
    val joints: List<ReportJoint>,
    val limitedJoints: List<String>,
    val heldJoints: List<String>,
)

internal fun travelInfo(
    travel: Travel,
    mechanismName: String,
): ReportTravel =
    ReportTravel(
        mechanismName,
        travel.joint.id,
        travel.joint.kind.unit,
        travel.from,
        travel.to,
        travel.joints.map { ReportJoint(it.joint.id, it.joint.kind.unit, it.from, it.to) },
        travel.limitedJoints.map { it.id },
        travel.heldJoints.map { it.id },
    )

/** One pair over the travel; [first] and [second] are positions in the instance list (0-based). */
internal class MotionPair(
    val first: Int,
    val second: Int,
    val relation: TravelRelation,
    val contactDeclared: Boolean,
    val finding: Boolean,
    val samples: Int,
)

internal fun reportPair(
    pair: TravelPair,
    first: Int,
    second: Int,
): MotionPair = MotionPair(first, second, pair.relation, pair.contactDeclared, pair.finding, pair.samples)

/** Everything a motion report says. */
internal class MotionResult(
    val travel: ReportTravel,
    val instances: List<ReportInstance>,
    val pairs: List<MotionPair>,
    val boxSeparatedPairs: Int,
    val boxSeparatedMinimumMm: Double,
    val unchecked: List<UncheckedPart>,
) {
    val findings: Int = pairs.count { it.finding }
    val unprovenPairs: Int = pairs.count { it.relation is TravelRelation.Unproven }
    val notCheckedPairs: Int = pairs.count { it.relation is TravelRelation.NotChecked }
    val complete: Boolean = unchecked.isEmpty() && notCheckedPairs == 0
    val verdict: MotionVerdict =
        when {
            findings > 0 -> MotionVerdict.FINDINGS
            !complete -> MotionVerdict.INCOMPLETE
            unprovenPairs > 0 || travel.heldJoints.isNotEmpty() -> MotionVerdict.UNPROVEN
            else -> MotionVerdict.CLEAR
        }
}

/** What the columns of one pair say, already rounded. */
private class PairText(
    val state: String,
    val method: String? = null,
    val lowerBound: String? = null,
    val smallest: String? = null,
    val foundAt: String? = null,
    val clearBefore: String? = null,
    val unprovenFrom: String? = null,
    val unprovenTo: String? = null,
    val reason: String? = null,
)

private fun short(
    value: Double,
    digits: Int,
    mode: RoundingMode,
): String = plain(BigDecimal(value).round(MathContext(digits, mode)))

private fun down(
    value: Double?,
    digits: Int = POSITION_DIGITS,
): String? = value?.let { short(it, digits, RoundingMode.FLOOR) }

// A position rounded up, but never beyond [end] of the travel: the report proposes it as a `--at` value.
private fun up(
    value: Double?,
    end: Double,
): String? =
    value?.let {
        val rounded = short(it, POSITION_DIGITS, RoundingMode.CEILING)
        if (rounded.toDouble() > end) full(end) else rounded
    }

private fun nearest(value: Double?): String? = value?.let { short(it, DISTANCE_DIGITS, RoundingMode.HALF_UP) }

private fun text(
    relation: TravelRelation,
    end: Double,
): PairText =
    when (relation) {
        is TravelRelation.Separate ->
            PairText(
                "separate",
                method = relation.method.id,
                lowerBound = down(relation.lowerBoundMm, DISTANCE_DIGITS),
                smallest = nearest(relation.smallestSampledMm),
            )
        is TravelRelation.Contact ->
            PairText(
                "contact",
                method = relation.method?.id,
                foundAt = up(relation.foundAt, end),
                clearBefore = down(relation.clearBefore),
            )
        is TravelRelation.Overlap ->
            PairText("overlap", foundAt = up(relation.foundAt, end), clearBefore = down(relation.clearBefore))
        is TravelRelation.Unproven ->
            PairText(
                "unproven",
                smallest = nearest(relation.smallestSampledMm),
                unprovenFrom = down(relation.from),
                unprovenTo = up(relation.to, end),
                reason = relation.reason,
            )
        is TravelRelation.NotChecked -> PairText("not_checked", reason = relation.reason)
    }

internal fun motionJson(result: MotionResult): String {
    fun optional(value: String?): JsonElement = number(value)
    val travel = result.travel
    val document =
        buildJsonObject {
            put("schema", MOTION_SCHEMA)
            put("verdict", result.verdict.id)
            put("complete", result.complete)
            put("contactToleranceMm", number(full(OcctKernel.CONTACT_TOLERANCE_MM)))
            put("marginMm", number(full(TravelProof.MARGIN_MM)))
            putJsonObject("travel") {
                put("mechanism", travel.mechanism)
                put("joint", travel.joint)
                put("unit", travel.unit)
                put("from", number(full(travel.from)))
                put("to", number(full(travel.to)))
                putJsonArray("joints") {
                    for (joint in travel.joints) {
                        addJsonObject {
                            put("id", joint.id)
                            put("unit", joint.unit)
                            put("from", number(full(joint.from)))
                            put("to", number(full(joint.to)))
                        }
                    }
                }
                putJsonArray("limitedJoints") { travel.limitedJoints.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("heldJoints") { travel.heldJoints.forEach { add(JsonPrimitive(it)) } }
            }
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
                    val columns = text(pair.relation, travel.to)
                    addJsonObject {
                        put("first", pair.first + 1)
                        put("second", pair.second + 1)
                        put("state", columns.state)
                        put("finding", pair.finding)
                        put("contactDeclared", pair.contactDeclared)
                        put("method", columns.method)
                        put("distanceLowerBoundMm", optional(columns.lowerBound))
                        put("smallestSampledMm", optional(columns.smallest))
                        put("foundAt", optional(columns.foundAt))
                        put("clearBefore", optional(columns.clearBefore))
                        put("unprovenFrom", optional(columns.unprovenFrom))
                        put("unprovenTo", optional(columns.unprovenTo))
                        put("reason", columns.reason)
                        put("samples", pair.samples)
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

private fun clean(value: String): String = printableReport(value, keepBreaks = false)

private fun MotionResult.label(index: Int): String {
    val instance = instances[index]
    return "#${index + 1} ${clean(instance.path)} (${clean(instance.partNumber)})"
}

/** An upper estimate of the characters of the report, computed without building it. */
internal fun estimatedMotionReportLength(
    result: MotionResult,
    json: Boolean,
): Long {
    val labels = result.instances.map { (it.path.length + it.partNumber.length + LINE_OVERHEAD).toLong() }
    var length = labels.sum()
    length += result.unchecked.sumOf { (it.label.length + (it.partNumber?.length ?: 0) + LINE_OVERHEAD).toLong() }
    val travel = result.travel
    length += travel.mechanism.length + LINE_OVERHEAD
    length += travel.joints.sumOf { (it.id.length + PAIR_OVERHEAD).toLong() }
    // A held joint is named twice: in the NOT CHECKED line and in the result line.
    length +=
        (travel.limitedJoints + travel.heldJoints + travel.heldJoints).sumOf {
            (it.length + LINE_OVERHEAD).toLong()
        }
    length += result.pairs.sumOf { PAIR_OVERHEAD + if (json) 0L else labels[it.first] + labels[it.second] }
    return length
}

private fun MotionResult.detail(
    pair: MotionPair,
    columns: PairText,
): String {
    val joint = travel.joint
    return when (pair.relation) {
        is TravelRelation.Separate ->
            "at least ${columns.lowerBound} mm apart over the whole travel (${columns.method}, " +
                "${pair.samples} position(s))"
        is TravelRelation.Contact, is TravelRelation.Overlap ->
            if (columns.foundAt == null) {
                if (columns.method ==
                    "slab"
                ) {
                    "touching at most, never penetrating (slab)"
                } else {
                    "touching (${columns.method})"
                }
            } else {
                "first found at $joint=${columns.foundAt}, " +
                    (columns.clearBefore?.let { "clear before $joint=$it" } ?: "earlier collision not excluded")
            }
        is TravelRelation.Unproven ->
            "${clean(columns.reason.orEmpty())} between $joint=${columns.unprovenFrom} and " +
                "$joint=${columns.unprovenTo}"
        is TravelRelation.NotChecked -> clean(columns.reason.orEmpty())
    }
}

internal fun motionText(result: MotionResult): String {
    val travel = result.travel
    val lines = ArrayList<String>()
    lines +=
        "kstep motion: travel of joint '${travel.joint}' from ${full(travel.from)} to ${full(travel.to)} " +
        "${travel.unit} (mechanism '${clean(travel.mechanism)}'), contact tolerance " +
        "${full(OcctKernel.CONTACT_TOLERANCE_MM)} mm, margin ${full(TravelProof.MARGIN_MM)} mm"
    lines +=
        "Joints moving: " +
        travel.joints.joinToString(", ") { "${it.id} ${full(it.from)} to ${full(it.to)} ${it.unit}" }
    if (travel.heldJoints.isNotEmpty()) {
        lines += "NOT CHECKED: travel of ${travel.heldJoints.joinToString(", ")}, held at 0"
    }
    if (travel.limitedJoints.isNotEmpty()) {
        lines += "Declared range not travelled completely: ${travel.limitedJoints.joinToString(", ")}"
    }
    lines += "Instances: ${result.instances.size}, pairs: ${result.pairs.size + result.boxSeparatedPairs}"
    result.instances.indices.forEach { lines += "  ${result.label(it)}" }
    lines += "Pairs checked over the travel: ${result.pairs.size}"
    for (pair in result.pairs) {
        val columns = text(pair.relation, travel.to)
        val mark = if (pair.finding) "FINDING " else ""
        val declared = if (pair.contactDeclared) " (contact declared)" else ""
        lines +=
            "  $mark${columns.state}: ${result.label(pair.first)} <-> ${result.label(pair.second)}: " +
            "${result.detail(pair, columns)}$declared"
        if (pair.finding) {
            lines += "    check with: kstep interference <script> --at ${travel.joint}=${columns.foundAt}"
        }
    }
    lines +=
        "Pairs only compared by bounding box: ${result.boxSeparatedPairs}, each more than " +
        "${full(result.boxSeparatedMinimumMm)} mm apart over the whole travel"
    if (result.unchecked.isNotEmpty()) {
        lines += "Parts not checked:"
        for (part in result.unchecked) {
            val number = part.partNumber?.let { " (${clean(it)})" }.orEmpty()
            lines += "  ${clean(part.label)}$number: ${part.reason}"
        }
    }
    val counts =
        "${result.findings} finding(s), ${result.unprovenPairs} pair(s) not proven, " +
            "${result.notCheckedPairs} pair(s) and ${result.unchecked.size} part(s) not checked"
    val held =
        if (travel.heldJoints.isEmpty()) "" else ", travel of ${travel.heldJoints.joinToString(", ")} not checked"
    lines +=
        when (result.verdict) {
            MotionVerdict.CLEAR -> "Result: no collision over the whole travel"
            else -> "Result: $counts$held"
        }
    lines += "Verdict: ${result.verdict.id}"
    return lines.joinToString("\n") + "\n"
}
