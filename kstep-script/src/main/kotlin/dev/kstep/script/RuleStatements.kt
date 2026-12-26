package dev.kstep.script

import dev.kstep.rules.report.Attestation
import dev.kstep.rules.report.Evidence
import dev.kstep.rules.report.ReportLimits
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import dev.kstep.rules.report.Waiver
import dev.kstep.rules.report.parseReportDay

// waive(...) and attest(...) of a script (ADR-0200). Both are statements of the script author, not signatures.

/**
 * Applies the statements of a script to its evaluated results; pure and testable without OCCT, like
 * [RequirementEvaluator]. Nothing is measured here and no clock is read.
 *
 * An attestation turns a `not_checked` result into `satisfied` only if every condition of the requirement is
 * `notMeasurable`. A waiver never changes the status, it only attaches to a `violated` result. A statement without
 * effect becomes a result of its own (`kstep#unusedWaiver/<n>`, `kstep#unusedAttestation/<n>`).
 */
object RuleStatementEvaluator {
    /**
     * [results] in the same order, with the statements attached, followed by the results for statements without effect.
     * [notMeasurableRules] names the rules whose requirement has at least one condition and only `notMeasurable` ones.
     * A statement acts only if exactly one result has its rule id. Attestations are applied before waivers.
     */
    fun apply(
        results: List<RuleResult>,
        notMeasurableRules: Set<String>,
        waivers: Map<String, Waiver>,
        attestations: Map<String, Attestation>,
    ): List<RuleResult> {
        if (waivers.isEmpty() && attestations.isEmpty()) return results
        val out = results.toMutableList()
        val positions = HashMap<String, MutableList<Int>>()
        results.forEachIndexed { index, result -> positions.getOrPut(result.rule) { ArrayList() } += index }

        val unusedAttestations = ArrayList<RuleResult>()
        for ((rule, attestation) in attestations) {
            val index = positions[rule]?.singleOrNull()
            val target = index?.let { out[it] }
            val statement = "by ${attestation.by} on ${attestation.on}"
            if (target != null && target.status == RuleStatus.NOT_CHECKED && rule in notMeasurableRules) {
                out[index] =
                    target.copy(
                        status = RuleStatus.SATISFIED,
                        reason = ReportText.clean("stated, not measured: ${target.reason}"),
                        attestation = attestation,
                    )
                continue
            }
            val notNeeded = target?.status == RuleStatus.SATISFIED
            val cause =
                when {
                    target == null -> noTarget(positions[rule])
                    notNeeded -> "not needed, the rule is satisfied"
                    target.status == RuleStatus.VIOLATED -> "the rule is violated, an attestation cannot change that"
                    else -> "only a requirement with notMeasurable(...) conditions alone can be attested"
                }
            unusedAttestations +=
                unused(
                    "kstep#unusedAttestation/${unusedAttestations.size + 1}",
                    rule,
                    notNeeded,
                    "attest($rule) has no effect: $cause; $statement",
                )
        }

        val unusedWaivers = ArrayList<RuleResult>()
        for ((rule, waiver) in waivers) {
            val index = positions[rule]?.singleOrNull()
            val target = index?.let { out[it] }
            if (target != null && target.status == RuleStatus.VIOLATED) {
                out[index] = target.copy(waiver = waiver)
                continue
            }
            val notNeeded = target?.status == RuleStatus.SATISFIED
            val cause =
                when {
                    target == null -> noTarget(positions[rule])
                    notNeeded -> "not needed, the rule is satisfied"
                    else -> "the rule is not violated, it could not be checked"
                }
            val end = waiver.until?.let { "until $it" } ?: "no end date"
            unusedWaivers +=
                unused(
                    "kstep#unusedWaiver/${unusedWaivers.size + 1}",
                    rule,
                    notNeeded,
                    "waive($rule) has no effect: $cause; by ${waiver.by} on ${waiver.on}, $end, " +
                        "reason: ${waiver.reason}",
                )
        }
        return out + unusedWaivers + unusedAttestations
    }

    private fun noTarget(found: List<Int>?): String =
        if (found == null) "no result has this rule id" else "more than one result has this rule id"

    private fun unused(
        id: String,
        rule: String,
        notNeeded: Boolean,
        reason: String,
    ) = RuleResult(
        rule = id,
        domain = "model",
        subject = Subject("rule", rule),
        status = if (notNeeded) RuleStatus.NOT_APPLICABLE else RuleStatus.NOT_CHECKED,
        reason = ReportText.clean(reason),
    )
}

private const val LOCAL_RULE_PREFIX = "local#"
private val SHA256_TEXT = Regex("[0-9a-f]{64}")

/** The waivers and attestations one script declared, in declaration order. */
internal class StatementRegistry {
    val waivers = LinkedHashMap<String, Waiver>()
    val attestations = LinkedHashMap<String, Attestation>()

    fun waive(
        rule: String,
        reason: String,
        by: String,
        on: String,
        until: String?,
    ) {
        val context = Context("waive", rule)
        context.requireNewRule(waivers)
        ReportText.problem(reason, ReportLimits.MAX_TEXT_CHARS)?.let { context.invalid("the reason $it") }
        context.requireName(by)
        val from = parseReportDay(on) ?: context.invalid("'on' must be a day YYYY-MM-DD")
        val last = until?.let { parseReportDay(it) ?: context.invalid("'until' must be a day YYYY-MM-DD") }
        waivers[rule] = context.checked { Waiver(reason, by, from, last) }
    }

    fun attest(
        rule: String,
        by: String,
        on: String,
        evidence: String,
        sha256: String,
    ) {
        val context = Context("attest", rule)
        context.requireNewRule(attestations)
        context.requireName(by)
        val day = parseReportDay(on) ?: context.invalid("'on' must be a day YYYY-MM-DD")
        val expected = if (sha256.length == 64) sha256.lowercase() else ""
        if (!SHA256_TEXT.matches(expected)) context.invalid("'sha256' must be 64 hex digits")
        // Last: only a statement that is otherwise acceptable touches the file system.
        val (path, actual) = hashInput(evidence)
        if (actual != expected) {
            throw RequirementException(
                KStepRequirementCodes.EVIDENCE_MISMATCH,
                "${context.name}: the evidence file does not have the stated sha256",
            )
        }
        attestations[rule] = context.checked { Attestation(by, day, Evidence(path, actual)) }
    }

    /** Messages name the function, the rule and the field, never a reason or a name. */
    private class Context(
        private val function: String,
        private val rule: String,
    ) {
        val name: String get() = "$function '${PartRules.shown(rule)}'"

        fun invalid(problem: String): Nothing =
            throw RequirementException(KStepRequirementCodes.INVALID, "$name: $problem")

        fun requireNewRule(declared: Map<String, Any>) {
            requireLocalRule()
            if (rule in declared) {
                throw RequirementException(
                    KStepRequirementCodes.DUPLICATE_ID,
                    "$name: $function is used twice for this rule",
                )
            }
            if (declared.size >= RequirementLimits.MAX_STATEMENTS) {
                throw RequirementException(
                    KStepRequirementCodes.LIMIT,
                    "$name: at most ${RequirementLimits.MAX_STATEMENTS} $function statements per script",
                )
            }
        }

        // Only rules of requirement(...): the number in local#expectShape/<n> shifts when the script changes.
        private fun requireLocalRule() {
            val max = LOCAL_RULE_PREFIX.length + RequirementLimits.MAX_ID_CHARS
            val id = rule.removePrefix(LOCAL_RULE_PREFIX)
            val acceptable =
                rule.startsWith(LOCAL_RULE_PREFIX) &&
                    rule.length <= max &&
                    ReportText.line(rule, max) == rule &&
                    ReportText.line(id, max) == id &&
                    !id.startsWith(RequirementLimits.RESERVED_ID_PREFIX)
            if (!acceptable) invalid("the rule must be local#<id> of a requirement(...)")
        }

        fun requireName(by: String) {
            if (by.length > ReportLimits.MAX_ID_CHARS || ReportText.line(by) != by) {
                invalid("'by' must be one line of at most ${ReportLimits.MAX_ID_CHARS} characters")
            }
        }

        fun <T> checked(create: () -> T): T =
            try {
                create()
            } catch (e: IllegalArgumentException) {
                // The message names the field, never the value.
                invalid(e.message ?: "invalid value")
            }
    }
}
