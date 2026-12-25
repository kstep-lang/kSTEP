package dev.kstep.rules.report

import java.time.LocalDate

/** Overall verdict of a report (ADR-0196). Only [PASSED] and [PASSED_WITH_WAIVERS] mean that nothing is open. */
enum class Verdict(
    val id: String,
) {
    PASSED("passed"),
    PASSED_WITH_WAIVERS("passed_with_waivers"),
    VIOLATED("violated"),
    INCOMPLETE("incomplete"),
    ;

    companion object {
        /**
         * The verdict of [results] on the day [asOf]. Precedence: `violated` > `incomplete` > `passed_with_waivers` >
         * `passed`. A report without a checked result (`satisfied` or `violated`) is `incomplete`.
         */
        fun of(
            results: List<RuleResult>,
            asOf: LocalDate,
        ): Verdict =
            when {
                results.any { it.status == RuleStatus.VIOLATED && it.waiver?.isEffective(asOf) != true } -> VIOLATED
                results.any { it.status == RuleStatus.NOT_CHECKED } ||
                    results.none { it.status == RuleStatus.SATISFIED || it.status == RuleStatus.VIOLATED } -> INCOMPLETE
                results.any { it.status == RuleStatus.VIOLATED } -> PASSED_WITH_WAIVERS
                else -> PASSED
            }
    }
}
