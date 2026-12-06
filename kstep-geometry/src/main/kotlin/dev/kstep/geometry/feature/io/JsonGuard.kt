package dev.kstep.geometry.feature.io

import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.LIMIT_EXCEEDED
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.MALFORMED_JSON
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.TOO_DEEP
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.TOO_LARGE

/**
 * One linear pass over a JSON document BEFORE the real parser runs (ADR-0117): length, nesting depth, number of values,
 * string length, and duplicate or escaped object keys. The JSON parser recurses on nesting and keeps the last of two
 * equal keys, so both must be settled first. Allocates only a stack bounded by [FeatureHistoryFormat.MAX_JSON_DEPTH]
 * and the key set of the object currently open at each level.
 */
internal object JsonGuard {
    fun check(text: String) {
        if (text.length > FeatureHistoryFormat.MAX_DOCUMENT_CHARS) {
            throw FeatureHistoryFormatException(
                TOO_LARGE,
                "",
                "document has more than ${FeatureHistoryFormat.MAX_DOCUMENT_CHARS} characters",
            )
        }
        // One entry per open container: null for an array, the key set for an object.
        val keySets = ArrayList<HashSet<String>?>()
        val expectKey = BooleanArray(FeatureHistoryFormat.MAX_JSON_DEPTH + 1)
        var values = 0
        var i = 0
        val n = text.length
        while (i < n) {
            if (values > FeatureHistoryFormat.MAX_TOTAL_VALUES) {
                throw FeatureHistoryFormatException(
                    LIMIT_EXCEEDED,
                    "",
                    "more than ${FeatureHistoryFormat.MAX_TOTAL_VALUES} values",
                )
            }
            when (val c = text[i]) {
                '"' -> {
                    val start = i + 1
                    var j = start
                    var escaped = false
                    while (j < n && text[j] != '"') {
                        if (text[j] == '\\') {
                            escaped = true
                            j++
                        }
                        j++
                    }
                    if (j >= n) throw FeatureHistoryFormatException(MALFORMED_JSON, "", "unterminated string")
                    if (j - start > FeatureHistoryFormat.MAX_STRING_CHARS) {
                        throw FeatureHistoryFormatException(
                            LIMIT_EXCEEDED,
                            "",
                            "a string is longer than ${FeatureHistoryFormat.MAX_STRING_CHARS} characters",
                        )
                    }
                    val top = keySets.size - 1
                    if (top >= 0 && keySets[top] != null && expectKey[top]) {
                        if (escaped) {
                            throw FeatureHistoryFormatException(MALFORMED_JSON, "", "an object key contains an escape")
                        }
                        val key = text.substring(start, j)
                        if (!keySets[top]!!.add(key)) {
                            throw FeatureHistoryFormatException(
                                MALFORMED_JSON,
                                "",
                                "duplicate object key ${quoteInput(key)}",
                            )
                        }
                        expectKey[top] = false
                    }
                    values++
                    i = j + 1
                    continue
                }
                '{', '[' -> {
                    if (keySets.size >= FeatureHistoryFormat.MAX_JSON_DEPTH) {
                        throw FeatureHistoryFormatException(
                            TOO_DEEP,
                            "",
                            "nesting is deeper than ${FeatureHistoryFormat.MAX_JSON_DEPTH} levels",
                        )
                    }
                    keySets.add(if (c == '{') HashSet() else null)
                    expectKey[keySets.size - 1] = c == '{'
                    values++
                }
                '}', ']' -> if (keySets.isNotEmpty()) keySets.removeAt(keySets.size - 1)
                ',' -> {
                    val top = keySets.size - 1
                    if (top >= 0 && keySets[top] != null) expectKey[top] = true
                    values++
                }
                else -> Unit
            }
            i++
        }
    }
}
