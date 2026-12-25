package dev.kstep.mcp.tools

import dev.kstep.mcp.ToolInputException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The `values` of `set_parameters` (ADR-0193). Only what has to be bounded before it is transported is checked here:
 * object shape, count, key length and a finite JSON number. Key form, unknown names, Int type and range are checked by
 * the script host in the worker; `kstep-mcp` has no dependency on it (ADR-0024). The limits repeat those of the host.
 */

internal const val MAX_PARAMETER_OVERRIDES = 512
internal const val MAX_PARAMETER_KEY_CHARS = 265
private const val MAX_NUMBER_CHARS = 64

private const val CODE_TYPE = "KSTEP-P-002"
private const val CODE_LIMIT = "KSTEP-P-004"

/** Linear: the grammar of a JSON number. */
private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

internal class ParameterInputException(
    val code: String,
    message: String,
    val parameter: String?,
) : RuntimeException(message)

/** [text] cut to [max] characters, everything but printable ASCII replaced by `?`. */
internal fun plainText(
    text: String,
    max: Int,
): String = text.take(max).map { if (it in ' '..'~') it else '?' }.joinToString("")

/**
 * The overrides of one call, in sorted key order. Checked in this order: count, key length, number; the first offending
 * key in sorted order is reported, like the host does.
 */
internal fun parseParameterValues(element: JsonElement?): Map<String, Double> {
    val values =
        element as? JsonObject ?: throw ToolInputException("values must be an object of parameter keys and numbers")
    if (values.isEmpty()) throw ToolInputException("values must not be empty")
    if (values.size > MAX_PARAMETER_OVERRIDES) {
        throw ParameterInputException(
            CODE_LIMIT,
            "at most $MAX_PARAMETER_OVERRIDES parameter overrides are allowed, got ${values.size}",
            null,
        )
    }
    values.keys.filter { it.length > MAX_PARAMETER_KEY_CHARS }.minOrNull()?.let {
        throw keyError(CODE_LIMIT, it, "a parameter key has at most $MAX_PARAMETER_KEY_CHARS characters")
    }
    val result = LinkedHashMap<String, Double>()
    for (key in values.keys.sorted()) {
        result[key] = finiteValue(values.getValue(key))
            ?: throw keyError(CODE_TYPE, key, "the value must be a finite JSON number")
    }
    return result
}

private fun finiteValue(element: JsonElement): Double? {
    val p = element as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    val literal = p.content
    if (literal.length > MAX_NUMBER_CHARS || !NUMBER.matches(literal)) return null
    return literal.toDouble().takeIf { it.isFinite() }
}

private fun keyError(
    code: String,
    key: String,
    problem: String,
) = ParameterInputException(
    code,
    "parameter '${plainText(key, SHOWN_KEY_CHARS)}': $problem",
    plainText(key, MAX_PARAMETER_KEY_CHARS),
)

private const val SHOWN_KEY_CHARS = 64
