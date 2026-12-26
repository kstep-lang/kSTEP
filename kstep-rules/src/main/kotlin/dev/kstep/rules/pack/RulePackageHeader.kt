package dev.kstep.rules.pack

import java.time.LocalDate

/** What a rule package (`rule-package/0`) and a skeleton (`rule-skeleton/0`) have in common (ADR-0205). */
sealed interface RulePackageHeader {
    val id: String
    val edition: String
    val title: String

    /** Which parts of the source are covered. */
    val coverage: String
    val validFrom: LocalDate

    /** The last day of validity (inclusive), or null. */
    val validUntil: LocalDate?
    val jurisdictions: List<String>
    val sectors: List<String>
}
