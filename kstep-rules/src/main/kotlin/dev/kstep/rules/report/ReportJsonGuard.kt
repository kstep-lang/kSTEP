package dev.kstep.rules.report

import dev.kstep.rules.json.JsonGuard
import dev.kstep.rules.json.JsonGuardLimits
import dev.kstep.rules.json.JsonProblem

/** The pre-parse scan of `verify-report/1`: the shared [JsonGuard] with the limits of [ReportLimits]. */
internal object ReportJsonGuard {
    private val LIMITS =
        JsonGuardLimits(
            depth = ReportLimits.MAX_JSON_DEPTH,
            totalValues = ReportLimits.MAX_TOTAL_VALUES,
            rawStringChars = ReportLimits.MAX_RAW_STRING_CHARS,
            numberChars = ReportLimits.MAX_NUMBER_CHARS,
        )

    fun check(text: String) {
        JsonGuard.check(text, LIMITS) { problem, message ->
            val kind =
                when (problem) {
                    JsonProblem.TOO_DEEP -> VerifyReportErrorKind.TOO_DEEP
                    JsonProblem.LIMIT_EXCEEDED -> VerifyReportErrorKind.LIMIT_EXCEEDED
                    JsonProblem.MALFORMED -> VerifyReportErrorKind.MALFORMED_JSON
                    JsonProblem.NON_FINITE -> VerifyReportErrorKind.NON_FINITE_NUMBER
                }
            throw VerifyReportFormatException(kind, "", message)
        }
    }
}
