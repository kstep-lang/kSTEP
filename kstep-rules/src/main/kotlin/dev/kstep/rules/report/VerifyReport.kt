package dev.kstep.rules.report

import java.time.LocalDate

/** The tool that wrote a report. */
data class ToolInfo(
    val name: String,
    val version: String,
) {
    init {
        requireLine("name", name)
        requireLine("version", version)
    }
}

/** A file that was checked, for example the script or a STEP file. */
data class ReportInput(
    val role: String,
    val path: String,
    val sha256: String,
) {
    init {
        requireLine("role", role)
        requireRelativeFile("path", path)
        requireSha256("sha256", sha256)
    }
}

/** A rule package that was used; [coverage] says which parts of its source the rules cover. */
data class RulePackageRef(
    val id: String,
    val edition: String,
    val sha256: String,
    val coverage: String,
) {
    init {
        requireLine("id", id)
        requireLine("edition", edition)
        requireSha256("sha256", sha256)
        requireText("coverage", coverage)
    }
}

/** A rule of a foreign domain that this tool does not check. It is no result and does not count in the verdict. */
data class OutOfScopeRule(
    val rule: String,
    val domain: String,
    val reason: String,
) {
    init {
        requireLine("rule", rule)
        requireDomain("domain", domain)
        requireText("reason", reason)
    }
}

/**
 * A verification report (`verify-report/1`, ADR-0196). [verdict] is computed from [results] and [asOf]; it cannot be
 * passed in. Create it with [of], which copies all lists.
 */
@ConsistentCopyVisibility
data class VerifyReport private constructor(
    val tool: ToolInfo,
    /** The day the rules and waivers are judged on. Never taken from the system clock. */
    val asOf: LocalDate,
    val inputs: List<ReportInput>,
    val packages: List<RulePackageRef>,
    val results: List<RuleResult>,
    val outOfScope: List<OutOfScopeRule>,
    val notice: String,
) {
    init {
        requireDate("asOf", asOf)
        requireField(inputs.size <= ReportLimits.MAX_INPUTS, "inputs") { "has too many elements" }
        requireField(packages.size <= ReportLimits.MAX_PACKAGES, "packages") { "has too many elements" }
        requireField(results.size <= ReportLimits.MAX_RESULTS, "results") { "has too many elements" }
        requireField(outOfScope.size <= ReportLimits.MAX_OUT_OF_SCOPE, "outOfScope") { "has too many elements" }
        requireText("notice", notice)
        requireField(results.none { it.attestation?.on?.isAfter(asOf) == true }, "results") {
            "must not contain an attestation dated after 'asOf'"
        }
    }

    val verdict: Verdict = Verdict.of(results, asOf)

    companion object {
        const val SCHEMA_ID: String = "verify-report/1"
        const val DEFAULT_NOTICE: String =
            "Only the rules listed in this report were checked, in the stated edition. " +
                "This is not a declaration of conformity; the conformity assessment remains with the manufacturer."

        fun of(
            tool: ToolInfo,
            asOf: LocalDate,
            inputs: List<ReportInput> = emptyList(),
            packages: List<RulePackageRef> = emptyList(),
            results: List<RuleResult>,
            outOfScope: List<OutOfScopeRule> = emptyList(),
            notice: String = DEFAULT_NOTICE,
        ): VerifyReport =
            VerifyReport(
                tool = tool,
                asOf = asOf,
                inputs = java.util.List.copyOf(inputs),
                packages = java.util.List.copyOf(packages),
                results = java.util.List.copyOf(results),
                outOfScope = java.util.List.copyOf(outOfScope),
                notice = notice,
            )
    }
}
