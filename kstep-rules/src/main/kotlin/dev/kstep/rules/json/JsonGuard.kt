package dev.kstep.rules.json

import dev.kstep.rules.report.maskInput
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** What the guard found. Each format maps this to its own error kind. */
internal enum class JsonProblem {
    TOO_DEEP,
    LIMIT_EXCEEDED,
    MALFORMED,
    NON_FINITE,
}

internal class JsonGuardLimits(
    val depth: Int,
    val totalValues: Int,
    val rawStringChars: Int,
    val numberChars: Int,
    /** Whether the message for a duplicate object key quotes the key. */
    val quoteKeys: Boolean = true,
)

/**
 * One linear pass over a document BEFORE the JSON parser runs: nesting depth, number of values, string length,
 * duplicate or escaped object keys, raw control characters and unquoted tokens. A copy of the guard of
 * `kstep-geometry` (ADR-0117), not a dependency on it, with three additions: every unquoted token must be `true`,
 * `false`, `null` or a JSON number (the parser accepts other literals, also in fields a reader ignores), strings
 * must not contain raw control characters, and the string limit applies to the escaped form. Shared by the
 * formats of this module (ADR-0201).
 */
internal object JsonGuard {
    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    private const val STRUCTURE = "{}[]:,\""
    private const val WHITESPACE = " \t\r\n"

    /**
     * Calls [refuse] (which throws) at the first problem. The message quotes nothing but a duplicate key, and that
     * only if [JsonGuardLimits.quoteKeys] is set.
     */
    fun check(
        text: String,
        limits: JsonGuardLimits,
        refuse: (JsonProblem, String) -> Nothing,
    ) {
        Scan(text, limits, refuse).run()
    }

    private class Scan(
        private val text: String,
        private val limits: JsonGuardLimits,
        private val refuse: (JsonProblem, String) -> Nothing,
    ) {
        // One entry per open container: null for an array, the key set for an object.
        private val keySets = ArrayList<HashSet<String>?>()
        private val expectKey = BooleanArray(limits.depth)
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
            if (keySets.size >= limits.depth) {
                refuse(JsonProblem.TOO_DEEP, "nesting is deeper than ${limits.depth} levels")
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
                if (text[j] < ' ') refuse(JsonProblem.MALFORMED, "a string contains a raw control character")
                if (text[j] == '\\') {
                    escaped = true
                    j++
                    if (j < text.length && text[j] < ' ') {
                        refuse(JsonProblem.MALFORMED, "a string contains a raw control character")
                    }
                }
                j++
                if (j - start > limits.rawStringChars) {
                    refuse(JsonProblem.LIMIT_EXCEEDED, "a string is longer than ${limits.rawStringChars} characters")
                }
            }
            if (j >= text.length) refuse(JsonProblem.MALFORMED, "unterminated string")
            val top = keySets.size - 1
            val keys = if (top >= 0) keySets[top] else null
            if (keys != null && expectKey[top]) {
                if (escaped) refuse(JsonProblem.MALFORMED, "an object key contains an escape")
                val key = text.substring(start, j)
                if (!keys.add(key)) duplicate(key)
                expectKey[top] = false
            } else {
                count()
            }
            i = j + 1
        }

        private fun duplicate(key: String): Nothing {
            val quote = if (limits.quoteKeys) " '${maskInput(key)}'" else ""
            refuse(JsonProblem.MALFORMED, "duplicate object key$quote")
        }

        private fun token() {
            var j = i
            while (j < text.length && text[j] !in STRUCTURE && text[j] !in WHITESPACE) j++
            val length = j - i
            if (length > limits.numberChars) {
                refuse(JsonProblem.LIMIT_EXCEEDED, "a literal is longer than ${limits.numberChars} characters")
            }
            val token = text.substring(i, j)
            if (token == "NaN" || token == "Infinity" || token == "-Infinity") {
                refuse(JsonProblem.NON_FINITE, "number is not finite")
            }
            if (token != "true" && token != "false" && token != "null" && !NUMBER.matches(token)) {
                refuse(JsonProblem.MALFORMED, "not a JSON literal")
            }
            count()
            i = j
        }

        private fun count() {
            values++
            if (values > limits.totalValues) {
                refuse(JsonProblem.LIMIT_EXCEEDED, "more than ${limits.totalValues} values")
            }
        }
    }
}

/** [bytes] as strict UTF-8, or null if they are not valid UTF-8. A byte order mark stays in the result. */
internal fun decodeStrictUtf8(bytes: ByteArray): String? =
    try {
        Charsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
