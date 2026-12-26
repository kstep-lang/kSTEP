package dev.kstep.rules.pack

import dev.kstep.rules.report.requireDate
import java.time.LocalDate

/** Whether a day lies inside the validity of a package. */
enum class RulePackageValidity {
    VALID,
    NOT_YET_VALID,
    EXPIRED,
}

/** Both ends are inclusive: [RulePackageHeader.validFrom] and [RulePackageHeader.validUntil] are days of validity. */
fun RulePackageHeader.validityOn(day: LocalDate): RulePackageValidity {
    requireDate("day", day)
    val until = validUntil
    return when {
        day.isBefore(validFrom) -> RulePackageValidity.NOT_YET_VALID
        until != null && day.isAfter(until) -> RulePackageValidity.EXPIRED
        else -> RulePackageValidity.VALID
    }
}

/**
 * Where a project is judged: exactly one jurisdiction and one sector (ADR-0202). Both are compared exactly; `*` is
 * only allowed in a package, never here, and `DE` does not include `EU`.
 */
data class RulePackageScope(
    val jurisdiction: String,
    val sector: String,
) {
    init {
        requireJurisdiction("jurisdiction", jurisdiction)
        requireId("sector", sector)
    }

    fun coversJurisdiction(rulePackage: RulePackageHeader): Boolean = covers(rulePackage.jurisdictions, jurisdiction)

    fun coversSector(rulePackage: RulePackageHeader): Boolean = covers(rulePackage.sectors, sector)

    private fun covers(
        entries: List<String>,
        value: String,
    ): Boolean = entries.singleOrNull() == RulePackage.ANY || value in entries
}
