package dev.kstep.script

import dev.kstep.geometry.BoundingBox
import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RequirementRef
import dev.kstep.rules.report.RequirementText
import dev.kstep.rules.report.RuleResult

/**
 * Cleans texts of a script that are shown after the run, such as names (ADR-0205): a number that equals a number of a
 * values file of the run is replaced by `(withheld)`. Without a values file every text stays as it is. It changes no
 * geometry and no STEP file. Experimental until 1.0.
 */
class DisplayText internal constructor(
    private val withheld: WithheldNumbers,
) {
    fun clean(text: String): String = withheld.clean(text)

    /** Whether the run got a value of a values file: then converted numbers are not shown (ADR-0218 D14). */
    internal val withholds: Boolean get() = !withheld.isEmpty

    // For the bill of materials (ADR-0212). Internal on purpose: no public oracle for the numbers.
    internal fun holds(value: Double): Boolean = withheld.contains(value)

    // Never shows the numbers, also not through the toString of a model.
    override fun toString(): String = "DisplayText"

    companion object {
        val NONE = DisplayText(WithheldNumbers(emptySet()))
    }
}

/**
 * Withholds every number that equals (by magnitude) a number of a values file (ADR-0205): number tokens of texts, and
 * the numbers of rule results and failed expectations. Derived numbers (half a diameter, a rounded or reformatted one)
 * are not recognised. It holds its own copy of the numbers and never shows them (ADR-0210).
 */
internal class WithheldNumbers(
    numbers: Set<Double>,
) {
    private val numbers: Set<Double> = HashSet(numbers)

    val isEmpty: Boolean get() = numbers.isEmpty()

    override fun toString(): String = "WithheldNumbers"

    fun contains(value: Double): Boolean = holds(value)

    fun clean(text: String): String {
        if (numbers.isEmpty()) return text
        return NUMBER.replace(text) { match ->
            val number = match.value.toDoubleOrNull()
            if (number != null && kotlin.math.abs(number) in numbers) REPLACEMENT else match.value
        }
    }

    /**
     * A measurement with a withheld value, limit or margin is withheld as a whole (value plus margin would give the
     * limit away). Texts of the script are cleaned: reason, subject name, requirement source and waiver or attestation
     * of `local#` rules, and reason and subject of the `kstep#` results for a `waive` or `attest` without effect, which
     * quote the statement. Ids of rules, requirements and parts and evidence paths are reported as written.
     *
     * [requirementText] gives the text behind a requirement hash, see [clean] for [RequirementRef].
     */
    fun clean(
        result: RuleResult,
        requirementText: (String) -> String?,
    ): RuleResult {
        val measurement =
            result.measurement.let { m ->
                if (m is Measurement.Values && holds(m.value, m.limit, m.margin)) {
                    Measurement.Redacted(m.unit)
                } else {
                    m
                }
            }
        if (result.rule.startsWith(MISSING_VALUE)) {
            return result.copy(reason = result.reason?.let { ReportText.clean(clean(it)) })
        }
        val unused = UNUSED_STATEMENTS.any { result.rule.startsWith(it) }
        if (!unused && !result.rule.startsWith("local#")) return result.copy(measurement = measurement)
        val subject = result.subject
        return result.copy(
            measurement = measurement,
            reason = result.reason?.let { ReportText.clean(clean(it)) },
            subject =
                subject.copy(
                    id = if (unused) line(subject.id) else subject.id,
                    name = subject.name?.let { ReportText.line(clean(it)) },
                ),
            requirement = result.requirement?.let { clean(it, requirementText) },
            waiver =
                result.waiver?.let { it.copy(reason = ReportText.clean(clean(it.reason)), by = line(it.by)) },
            attestation = result.attestation?.let { it.copy(by = line(it.by)) },
        )
    }

    // The hash of a text with a value in it would give the value away (few candidates), so it is the hash of the
    // cleaned text. A text that is not known counts as withheld as a whole.
    private fun clean(
        ref: RequirementRef,
        requirementText: (String) -> String?,
    ): RequirementRef {
        val text = requirementText(ref.textHash)?.let { clean(it) } ?: REPLACEMENT
        return ref.copy(textHash = RequirementText.hash(text), source = ref.source?.let { line(it) })
    }

    private fun line(text: String): String = ReportText.line(clean(text)) ?: REPLACEMENT

    fun clean(failure: ExpectationFailure): ExpectationFailure =
        failure.copy(
            label = clean(failure.label),
            actual = clean(failure.actual),
            expected = clean(failure.expected),
        )

    private fun clean(value: ExpectationValue): ExpectationValue {
        val withheld =
            when (value) {
                is ExpectationValue.Scalar -> holds(value.value)
                is ExpectationValue.Range -> holds(value.min, value.max)
                is ExpectationValue.Box -> holds(value.tolerance) || holds(value.box)
                is ExpectationValue.Point -> holds(value.x, value.y, value.z, value.tolerance)
                is ExpectationValue.Flag, ExpectationValue.Withheld -> false
                is ExpectationValue.Unavailable -> return ExpectationValue.Unavailable(clean(value.reason))
            }
        return if (withheld) ExpectationValue.Withheld else value
    }

    private fun holds(box: BoundingBox?): Boolean =
        box != null && holds(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)

    private fun holds(vararg candidates: Double?): Boolean =
        candidates.any { it != null && kotlin.math.abs(it) in numbers }

    private companion object {
        const val REPLACEMENT = "(withheld)"
        val UNUSED_STATEMENTS = listOf("kstep#unusedWaiver/", "kstep#unusedAttestation/")

        // Its reason quotes row keys, which a script can build from a delivered value (ADR-0206).
        const val MISSING_VALUE = "kstep#missingStandardValue/"

        // A whole number: not inside a word, a decimal fraction or a code such as KSTEP-P-007. A number with a decimal
        // part is also found after letters (D73.125, M-73.125). Linear: no nested quantifiers.
        val NUMBER =
            Regex(
                """(?:(?<![\w]|\d\.)(?<![A-Za-z]-)-?\d+(\.\d+)?|(?<!\d|\d\.)\d+\.\d+)([eE][+-]?\d+)?""",
            )
    }
}
