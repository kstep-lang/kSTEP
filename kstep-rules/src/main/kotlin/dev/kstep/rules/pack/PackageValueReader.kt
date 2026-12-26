package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.LIMIT_EXCEEDED
import dev.kstep.rules.pack.RulePackageErrorKind.MISSING_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.NON_FINITE_NUMBER
import dev.kstep.rules.pack.RulePackageErrorKind.UNKNOWN_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import dev.kstep.rules.report.InvalidFieldException
import dev.kstep.rules.report.parseReportDay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import kotlin.math.abs

/**
 * Strict, path-tracking access to one decoded JSON object of a rule package, skeleton or values file. An optional
 * field may be absent but never `null`; quoted numbers are refused; [only] refuses unknown fields. Every key passed to
 * this class comes from the code, except in the rows of `rule-package/0`.
 */
internal class PackageValueReader(
    private val json: JsonObject,
    val path: String,
    val document: PackageDocument,
) {
    fun fail(
        kind: RulePackageErrorKind,
        message: String,
        key: String? = null,
    ): Nothing = throw RulePackageException(kind, if (key == null) path else "$path/$key", message, document)

    /** Runs [block]; a rejected value becomes [INVALID_VALUE] at its field. */
    fun <T> guard(block: () -> T): T =
        try {
            block()
        } catch (e: InvalidFieldException) {
            fail(INVALID_VALUE, e.message.orEmpty(), e.field)
        }

    /** Refuses every field outside [allowed]. The path points at this object; only a package quotes the name. */
    fun only(allowed: Set<String>) {
        val unknown = json.keys.firstOrNull { it !in allowed } ?: return
        fail(UNKNOWN_FIELD, if (document.quotes) "unknown field '${quoted(unknown)}'" else "unknown field")
    }

    fun has(key: String): Boolean = key in json

    /** The required object [key]. */
    fun child(key: String): PackageValueReader {
        val o = element(key) as? JsonObject ?: fail(WRONG_TYPE, "must be an object", key)
        return PackageValueReader(o, "$path/$key", document)
    }

    /** A string of [options]; the message does not quote what was found. */
    fun <T : Any> choice(
        key: String,
        options: Map<String, T>,
    ): T = options[string(key)] ?: fail(INVALID_VALUE, "unknown $key", key)

    private fun element(key: String): JsonElement = json[key] ?: fail(MISSING_FIELD, "missing field '$key'", key)

    fun string(key: String): String = stringOf(element(key), key)

    fun optionalString(key: String): String? = if (key in json) string(key) else null

    private fun stringOf(
        e: JsonElement,
        at: String,
    ): String {
        if (e !is JsonPrimitive || e is JsonNull || !e.isString) fail(WRONG_TYPE, "must be a string", at)
        return e.content
    }

    fun date(key: String): LocalDate =
        parseReportDay(string(key)) ?: fail(INVALID_VALUE, "must be a calendar day YYYY-MM-DD", key)

    fun optionalDate(key: String): LocalDate? = if (key in json) date(key) else null

    /**
     * An unquoted, finite number: zero, or a magnitude from 1e-100 to 1e100, with at most 15 significant digits
     * (more would be rounded silently). `-0` becomes `0`.
     */
    fun number(key: String): Double {
        val e = element(key)
        if (e !is JsonPrimitive || e is JsonNull || e.isString) fail(WRONG_TYPE, "must be an unquoted number", key)
        val value = e.content.toDoubleOrNull() ?: fail(WRONG_TYPE, "must be a number", key)
        if (!value.isFinite()) fail(NON_FINITE_NUMBER, "number is not finite", key)
        // Counted on the text: a number that underflows to 0.0 still has digits.
        val digits =
            e.content
                .substringBefore('e')
                .substringBefore('E')
                .filter { it in '0'..'9' }
                .trim('0')
        if (digits.isEmpty()) return 0.0
        if (digits.length > RulePackageLimits.MAX_SIGNIFICANT_DIGITS) {
            fail(
                INVALID_VALUE,
                "has more than ${RulePackageLimits.MAX_SIGNIFICANT_DIGITS} significant digits",
                key,
            )
        }
        if (abs(value) < MIN_MAGNITUDE || abs(value) > MAX_MAGNITUDE) {
            fail(INVALID_VALUE, "the magnitude must be from 1e-100 to 1e100", key)
        }
        return value
    }

    private fun array(
        key: String,
        max: Int,
    ): JsonArray {
        val a = element(key) as? JsonArray ?: fail(WRONG_TYPE, "must be an array", key)
        if (a.size > max) fail(LIMIT_EXCEEDED, "has more than $max elements", key)
        if (a.isEmpty()) fail(INVALID_VALUE, "must not be empty", key)
        return a
    }

    /** At least one and at most [max] different strings. */
    fun strings(
        key: String,
        max: Int,
    ): List<String> {
        val seen = LinkedHashSet<String>()
        array(key, max).forEachIndexed { i, e ->
            if (!seen.add(stringOf(e, "$key/$i"))) fail(DUPLICATE, "the entry occurs twice", "$key/$i")
        }
        return seen.toList()
    }

    /** Exactly [count] strings; repeats are allowed (key cells). */
    fun keyCells(
        key: String,
        count: Int,
    ): List<String> = cellsOf(element(key), key, count)

    /** At least one and at most [max] arrays of exactly [count] strings. */
    fun keyRows(
        key: String,
        max: Int,
        count: Int,
    ): List<List<String>> = array(key, max).mapIndexed { i, e -> cellsOf(e, "$key/$i", count) }

    private fun cellsOf(
        e: JsonElement,
        at: String,
        count: Int,
    ): List<String> {
        val a = e as? JsonArray ?: fail(WRONG_TYPE, "must be an array", at)
        if (a.size != count) fail(INVALID_VALUE, "must have exactly $count elements", at)
        return a.mapIndexed { i, cell -> stringOf(cell, "$at/$i") }
    }

    /** Decodes the objects of the array [key], at least one and at most [max]. The count is checked first. */
    fun <T> objects(
        key: String,
        max: Int,
        decode: (PackageValueReader) -> T,
    ): List<T> =
        array(key, max).mapIndexed { i, e ->
            val o = e as? JsonObject ?: fail(WRONG_TYPE, "element must be an object", "$key/$i")
            decode(PackageValueReader(o, "$path/$key/$i", document))
        }

    private companion object {
        const val MIN_MAGNITUDE = 1e-100
        const val MAX_MAGNITUDE = 1e100
    }
}
