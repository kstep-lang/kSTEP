package dev.kstep.rules.report

import dev.kstep.rules.report.VerifyReportErrorKind.INVALID_VALUE
import dev.kstep.rules.report.VerifyReportErrorKind.LIMIT_EXCEEDED
import dev.kstep.rules.report.VerifyReportErrorKind.MISSING_FIELD
import dev.kstep.rules.report.VerifyReportErrorKind.NON_FINITE_NUMBER
import dev.kstep.rules.report.VerifyReportErrorKind.UNKNOWN_VALUE
import dev.kstep.rules.report.VerifyReportErrorKind.WRONG_TYPE
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.DateTimeException
import java.time.LocalDate

/**
 * Strict, path-tracking access to one decoded JSON object (pattern of `HistoryValueReader`). An optional field may
 * be absent but never `null`; quoted numbers and booleans are refused. Unknown fields are not looked at.
 */
internal class ReportValueReader(
    private val json: JsonObject,
    val path: String,
) {
    fun fail(
        kind: VerifyReportErrorKind,
        message: String,
        key: String? = null,
    ): Nothing = throw VerifyReportFormatException(kind, if (key == null) path else "$path/$key", message)

    /** Runs [block]; a rejected constructor argument becomes [INVALID_VALUE] at the field. */
    fun <T> guard(block: () -> T): T =
        try {
            block()
        } catch (e: InvalidFieldException) {
            fail(INVALID_VALUE, e.message.orEmpty(), e.field)
        }

    fun has(key: String): Boolean = key in json

    private fun element(key: String): JsonElement = json[key] ?: fail(MISSING_FIELD, "missing field '$key'", key)

    fun string(key: String): String {
        val e = element(key)
        if (e !is JsonPrimitive || e is JsonNull || !e.isString) fail(WRONG_TYPE, "'$key' must be a string", key)
        return e.content
    }

    fun optionalString(key: String): String? = if (has(key)) string(key) else null

    private fun literal(
        key: String,
        what: String,
    ): String {
        val e = element(key)
        if (e !is JsonPrimitive || e is JsonNull || e.isString) fail(WRONG_TYPE, "'$key' must be $what", key)
        return e.content
    }

    fun finiteDouble(key: String): Double {
        val value = literal(key, "an unquoted number").toDoubleOrNull() ?: fail(WRONG_TYPE, "must be a number", key)
        if (!value.isFinite()) fail(NON_FINITE_NUMBER, "number is not finite", key)
        return value
    }

    fun positiveInt(key: String): Int {
        val text = literal(key, "an unquoted integer")
        if (!INTEGER.matches(text)) fail(WRONG_TYPE, "'$key' must be an integer", key)
        val value = text.toIntOrNull() ?: fail(INVALID_VALUE, "'$key' is out of range", key)
        if (value < 1) fail(INVALID_VALUE, "'$key' must be at least 1", key)
        return value
    }

    fun boolean(key: String): Boolean =
        when (literal(key, "true or false")) {
            "true" -> true
            "false" -> false
            else -> fail(WRONG_TYPE, "'$key' must be true or false", key)
        }

    fun date(key: String): LocalDate {
        val text = string(key)
        if (!DATE.matches(text)) fail(INVALID_VALUE, "'$key' must be a date YYYY-MM-DD", key)
        return try {
            LocalDate.parse(text)
        } catch (_: DateTimeException) {
            fail(INVALID_VALUE, "'$key' is not a calendar day", key)
        }
    }

    fun optionalDate(key: String): LocalDate? = if (has(key)) date(key) else null

    /** One of [entries] by its identifier; anything else is [UNKNOWN_VALUE]. */
    fun <T> oneOf(
        key: String,
        entries: List<T>,
        id: (T) -> String,
    ): T {
        val text = string(key)
        return entries.firstOrNull { id(it) == text }
            ?: fail(UNKNOWN_VALUE, "unknown value '${maskInput(text)}' for '$key'", key)
    }

    fun child(key: String): ReportValueReader {
        val o = element(key) as? JsonObject ?: fail(WRONG_TYPE, "'$key' must be an object", key)
        return ReportValueReader(o, "$path/$key")
    }

    fun optionalChild(key: String): ReportValueReader? = if (has(key)) child(key) else null

    /** Decodes the objects of the array [key], at most [max] of them. */
    fun <T> objects(
        key: String,
        max: Int,
        decode: (ReportValueReader) -> T,
    ): List<T> {
        val a = element(key) as? JsonArray ?: fail(WRONG_TYPE, "'$key' must be an array", key)
        if (a.size > max) fail(LIMIT_EXCEEDED, "'$key' has more than $max elements", key)
        return a.mapIndexed { i, e ->
            val o = e as? JsonObject ?: fail(WRONG_TYPE, "element must be an object", "$key/$i")
            decode(ReportValueReader(o, "$path/$key/$i"))
        }
    }

    private companion object {
        val INTEGER = Regex("-?(0|[1-9][0-9]*)")
        val DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    }
}
