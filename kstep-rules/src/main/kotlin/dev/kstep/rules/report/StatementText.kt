package dev.kstep.rules.report

import java.time.LocalDate

// What a report says about waivers and attestations (ADR-0200). One source for the CLI and the MCP tool. The day is
// always given by the caller. Texts are raw: the caller removes control characters before printing them.

/** Where a waiver stands on one day. */
enum class WaiverState {
    EFFECTIVE,
    EXPIRED,
    NOT_YET_VALID,
}

/** [WaiverState.EFFECTIVE] if `on <= asOf <= until` (no upper bound without `until`). */
fun Waiver.stateOn(asOf: LocalDate): WaiverState {
    val end = until
    return when {
        asOf.isBefore(on) -> WaiverState.NOT_YET_VALID
        end != null && asOf.isAfter(end) -> WaiverState.EXPIRED
        else -> WaiverState.EFFECTIVE
    }
}

/** How many results of a report rest on statements of the script. */
data class StatementCounts(
    val waived: Int,
    val waiversNotEffective: Int,
    val attested: Int,
) {
    val isEmpty: Boolean get() = waived == 0 && waiversNotEffective == 0 && attested == 0

    fun text(): String =
        "Statements (not checked by kSTEP): $waived waived, $waiversNotEffective waivers not effective, " +
            "$attested attested"
}

fun VerifyReport.statementCounts(): StatementCounts {
    val states = results.mapNotNull { it.waiver?.stateOn(asOf) }
    return StatementCounts(
        waived = states.count { it == WaiverState.EFFECTIVE },
        waiversNotEffective = states.count { it != WaiverState.EFFECTIVE },
        attested = results.count { it.attestation != null },
    )
}

/** One line per waiver and attestation of this result, on the day [asOf]; empty without statements. */
fun RuleResult.statementLines(asOf: LocalDate): List<String> =
    buildList {
        waiver?.let { add(waiverLine(it, asOf)) }
        attestation?.let {
            add("attested by ${it.by} on ${it.on}, evidence ${it.evidence.path} sha256 ${it.evidence.sha256}")
        }
    }

private fun waiverLine(
    waiver: Waiver,
    asOf: LocalDate,
): String {
    val end = waiver.until?.let { "until $it" } ?: "no end date"
    return when (waiver.stateOn(asOf)) {
        WaiverState.EFFECTIVE -> {
            val span = if (waiver.until == null) ", $end" else " $end"
            "waived by ${waiver.by} on ${waiver.on}$span: ${waiver.reason}"
        }
        WaiverState.EXPIRED ->
            "waiver EXPIRED on ${waiver.until}, by ${waiver.by} on ${waiver.on}: ${waiver.reason}"
        WaiverState.NOT_YET_VALID ->
            "waiver NOT YET VALID before ${waiver.on}, by ${waiver.by}, $end: ${waiver.reason}"
    }
}
