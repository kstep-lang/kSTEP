package dev.kstep.script

import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.ReportLimits
import dev.kstep.rules.report.RequirementRef
import dev.kstep.rules.report.RequirementText
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject

/** Error codes of `requirement(...)` (ADR-0197), `waive(...)` and `attest(...)` (ADR-0200). */
object KStepRequirementCodes {
    /** A requirement id, or a rule in `waive` or in `attest`, is used twice in one script. */
    const val DUPLICATE_ID = "KSTEP-Q-001"

    /**
     * An unacceptable id, text, source, reason, limit value, rule, name, day or hash, or a requirement declared inside a
     * requirement block.
     */
    const val INVALID = "KSTEP-Q-002"

    /** More than 256 requirements, waivers or attestations per script, or 16 conditions per requirement. */
    const val LIMIT = "KSTEP-Q-003"

    /** The evidence file of `attest(...)` does not have the stated SHA-256. */
    const val EVIDENCE_MISMATCH = "KSTEP-Q-004"
}

/**
 * A structured failure of a `requirement(...)`, `waive(...)` or `attest(...)` declaration; [code] is one of
 * [KStepRequirementCodes].
 */
class RequirementException(
    val code: String,
    message: String,
) : RuntimeException(message)

/** A measured quantity a requirement can limit: volume in mm3, area in mm2, mass in kg. */
enum class RequirementValue {
    VOLUME,
    AREA,
    MASS,
}

/** What `volume()`, `area()` and `mass()` return; only the comparisons of [RequirementScope] use it. */
class RequirementQuantity internal constructor(
    internal val value: RequirementValue,
)

/** One condition of a requirement (ADR-0197). */
sealed interface RequirementCondition {
    /** [value] must be at least [min] and at most [max]; `null` means no bound on that side. */
    data class Limit(
        val value: RequirementValue,
        val min: Double?,
        val max: Double?,
    ) : RequirementCondition

    /** A bounding box, centroid or validity check, as in `expectShape { }`. */
    data class Shape(
        val check: ExpectationCheck,
    ) : RequirementCondition

    /** Not measurable: always `not_checked` with [reason]. */
    data class Manual(
        val reason: String,
    ) : RequirementCondition

    /**
     * A value of a table was not delivered (ADR-0206): always `not_checked`. Unlike [Manual] no attestation can act on
     * it.
     */
    data class MissingValue(
        val reason: String,
    ) : RequirementCondition

    /**
     * A fit of a hole and a shaft (ADR-0214). Created only by `fit(...)`. Deliberately not a data class: its `toString`
     * never shows a number.
     */
    class Fit internal constructor(
        internal val required: FitKind,
        internal val hole: String,
        internal val shaft: String,
        internal val clearance: FitClearance,
        /** A value of a values file was delivered before `fit(...)`: no number of this fit is shown. */
        internal val withheld: Boolean,
    ) : RequirementCondition {
        override fun toString(): String = "Fit(required=$required)"
    }
}

/** Receiver of a `requirement(...)` block: declares what must hold. Experimental until 1.0. */
@KStepDsl
class RequirementScope internal constructor(
    private val id: String,
    private val valuesDelivered: () -> Boolean,
) {
    internal val conditions = mutableListOf<RequirementCondition>()

    /** The volume in mm3. */
    fun volume(): RequirementQuantity = RequirementQuantity(RequirementValue.VOLUME)

    /** The surface area in mm2. */
    fun area(): RequirementQuantity = RequirementQuantity(RequirementValue.AREA)

    /**
     * The mass in kg; only known inside `part { }` with a material, for a requirement without `shape =`. A requirement
     * with `shape =` belongs to the outer builder and never has a mass.
     */
    fun mass(): RequirementQuantity = RequirementQuantity(RequirementValue.MASS)

    infix fun RequirementQuantity.lessOrEqual(limit: Double) = addLimit(value, null, limit)

    infix fun RequirementQuantity.greaterOrEqual(limit: Double) = addLimit(value, limit, null)

    infix fun RequirementQuantity.between(range: ClosedFloatingPointRange<Double>) =
        addLimit(value, range.start, range.endInclusive)

    /** The bounding box lies inside the given box, widened by [tolerance] on every side. */
    fun boundingBoxWithin(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        tolerance: Double = ShapeExpectationsBuilder.DEFAULT_TOLERANCE,
    ) = addShape { boundingBoxWithin(minX, minY, minZ, maxX, maxY, maxZ, tolerance) }

    /** The centroid is at most [tolerance] mm away from the point. */
    fun centroidNear(
        x: Double,
        y: Double,
        z: Double,
        tolerance: Double,
    ) = addShape { centroidNear(x, y, z, tolerance) }

    /** The shape is valid according to the OCCT shape checker. */
    fun valid() = addShape { valid() }

    /**
     * The limit deviations of one side of a fit in mm (ADR-0214). [symbol] is shown as written and not interpreted.
     * `fit(...)` checks the arguments. Experimental until 1.0.
     */
    fun deviations(
        symbol: String,
        lower: Double,
        upper: Double,
    ): FitDeviations = FitDeviations(symbol, lower, upper)

    /**
     * The fit of [hole] and [shaft] of the nominal size [nominal] (mm) must be of the kind [required] (ADR-0214). Only
     * the stated numbers are computed with; nothing is looked up in or checked against a standard. If a value of a
     * values file was delivered in this run before this call, no number of the fit is shown. Experimental until 1.0.
     */
    fun fit(
        nominal: Double,
        hole: FitDeviations,
        shaft: FitDeviations,
        required: FitKind,
    ) {
        FitRules.problem(nominal, hole, shaft)?.let { throw invalid(it) }
        add(
            RequirementCondition.Fit(
                required = required,
                hole = hole.symbol,
                shaft = shaft.symbol,
                clearance = FitClearance.of(hole, shaft),
                // Decided now: the conditions of a part are evaluated later.
                withheld = valuesDelivered(),
            ),
        )
    }

    /** Not measurable: the requirement becomes `not_checked` with this reason. */
    fun notMeasurable(reason: String) {
        val problem = ReportText.problem(reason, RequirementLimits.MAX_REASON_CHARS)
        if (problem != null) throw invalid("the reason $problem")
        add(RequirementCondition.Manual(reason))
    }

    private fun addLimit(
        value: RequirementValue,
        min: Double?,
        max: Double?,
    ) {
        if (min?.isFinite() == false || max?.isFinite() == false) throw invalid("a limit must be a finite number")
        if (min != null && max != null && min > max) throw invalid("the range $min..$max is empty")
        add(RequirementCondition.Limit(value, min, max))
    }

    // Delegates to the builder of expectShape { } so that both check their arguments alike.
    private fun addShape(declare: ShapeExpectationsBuilder.() -> Unit) {
        val check =
            try {
                ShapeExpectationsBuilder().apply(declare).checks.single()
            } catch (e: IllegalArgumentException) {
                throw invalid(e.message ?: "invalid arguments")
            }
        add(RequirementCondition.Shape(check))
    }

    private fun add(condition: RequirementCondition) {
        if (conditions.size >= RequirementLimits.MAX_CONDITIONS) {
            throw RequirementException(
                KStepRequirementCodes.LIMIT,
                "requirement '${PartRules.shown(id)}': at most ${RequirementLimits.MAX_CONDITIONS} conditions",
            )
        }
        conditions += condition
    }

    private fun invalid(problem: String) =
        RequirementException(KStepRequirementCodes.INVALID, "requirement '${PartRules.shown(id)}': $problem")
}

/** Limits of one script (ADR-0197). */
internal object RequirementLimits {
    const val MAX_REQUIREMENTS = 256
    const val MAX_CONDITIONS = 16

    /** Waivers per script, and attestations per script (ADR-0200). */
    const val MAX_STATEMENTS = 256
    const val MAX_ID_CHARS = 200
    const val MAX_TEXT_CHARS = ReportLimits.MAX_TEXT_CHARS
    const val MAX_SOURCE_CHARS = ReportLimits.MAX_PATH_CHARS
    const val MAX_REASON_CHARS = ReportLimits.MAX_TEXT_CHARS

    /** Requirement ids must not start with this: it names the rules of the checks of `expectShape { }`. */
    const val RESERVED_ID_PREFIX = "expectShape/"
}

/** A declared requirement that is not evaluated yet. */
internal class PendingRequirement(
    val ref: RequirementRef,
    val conditions: List<RequirementCondition>,
)

/**
 * The requirement ids of one script, shared by the builder and its part scopes, so that an id is unique across both and
 * open part entries count towards the limit.
 */
internal class RequirementRegistry {
    private val ids = HashSet<String>()
    private var declaring = false

    // Taken where the builder is created, so that a declaration on another thread of the script reaches it too.
    private val recorder = KStepScriptHost.currentRecorder()

    /** `true` in a run that judges on a day (`verify`): only there a missing value is caught (ADR-0206). */
    val judging: Boolean get() = recorder?.asOf != null

    // Requirements of failed parts that were not declared again successfully.
    private val lost = LinkedHashMap<String, RequirementRef>()

    /** `true` once a declaration failed (or one could not be remembered): something was not evaluated. */
    var rejected = false
        private set

    fun markRejected() {
        rejected = true
    }

    fun lost(): List<RequirementRef> = lost.values.toList()

    fun declare(
        id: String,
        text: String,
        source: String?,
        block: RequirementScope.() -> Unit,
    ): PendingRequirement {
        try {
            return declareChecked(id, text, source, block).also { lost.remove(id) }
        } catch (e: Throwable) {
            // Also when the script catches the error: the requirement is missing from the results.
            markRejected()
            throw e
        }
    }

    private fun declareChecked(
        id: String,
        text: String,
        source: String?,
        block: RequirementScope.() -> Unit,
    ): PendingRequirement {
        val shown = PartRules.shown(id)
        if (declaring) {
            throw RequirementException(
                KStepRequirementCodes.INVALID,
                "requirement '$shown': requirement(...) cannot be called inside a requirement block",
            )
        }
        val scope = RequirementScope(id) { recorder?.withheldNumbers()?.isEmpty == false }
        declaring = true
        var missing: MissingStandardValue? = null
        try {
            scope.block()
        } catch (e: StandardsException) {
            missing = e.missing?.takeIf { judging } ?: throw e
        } finally {
            declaring = false
        }
        val problem =
            when {
                id.startsWith(RequirementLimits.RESERVED_ID_PREFIX) ->
                    "id must not start with '${RequirementLimits.RESERVED_ID_PREFIX}', " +
                        "it is reserved for the checks of expectShape"
                id.length > RequirementLimits.MAX_ID_CHARS ->
                    "id must have at most ${RequirementLimits.MAX_ID_CHARS} characters"
                text.length > 2 * RequirementLimits.MAX_TEXT_CHARS ->
                    "text must have at most ${RequirementLimits.MAX_TEXT_CHARS} characters"
                else -> null
            }
        if (problem != null) throw invalid(shown, problem)
        val ref =
            try {
                RequirementRef.of(id, text, source)
            } catch (e: IllegalArgumentException) {
                // The message names the field, never the value.
                throw invalid(shown, e.message ?: "invalid value")
            }
        if (id in ids) {
            throw RequirementException(KStepRequirementCodes.DUPLICATE_ID, "requirement '$shown': the id is used twice")
        }
        if (ids.size >= RequirementLimits.MAX_REQUIREMENTS) {
            throw RequirementException(
                KStepRequirementCodes.LIMIT,
                "requirement '$shown': at most ${RequirementLimits.MAX_REQUIREMENTS} requirements per script",
            )
        }
        ids += id
        recorder?.recordRequirementText(ref.textHash, RequirementText.normalize(text))
        // Appended directly, not through add(): the limit of conditions must never drop it.
        val conditions =
            scope.conditions +
                listOfNotNull(
                    missing?.let {
                        RequirementCondition.MissingValue(
                            "the block ended at a value that was not delivered: ${it.text()}",
                        )
                    },
                )
        return PendingRequirement(ref, conditions)
    }

    /** Frees the ids of requirements whose part failed. */
    fun release(pending: List<PendingRequirement>) {
        pending.forEach {
            ids.remove(it.ref.id)
            if (it.ref.id !in lost && lost.size >= RequirementLimits.MAX_REQUIREMENTS) {
                markRejected()
            } else {
                lost[it.ref.id] = it.ref
            }
        }
    }

    private fun invalid(
        shown: String,
        problem: String,
    ) = RequirementException(KStepRequirementCodes.INVALID, "requirement '$shown': $problem")
}

internal fun RequirementCondition.needsMeasurement(): Boolean =
    when (this) {
        is RequirementCondition.Limit -> value != RequirementValue.MASS
        is RequirementCondition.Shape -> true
        is RequirementCondition.Manual -> false
        is RequirementCondition.MissingValue -> false
        is RequirementCondition.Fit -> false
    }

/**
 * Evaluates one requirement; pure and testable without OCCT, like [ShapeExpectationEvaluator]. The result is `violated`
 * if any condition is violated, else `not_checked` if any condition could not be checked, else `satisfied`. Without a
 * condition it is `not_checked`, never `satisfied`. A `satisfied` result has a reason only if a condition has a note,
 * which today is a fit (ADR-0214).
 */
object RequirementEvaluator {
    fun evaluate(
        requirement: RequirementRef,
        subject: Subject,
        conditions: List<RequirementCondition>,
        measurement: ShapeMeasurement?,
        measurementProblem: String?,
        /** `null` outside `part { }`. */
        mass: PartMass?,
    ): RuleResult {
        val outcomes = conditions.map { evaluateCondition(it, measurement, measurementProblem, mass) }
        val status =
            when {
                outcomes.any { it.status == RuleStatus.VIOLATED } -> RuleStatus.VIOLATED
                outcomes.isEmpty() || outcomes.any { it.status != RuleStatus.SATISFIED } -> RuleStatus.NOT_CHECKED
                else -> RuleStatus.SATISFIED
            }
        // A fulfilled condition never appears among the reasons of a failure.
        val notes =
            outcomes
                .filter { status == RuleStatus.SATISFIED || it.status != RuleStatus.SATISFIED }
                .mapNotNull { it.reason }
        val reason =
            when {
                outcomes.isEmpty() -> "no condition was declared"
                status == RuleStatus.SATISFIED && notes.isEmpty() -> null
                else -> ReportText.clean(notes.joinToString("; "))
            }
        val measured =
            conditions.indices
                .filter { conditions[it] is RequirementCondition.Limit || conditions[it] is RequirementCondition.Fit }
                .singleOrNull()
        return RuleResult(
            rule = "local#${requirement.id}",
            domain = if (conditions.all { !it.needsGeometry() }) "requirement" else "geometry",
            subject = subject,
            status = status,
            reason = reason,
            requirement = requirement,
            measurement = measured?.let { outcomes[it].measurement },
        )
    }

    private class Outcome(
        val status: RuleStatus,
        val reason: String? = null,
        val measurement: Measurement? = null,
    )

    private fun satisfied(measurement: Measurement? = null) = Outcome(RuleStatus.SATISFIED, measurement = measurement)

    private fun notChecked(reason: String) = Outcome(RuleStatus.NOT_CHECKED, reason)

    private fun evaluateCondition(
        condition: RequirementCondition,
        measurement: ShapeMeasurement?,
        measurementProblem: String?,
        mass: PartMass?,
    ): Outcome =
        when (condition) {
            is RequirementCondition.Manual -> notChecked(condition.reason)
            is RequirementCondition.MissingValue -> notChecked(condition.reason)
            is RequirementCondition.Fit -> fitOutcome(condition)
            is RequirementCondition.Shape ->
                if (measurement == null) {
                    notChecked(measurementProblem ?: NO_SHAPE)
                } else {
                    shapeOutcome(condition.check, measurement)
                }
            is RequirementCondition.Limit ->
                when (condition.value) {
                    RequirementValue.MASS -> massOutcome(condition, mass)
                    RequirementValue.VOLUME ->
                        when {
                            measurement == null -> notChecked(measurementProblem ?: NO_SHAPE)
                            !measurement.valid -> notChecked(INVALID_SHAPE)
                            measurement.solidCount == 0 -> notChecked(NO_SOLID)
                            else -> limitOutcome("volume", "mm3", measurement.volume, condition)
                        }
                    RequirementValue.AREA ->
                        when {
                            measurement == null -> notChecked(measurementProblem ?: NO_SHAPE)
                            !measurement.valid -> notChecked(INVALID_SHAPE)
                            else -> limitOutcome("area", "mm2", measurement.area, condition)
                        }
                }
        }

    private fun massOutcome(
        condition: RequirementCondition.Limit,
        mass: PartMass?,
    ): Outcome =
        when (mass) {
            null -> notChecked("mass() is only known inside part { }, for a requirement without shape =")
            is PartMass.NotSpecified -> notChecked("the mass is not specified: ${mass.reason.id}")
            is PartMass.Computed -> limitOutcome("mass", "kg", mass.kg, condition)
        }

    private fun limitOutcome(
        name: String,
        unit: String,
        value: Double,
        condition: RequirementCondition.Limit,
    ): Outcome {
        if (!value.isFinite()) return notChecked("the $name is not a finite number")
        val min = condition.min
        val max = condition.max
        val below = min?.let { value - it }
        val above = max?.let { it - value }
        // The nearer bound: the one with the smaller reserve.
        val lowerIsNearer = below != null && (above == null || below < above)
        val margin = if (lowerIsNearer) below else above
        val measurement =
            Measurement.Values(
                value = value,
                limit = (if (lowerIsNearer) min else max)?.takeIf { it.isFinite() },
                margin = margin?.takeIf { it.isFinite() },
                unit = unit,
            )
        val ok = (min == null || value >= min) && (max == null || value <= max)
        if (ok) return satisfied(measurement)
        val required =
            when {
                min == null -> "at most $max"
                max == null -> "at least $min"
                else -> "$min..$max"
            }
        return Outcome(RuleStatus.VIOLATED, "the $name is $value $unit, required $required", measurement)
    }

    private fun fitOutcome(condition: RequirementCondition.Fit): Outcome {
        val clearance = condition.clearance
        val kind = clearance.kind
        val ok = kind == condition.required
        val numbers =
            if (condition.withheld) {
                "numbers withheld"
            } else {
                // Negated as BigDecimal, so that no -0.0 is shown.
                val min = clearance.min
                val max = clearance.max
                when (kind) {
                    FitKind.CLEARANCE -> "clearance ${min.toDouble()} to ${max.toDouble()} mm"
                    FitKind.TRANSITION ->
                        "interference up to ${min.negate().toDouble()} mm, clearance up to ${max.toDouble()} mm"
                    FitKind.INTERFERENCE -> "interference ${max.negate().toDouble()} to ${min.negate().toDouble()} mm"
                }
            }
        val found =
            if (ok) {
                fitName(
                    kind,
                )
            } else {
                "${fitArticle(condition.required)} is required, but it is ${fitArticle(kind)}"
            }
        val reason =
            "$found, $numbers; hole '${condition.hole}', shaft '${condition.shaft}' as stated, " +
                "not checked against a standard"
        val status = if (ok) RuleStatus.SATISFIED else RuleStatus.VIOLATED
        return Outcome(status, reason, fitMeasurement(condition))
    }

    private fun fitName(kind: FitKind) = "${kind.name.lowercase()} fit"

    private fun fitArticle(kind: FitKind) = (if (kind == FitKind.INTERFERENCE) "an " else "a ") + fitName(kind)

    // The bound that decides the required kind; a transition fit has two exclusive ones, so none is reported.
    private fun fitMeasurement(condition: RequirementCondition.Fit): Measurement? {
        val (value, margin) =
            when (condition.required) {
                FitKind.CLEARANCE -> condition.clearance.min to condition.clearance.min
                FitKind.INTERFERENCE -> condition.clearance.max to condition.clearance.max.negate()
                FitKind.TRANSITION -> return null
            }
        if (condition.withheld) return Measurement.Redacted("mm")
        val shown = value.toDouble()
        if (!shown.isFinite()) return null
        return Measurement.Values(
            value = shown,
            limit = 0.0,
            margin = margin.toDouble().takeIf { it.isFinite() },
            unit = "mm",
        )
    }

    private fun shapeOutcome(
        check: ExpectationCheck,
        measurement: ShapeMeasurement,
    ): Outcome {
        notMeasurableReason(check, measurement)?.let { return notChecked(it) }
        val failure =
            ShapeExpectationEvaluator.evaluate("", null, measurement, null, listOf(check)).singleOrNull()
                ?: return satisfied()
        return Outcome(RuleStatus.VIOLATED, "${failure.check} is not fulfilled")
    }
}

private fun RequirementCondition.needsGeometry(): Boolean =
    this !is RequirementCondition.Manual &&
        this !is RequirementCondition.MissingValue &&
        this !is RequirementCondition.Fit

private const val NO_SHAPE = "no shape was given"
private const val INVALID_SHAPE = "the shape is not valid"
private const val NO_SOLID = "the shape has no solid, so it has no volume"

/** Why [check] says nothing about this measurement; `null` if it can be judged. `valid()` can always be judged. */
private fun notMeasurableReason(
    check: ExpectationCheck,
    measurement: ShapeMeasurement,
): String? {
    if (check == ExpectationCheck.Valid) return null
    if (!measurement.valid) return INVALID_SHAPE
    return when (check) {
        is ExpectationCheck.VolumeBetween ->
            when {
                measurement.solidCount == 0 -> NO_SOLID
                !measurement.volume.isFinite() -> "the volume is not a finite number"
                else -> null
            }
        is ExpectationCheck.AreaBetween ->
            if (measurement.area.isFinite()) null else "the area is not a finite number"
        is ExpectationCheck.BoundingBoxWithin -> {
            val b = measurement.boundingBox
            val finite = b != null && listOf(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ).all { it.isFinite() }
            if (finite) null else "the shape has no finite bounding box"
        }
        is ExpectationCheck.CentroidNear -> {
            val c = measurement.centroid
            val finite = c != null && c.x.isFinite() && c.y.isFinite() && c.z.isFinite()
            if (finite) null else "the shape has no centroid"
        }
        ExpectationCheck.Valid -> null
    }
}

/** The rule result of one check of `expectShape { }`; [failure] is what the unchanged evaluator reported for it. */
internal fun expectationRuleResult(
    blockNumber: Int,
    subject: Subject,
    check: ExpectationCheck,
    failure: ExpectationFailure?,
    measurement: ShapeMeasurement?,
    measurementProblem: String?,
): RuleResult {
    val name =
        when (check) {
            is ExpectationCheck.VolumeBetween -> "volume_between"
            is ExpectationCheck.AreaBetween -> "area_between"
            is ExpectationCheck.BoundingBoxWithin -> "bbox_within"
            is ExpectationCheck.CentroidNear -> "centroid_near"
            ExpectationCheck.Valid -> "valid"
        }
    val notMeasurable =
        if (measurement == null) {
            measurementProblem ?: NO_SHAPE
        } else {
            notMeasurableReason(check, measurement)
        }
    val status =
        when {
            failure != null && failure.actual.isUnavailable() -> RuleStatus.NOT_CHECKED
            failure != null -> RuleStatus.VIOLATED
            notMeasurable != null -> RuleStatus.NOT_CHECKED
            else -> RuleStatus.SATISFIED
        }
    val reason =
        when (status) {
            RuleStatus.SATISFIED -> null
            RuleStatus.VIOLATED -> "$name is not fulfilled"
            else -> ReportText.clean("$name could not be checked: ${notMeasurable ?: "no value"}")
        }
    return RuleResult(
        rule = "local#expectShape/$blockNumber/$name",
        domain = "geometry",
        subject = subject,
        status = status,
        reason = reason,
    )
}

private fun ExpectationValue.isUnavailable(): Boolean =
    when (this) {
        is ExpectationValue.Unavailable -> true
        is ExpectationValue.Scalar -> value == null
        is ExpectationValue.Box ->
            box == null ||
                !listOf(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ).all { it.isFinite() }
        is ExpectationValue.Point -> !(x.isFinite() && y.isFinite() && z.isFinite())
        else -> false
    }

/** The result of an `expectShape { }` block that ended at a value that was not delivered (ADR-0206). */
internal fun missingExpectationResult(
    blockNumber: Int,
    subject: Subject,
    value: MissingStandardValue,
): RuleResult =
    RuleResult(
        rule = "local#${RequirementLimits.RESERVED_ID_PREFIX}$blockNumber/standard_value",
        domain = "geometry",
        subject = subject,
        status = RuleStatus.NOT_CHECKED,
        reason =
            ReportText.clean("the block ended at a value that was not delivered: ${value.text()}"),
    )

internal fun partSubject(
    id: String,
    name: String,
): Subject = Subject(kind = "part", id = ReportText.line(id) ?: "part", name = ReportText.line(name))

internal fun shapeSubject(
    requirementId: String,
    hasShape: Boolean,
): Subject = Subject(kind = if (hasShape) "shape" else "model", id = requirementId)

/** `file` and `line` are only given for a plain file name, never for anything that looks like a path. */
internal fun expectationSubject(
    blockNumber: Int,
    label: String,
    sourceName: String?,
    line: Int?,
): Subject {
    val file =
        sourceName?.takeIf { name ->
            ReportText.line(name, ReportLimits.MAX_PATH_CHARS) == name &&
                name.none { it == '/' || it == '\\' || it == ':' } &&
                name != "." &&
                name != ".."
        }
    return Subject(
        kind = "shape",
        id = "expectShape-$blockNumber",
        name = ReportText.line(label),
        file = file,
        line = if (file == null) null else line?.takeIf { it >= 1 },
    )
}

/** Text rules that mirror those of `kstep-rules`, so that script-given free text never breaks a [RuleResult]. */
internal object ReportText {
    private val FORBIDDEN =
        setOf(
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.SURROGATE.toInt(),
        )

    private fun isBlank(value: String) = value.all { Character.isWhitespace(it) || Character.isSpaceChar(it) }

    private fun allowedInText(codePoint: Int) =
        codePoint == '\n'.code || codePoint == '\t'.code || Character.getType(codePoint) !in FORBIDDEN

    /** Why [value] is no acceptable multi-line text, or `null`. */
    fun problem(
        value: String,
        max: Int,
    ): String? =
        when {
            value.length > max -> "must have at most $max characters"
            isBlank(value) -> "must not be blank"
            !value.codePoints().allMatch(::allowedInText) ->
                "must not contain control, format or unpaired surrogate characters"
            else -> null
        }

    /** One line: forbidden characters removed, at most [max] characters, `null` if nothing is left. */
    fun line(
        value: String,
        max: Int = ReportLimits.MAX_ID_CHARS,
    ): String? = filtered(value, max) { Character.getType(it) !in FORBIDDEN }.takeUnless(::isBlank)

    /** A reason: like [line], but `\n` and `\t` stay. */
    fun clean(value: String): String =
        filtered(value, ReportLimits.MAX_TEXT_CHARS, ::allowedInText).takeUnless(::isBlank) ?: "no reason available"

    // Appends whole code points, so a surrogate pair is never split.
    private fun filtered(
        value: String,
        max: Int,
        keep: (Int) -> Boolean,
    ): String {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val codePoint = value.codePointAt(i)
            i += Character.charCount(codePoint)
            if (!keep(codePoint)) continue
            if (out.length + Character.charCount(codePoint) > max) break
            out.appendCodePoint(codePoint)
        }
        return out.toString()
    }
}
