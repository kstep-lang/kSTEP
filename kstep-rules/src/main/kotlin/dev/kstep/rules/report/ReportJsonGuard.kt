package dev.kstep.rules.report

import dev.kstep.rules.report.VerifyReportErrorKind.LIMIT_EXCEEDED
import dev.kstep.rules.report.VerifyReportErrorKind.MALFORMED_JSON
import dev.kstep.rules.report.VerifyReportErrorKind.NON_FINITE_NUMBER
import dev.kstep.rules.report.VerifyReportErrorKind.TOO_DEEP

/**
 * One linear pass over a document BEFORE the JSON parser runs: nesting depth, number of values, string length,
 * duplicate or escaped object keys, raw control characters and unquoted tokens. A copy of the guard of
 * `kstep-geometry` (ADR-0117), not a dependency on it, with three additions: every unquoted token must be `true`,
 * `false`, `null` or a JSON number (the parser accepts other literals, also in fields this reader ignores), strings
 * must not contain raw control characters, and the string limit applies to the escaped form.
 */
internal object ReportJsonGuard {
    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    private const val STRUCTURE = "{}[]:,\""
    private const val WHITESPACE = " \t\r\n"

    fun check(text: String) {
        val scan = Scan(text)
        scan.run()
    }

    private class Scan(
        private val text: String,
    ) {
        // One entry per open container: null for an array, the key set for an object.
        private val keySets = ArrayList<HashSet<String>?>()
        private val expectKey = BooleanArray(ReportLimits.MAX_JSON_DEPTH)
        private var values = 0
        private var i = 0

        fun run() {
            while (i < text.length) {
                when (val c = text[i]) {
                    '"' -> string()
                    '{', '[' -> open(c)
                    '}', ']' -> {
                        if (keySets.isNotEmpty()) keySets.removeAt(keySets.size - 1)
                        i++
                    }
                    ',' -> {
                        val top = keySets.size - 1
                        if (top >= 0 && keySets[top] != null) expectKey[top] = true
                        i++
                    }
                    ':' -> i++
                    else -> if (c in WHITESPACE) i++ else token()
                }
            }
        }

        private fun open(c: Char) {
            if (keySets.size >= ReportLimits.MAX_JSON_DEPTH) {
                fail(TOO_DEEP, "nesting is deeper than ${ReportLimits.MAX_JSON_DEPTH} levels")
            }
            keySets.add(if (c == '{') HashSet() else null)
            expectKey[keySets.size - 1] = c == '{'
            count()
            i++
        }

        private fun string() {
            val start = i + 1
            var j = start
            var escaped = false
            while (j < text.length && text[j] != '"') {
                if (text[j] < ' ') fail(MALFORMED_JSON, "a string contains a raw control character")
                if (text[j] == '\\') {
                    escaped = true
                    j++
                    if (j < text.length && text[j] < ' ') {
                        fail(MALFORMED_JSON, "a string contains a raw control character")
                    }
                }
                j++
                if (j - start > ReportLimits.MAX_RAW_STRING_CHARS) {
                    fail(LIMIT_EXCEEDED, "a string is longer than ${ReportLimits.MAX_RAW_STRING_CHARS} characters")
                }
            }
            if (j >= text.length) fail(MALFORMED_JSON, "unterminated string")
            val top = keySets.size - 1
            val keys = if (top >= 0) keySets[top] else null
            if (keys != null && expectKey[top]) {
                if (escaped) fail(MALFORMED_JSON, "an object key contains an escape")
                val key = text.substring(start, j)
                if (!keys.add(key)) fail(MALFORMED_JSON, "duplicate object key '${maskInput(key)}'")
                expectKey[top] = false
            } else {
                count()
            }
            i = j + 1
        }

        private fun token() {
            var j = i
            while (j < text.length && text[j] !in STRUCTURE && text[j] !in WHITESPACE) j++
            val length = j - i
            if (length > ReportLimits.MAX_NUMBER_CHARS) {
                fail(LIMIT_EXCEEDED, "a literal is longer than ${ReportLimits.MAX_NUMBER_CHARS} characters")
            }
            val token = text.substring(i, j)
            if (token == "NaN" || token == "Infinity" || token == "-Infinity") {
                fail(NON_FINITE_NUMBER, "number is not finite")
            }
            if (token != "true" && token != "false" && token != "null" && !NUMBER.matches(token)) {
                fail(MALFORMED_JSON, "not a JSON literal")
            }
            count()
            i = j
        }

        private fun count() {
            values++
            if (values > ReportLimits.MAX_TOTAL_VALUES) {
                fail(LIMIT_EXCEEDED, "more than ${ReportLimits.MAX_TOTAL_VALUES} values")
            }
        }

        private fun fail(
            kind: VerifyReportErrorKind,
            message: String,
        ): Nothing = throw VerifyReportFormatException(kind, "", message)
    }
}
