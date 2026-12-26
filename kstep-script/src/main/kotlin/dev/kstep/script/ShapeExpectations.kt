package dev.kstep.script

import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.rules.report.RuleResult
import kotlin.math.sqrt

/** What was measured or asked for in one expectation (ADR-0188). Values are never estimated: absent means `null` or [Unavailable]. */
sealed interface ExpectationValue {
    data class Scalar(
        val value: Double?,
    ) : ExpectationValue

    data class Range(
        val min: Double,
        val max: Double,
    ) : ExpectationValue

    data class Box(
        val box: BoundingBox?,
        val tolerance: Double? = null,
    ) : ExpectationValue

    data class Point(
        val x: Double,
        val y: Double,
        val z: Double,
        val tolerance: Double?,
    ) : ExpectationValue

    data class Flag(
        val value: Boolean?,
    ) : ExpectationValue

    data class Unavailable(
        val reason: String,
    ) : ExpectationValue

    /** The numbers are not shown: one of them is a number of a values file (ADR-0205). */
    data object Withheld : ExpectationValue
}

/** One failed check (ADR-0188). [check] is `volume_between`, `area_between`, `bbox_within`, `centroid_near` or `valid`. */
data class ExpectationFailure(
    val label: String,
    val line: Int?,
    val check: String,
    val actual: ExpectationValue,
    val expected: ExpectationValue,
)

/**
 * Thrown by [KStepModelBuilder.build] when at least one `expectShape { }` check failed (`KSTEP-S-020`). All blocks of the
 * script are evaluated first, so one run reports everything that is wrong.
 */
class ExpectationFailedException(
    val failures: List<ExpectationFailure>,
    val checked: Int,
    val truncated: Boolean = false,
    sourceName: String? = null,
    /** All rule results collected until the script failed (ADR-0197). */
    val ruleResults: List<RuleResult> = emptyList(),
) : RuntimeException(describe(failures, checked, truncated, sourceName))

/** One declared check of an `expectShape { }` block (ADR-0188). */
sealed interface ExpectationCheck {
    data class VolumeBetween(
        val min: Double,
        val max: Double,
    ) : ExpectationCheck

    data class AreaBetween(
        val min: Double,
        val max: Double,
    ) : ExpectationCheck

    data class BoundingBoxWithin(
        val box: BoundingBox,
        val tolerance: Double,
    ) : ExpectationCheck

    data class CentroidNear(
        val x: Double,
        val y: Double,
        val z: Double,
        val tolerance: Double,
    ) : ExpectationCheck

    data object Valid : ExpectationCheck
}

/** Receiver of `expectShape(shape) { ... }`: declares what a measured shape must satisfy. Units are mm, mm2 and mm3. */
class ShapeExpectationsBuilder internal constructor() {
    internal val checks = mutableListOf<ExpectationCheck>()

    /** The volume is within `[min, max]` (mm3, bounds inclusive). */
    fun volumeBetween(
        min: Double,
        max: Double,
    ) {
        requireRange("volumeBetween", min, max)
        checks += ExpectationCheck.VolumeBetween(min, max)
    }

    /** The surface area is within `[min, max]` (mm2, bounds inclusive). */
    fun areaBetween(
        min: Double,
        max: Double,
    ) {
        requireRange("areaBetween", min, max)
        checks += ExpectationCheck.AreaBetween(min, max)
    }

    /** The bounding box lies inside the given box, widened by [tolerance] on every side. */
    fun boundingBoxWithin(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        tolerance: Double = DEFAULT_TOLERANCE,
    ) = boundingBoxWithin(BoundingBox(minX, minY, minZ, maxX, maxY, maxZ), tolerance)

    fun boundingBoxWithin(
        box: BoundingBox,
        tolerance: Double = DEFAULT_TOLERANCE,
    ) {
        val values = listOf(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)
        require(values.all { it.isFinite() }) { "boundingBoxWithin: all coordinates must be finite" }
        require(box.minX <= box.maxX && box.minY <= box.maxY && box.minZ <= box.maxZ) {
            "boundingBoxWithin: every min must be <= its max"
        }
        requireTolerance("boundingBoxWithin", tolerance)
        checks += ExpectationCheck.BoundingBoxWithin(box, tolerance)
    }

    /** The centroid is at most [tolerance] mm away from the point. */
    fun centroidNear(
        x: Double,
        y: Double,
        z: Double,
        tolerance: Double,
    ) {
        require(x.isFinite() && y.isFinite() && z.isFinite()) { "centroidNear: coordinates must be finite" }
        requireTolerance("centroidNear", tolerance)
        checks += ExpectationCheck.CentroidNear(x, y, z, tolerance)
    }

    /** The shape is valid according to the OCCT shape checker. */
    fun valid() {
        checks += ExpectationCheck.Valid
    }

    private fun requireRange(
        name: String,
        min: Double,
        max: Double,
    ) {
        require(min.isFinite() && max.isFinite()) { "$name: min and max must be finite" }
        require(min <= max) { "$name: min ($min) must be <= max ($max)" }
    }

    private fun requireTolerance(
        name: String,
        tolerance: Double,
    ) {
        require(tolerance.isFinite() && tolerance >= 0.0) { "$name: tolerance must be finite and >= 0" }
    }

    companion object {
        const val DEFAULT_TOLERANCE: Double = 1e-6
    }
}

/** Limits of one script (ADR-0188). */
internal object ExpectationLimits {
    const val MAX_CHECKS = 256
    const val MAX_FAILURES = 32
    const val MAX_MESSAGE_PARTS = 5
}

/** Evaluates expectations; a plain object so the DSL name list of the desktop does not see it as a script function. */
object ShapeExpectationEvaluator {
    /** Pure and testable without OCCT: evaluates [checks] against [measurement], or fails every check with [unavailableReason]. */
    fun evaluate(
        label: String,
        line: Int?,
        measurement: ShapeMeasurement?,
        unavailableReason: String?,
        checks: List<ExpectationCheck>,
    ): List<ExpectationFailure> =
        checks.mapNotNull { check ->
            val (name, expected) = describeCheck(check)
            if (measurement == null) {
                return@mapNotNull ExpectationFailure(
                    label,
                    line,
                    name,
                    ExpectationValue.Unavailable(unavailableReason ?: "shape could not be measured"),
                    expected,
                )
            }
            when (check) {
                is ExpectationCheck.VolumeBetween ->
                    failIf(!(measurement.volume.isFinite() && measurement.volume in check.min..check.max)) {
                        ExpectationFailure(
                            label,
                            line,
                            name,
                            ExpectationValue.Scalar(measurement.volume.finiteOrNull()),
                            expected,
                        )
                    }
                is ExpectationCheck.AreaBetween ->
                    failIf(!(measurement.area.isFinite() && measurement.area in check.min..check.max)) {
                        ExpectationFailure(
                            label,
                            line,
                            name,
                            ExpectationValue.Scalar(measurement.area.finiteOrNull()),
                            expected,
                        )
                    }
                is ExpectationCheck.BoundingBoxWithin -> {
                    val actual = measurement.boundingBox
                    val t = check.tolerance
                    val ok =
                        actual != null &&
                            actual.minX >= check.box.minX - t &&
                            actual.minY >= check.box.minY - t &&
                            actual.minZ >= check.box.minZ - t &&
                            actual.maxX <= check.box.maxX + t &&
                            actual.maxY <= check.box.maxY + t &&
                            actual.maxZ <= check.box.maxZ + t
                    failIf(!ok) { ExpectationFailure(label, line, name, ExpectationValue.Box(actual), expected) }
                }
                is ExpectationCheck.CentroidNear -> {
                    val c = measurement.centroid
                    val ok =
                        c != null &&
                            sqrt(sq(c.x - check.x) + sq(c.y - check.y) + sq(c.z - check.z)) <= check.tolerance
                    val actual: ExpectationValue =
                        if (c == null) {
                            ExpectationValue.Unavailable("the shape has no centroid")
                        } else {
                            ExpectationValue.Point(c.x, c.y, c.z, null)
                        }
                    failIf(!ok) { ExpectationFailure(label, line, name, actual, expected) }
                }
                ExpectationCheck.Valid ->
                    failIf(
                        !measurement.valid,
                    ) { ExpectationFailure(label, line, name, ExpectationValue.Flag(measurement.valid), expected) }
            }
        }
}

private fun sq(v: Double) = v * v

private fun Double.finiteOrNull(): Double? = takeIf { it.isFinite() }

private inline fun failIf(
    condition: Boolean,
    build: () -> ExpectationFailure,
): ExpectationFailure? = if (condition) build() else null

private fun describeCheck(check: ExpectationCheck): Pair<String, ExpectationValue> =
    when (check) {
        is ExpectationCheck.VolumeBetween -> "volume_between" to ExpectationValue.Range(check.min, check.max)
        is ExpectationCheck.AreaBetween -> "area_between" to ExpectationValue.Range(check.min, check.max)
        is ExpectationCheck.BoundingBoxWithin -> "bbox_within" to ExpectationValue.Box(check.box, check.tolerance)
        is ExpectationCheck.CentroidNear ->
            "centroid_near" to ExpectationValue.Point(check.x, check.y, check.z, check.tolerance)
        ExpectationCheck.Valid -> "valid" to ExpectationValue.Flag(true)
    }

private fun describe(
    failures: List<ExpectationFailure>,
    checked: Int,
    truncated: Boolean,
    sourceName: String?,
): String {
    val parts =
        failures.take(ExpectationLimits.MAX_MESSAGE_PARTS).joinToString("; ") { f ->
            val where =
                when {
                    f.line == null -> ""
                    sourceName != null -> " ($sourceName:${f.line})"
                    else -> " (line ${f.line})"
                }
            val name = sanitizeLabel(f.label)
            "${f.check} of '$name'$where is ${render(f.actual)}, expected ${render(f.expected)}"
        }
    val more = if (failures.size > ExpectationLimits.MAX_MESSAGE_PARTS || truncated) "; ..." else ""
    return "${failures.size}${if (truncated) "+" else ""} of $checked expectation(s) failed: $parts$more"
}

private fun sanitizeLabel(text: String): String = text.filter { !it.isISOControl() }.take(MAX_LABEL_CHARS)

private const val MAX_LABEL_CHARS = 200

private fun render(value: ExpectationValue): String =
    when (value) {
        is ExpectationValue.Scalar -> value.value?.toString() ?: "not available"
        is ExpectationValue.Range -> "${value.min}..${value.max}"
        is ExpectationValue.Box ->
            value.box?.let { "[${it.minX}, ${it.minY}, ${it.minZ}]..[${it.maxX}, ${it.maxY}, ${it.maxZ}]" }
                ?: "no bounding box"
        is ExpectationValue.Point -> "(${value.x}, ${value.y}, ${value.z})"
        is ExpectationValue.Flag -> value.value?.toString() ?: "not available"
        is ExpectationValue.Unavailable -> "not available (${value.reason.filter { !it.isISOControl() }.take(
            MAX_LABEL_CHARS,
        )})"
        ExpectationValue.Withheld -> "(withheld)"
    }
