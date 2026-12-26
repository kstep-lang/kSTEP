package dev.kstep.script

import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject

// `standard(...)` and `param(default = standard(...))` of a script (ADR-0203). Reading a value checks no rule.

/**
 * One cell of a loaded rule package, as `standard(...)` returns it. Deliberately not a data class and created only by
 * `standard(...)`, so that its provenance cannot be made up by a script. Experimental until 1.0.
 */
class StandardValue internal constructor(
    val value: Double,
    /** The id of the unit of the column, for example `mm`; nothing is converted. */
    val unit: String,
    val packageId: String,
    val edition: String,
    /** SHA-256 of the package or skeleton file the value was read from; never of a values file. */
    val packageSha256: String,
    val table: String,
    /** The key cells of the row, in the order of the keys of the table. */
    val row: Map<String, String>,
    val column: String,
    /** Why the package does not fit the project or was not judged on a day; empty if it fits and is valid. */
    val openPoints: List<String>,
    /** `true` for a value from a values file (ADR-0205): no output of kSTEP shows [value]. */
    val withheld: Boolean = false,
    /** How a value of a values file was verified (`double-entry`, ...); `null` for a package. */
    val verification: String? = null,
) {
    /** `true` if the package fits jurisdiction and sector and its validity on the day of the run was checked. */
    val applies: Boolean get() = openPoints.isEmpty()

    /** `<package>@<edition>#<table>`. */
    fun source(): String = "$packageId@$edition#$table"

    /** Without the number for a value of a values file (ADR-0210). */
    override fun toString(): String =
        "${source()}, column $column: " + if (withheld) "value withheld" else "$value $unit"
}

/** Limits of `standard(...)` (ADR-0203). */
internal object StandardLimits {
    const val MAX_LOOKUPS = 256
    const val MAX_LISTED = 8
}

/**
 * The report results of standard values; pure and testable without OCCT, like [RequirementEvaluator]. Neither result is
 * ever `satisfied`: a value taken from a table proves nothing about a rule.
 */
object StandardValueEvaluator {
    /** The result of one value that was read: `not_applicable` if the package applies, else `not_checked`. */
    fun valueResult(
        number: Int,
        value: StandardValue,
    ): RuleResult =
        RuleResult(
            rule = "kstep#standardValue/$number",
            domain = "model",
            subject = Subject("standardValue", value.source()),
            status = if (value.applies) RuleStatus.NOT_APPLICABLE else RuleStatus.NOT_CHECKED,
            reason =
                ReportText.clean(
                    (listOf("read ${describe(value)}") + verdict(value, "the value was only read, no rule was checked"))
                        .joinToString("; "),
                ),
            measurement =
                if (value.withheld) {
                    Measurement.Redacted(value.unit)
                } else {
                    Measurement.Values(value = value.value, unit = value.unit)
                },
        )

    /**
     * The result of a parameter bound to a standard value that uses another value: `violated` if the package applies,
     * else `not_checked`; `null` without a deviation. The `limit` of the measurement is the standard value, `value` the
     * used one; there is no margin.
     */
    fun deviationResult(
        number: Int,
        parameter: ParamInfo,
    ): RuleResult? {
        val standard = parameter.standard
        if (standard == null || !parameter.deviates) return null
        val used = parameter.value.toDouble()
        return RuleResult(
            rule = "kstep#standardDeviation/$number",
            domain = "model",
            subject = Subject("parameter", ReportText.line(parameter.key) ?: "parameter"),
            status = if (standard.applies) RuleStatus.VIOLATED else RuleStatus.NOT_CHECKED,
            reason =
                ReportText.clean(
                    (
                        listOf(deviationText(standard, used)) +
                            verdict(standard, "the parameter differs from the standard value")
                    ).joinToString("; "),
                ),
            measurement =
                if (standard.withheld) {
                    Measurement.Redacted(standard.unit)
                } else {
                    Measurement.Values(value = used, limit = standard.value, unit = standard.unit)
                },
        )
    }

    // ADR-0205: neither the standard value nor the used one for a value of a values file.
    private fun deviationText(
        standard: StandardValue,
        used: Double,
    ): String =
        if (standard.withheld) {
            "uses a value other than ${describe(standard)}"
        } else {
            "uses $used ${standard.unit} instead of ${describe(standard)}"
        }

    /** The result of one cell that gave no value (ADR-0206): always `not_checked`, without a measurement. */
    internal fun missingResult(
        number: Int,
        value: MissingStandardValue,
    ): RuleResult =
        RuleResult(
            rule = "kstep#missingStandardValue/$number",
            domain = "model",
            subject = Subject("standardValue", "${value.packageId}@${value.edition}#${value.table}"),
            status = RuleStatus.NOT_CHECKED,
            reason = ReportText.clean("no value was delivered: ${value.text()}"),
        )

    private fun verdict(
        value: StandardValue,
        applying: String,
    ): List<String> = if (value.applies) listOf(applying) else value.openPoints

    private fun describe(value: StandardValue): String {
        val shown =
            if (value.withheld) {
                "value withheld, verified by ${value.verification}"
            } else {
                "value ${value.value} ${value.unit}"
            }
        return cellText(value.packageId, value.edition, value.table, value.row, value.column) + ", " + shown
    }
}

/** Where a cell is: package, edition, table, row and column. */
internal fun cellText(
    packageId: String,
    edition: String,
    table: String,
    row: Map<String, String>,
    column: String,
): String {
    val keys = row.entries.joinToString(", ") { "${it.key}='${it.value}'" }
    return "$packageId@$edition, table '$table', row $keys, column '$column'"
}
