package dev.kstep.geometry.feature.io

import dev.kstep.geometry.BsplineKnots
import dev.kstep.geometry.RevolveAxisSpec
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.INVALID_VALUE
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.LIMIT_EXCEEDED
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.MISSING_FIELD
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.NON_FINITE_NUMBER
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNKNOWN_FIELD
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.WRONG_TYPE
import dev.kstep.geometry.select.Point3
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Strict, path-tracking access to the fields of a decoded JSON object (ADR-0117). Every method throws a
 * [FeatureHistoryFormatException] with the path of the offending field. Unlike `JsonPrimitive.doubleOrNull` and
 * friends, these methods refuse quoted values, hexadecimal or suffixed literals, `NaN`/`Infinity` and numbers that
 * overflow, so a stored document can never smuggle in a value the format does not define.
 *
 * A reader is bound to ONE object's [path]; descend with [at].
 */
class HistoryValueReader internal constructor(
    /** The location of the object this reader is bound to, for example `/features/3`. */
    val path: String,
) {
    /** A reader for the child object under [key]. */
    fun at(key: String): HistoryValueReader = HistoryValueReader("$path/$key")

    /** A reader for the array element [index]. */
    fun at(index: Int): HistoryValueReader = HistoryValueReader("$path/$index")

    /** Throws a [FeatureHistoryFormatException] located at [key] of this object (or at the object if `null`). */
    fun fail(
        kind: FeatureHistoryFormatErrorKind,
        message: String,
        key: String? = null,
    ): Nothing = throw FeatureHistoryFormatException(kind, if (key == null) path else "$path/$key", message)

    /** Runs [block]; an `IllegalArgumentException` from a constructor or factory becomes [INVALID_VALUE] at [key]. */
    fun <T> guard(
        key: String? = null,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: IllegalArgumentException) {
            fail(INVALID_VALUE, sanitizeMessage(e.message.orEmpty()), key)
        }

    /** Rejects every key of [o] that is not in [allowed]; `kind` is always allowed. */
    fun requireOnlyKeys(
        o: JsonObject,
        vararg allowed: String,
    ) {
        for (key in o.keys) {
            if (key != "kind" && key !in allowed) fail(UNKNOWN_FIELD, "unknown field ${quoteInput(key)}", key)
        }
    }

    private fun element(
        o: JsonObject,
        key: String,
    ): JsonElement = o[key] ?: fail(MISSING_FIELD, "missing field '$key'", key)

    private fun literal(
        e: JsonElement,
        path: String,
        what: String,
    ): String {
        if (e !is JsonPrimitive || e is JsonNull || e.isString) {
            throw FeatureHistoryFormatException(WRONG_TYPE, path, "must be $what")
        }
        return e.content
    }

    private fun doubleOf(
        e: JsonElement,
        at: String,
    ): Double {
        val text = literal(e, at, "an unquoted number")
        if (text == "NaN" || text == "Infinity" || text == "-Infinity") {
            throw FeatureHistoryFormatException(NON_FINITE_NUMBER, at, "number is not finite")
        }
        if (text.length > MAX_NUMBER_CHARS || !NUMBER.matches(text)) {
            throw FeatureHistoryFormatException(WRONG_TYPE, at, "must be a number")
        }
        val value = text.toDouble()
        if (!value.isFinite()) throw FeatureHistoryFormatException(NON_FINITE_NUMBER, at, "number is not finite")
        return value
    }

    private fun intOf(
        e: JsonElement,
        at: String,
    ): Int {
        val text = literal(e, at, "an unquoted integer")
        if (text.length > MAX_INT_CHARS || !INTEGER.matches(text)) {
            throw FeatureHistoryFormatException(WRONG_TYPE, at, "must be an integer")
        }
        return text.toIntOrNull()
            ?: throw FeatureHistoryFormatException(INVALID_VALUE, at, "integer does not fit an Int")
    }

    /** A finite JSON number. */
    fun double(
        o: JsonObject,
        key: String,
    ): Double = doubleOf(element(o, key), "$path/$key")

    /** An integer literal that fits an `Int`. */
    fun int(
        o: JsonObject,
        key: String,
    ): Int = intOf(element(o, key), "$path/$key")

    /** `true` or `false`, unquoted. */
    fun boolean(
        o: JsonObject,
        key: String,
    ): Boolean =
        when (literal(element(o, key), "$path/$key", "true or false")) {
            "true" -> true
            "false" -> false
            else -> fail(WRONG_TYPE, "'$key' must be true or false", key)
        }

    /** A string of at most [FeatureHistoryFormat.MAX_STRING_CHARS] characters. */
    fun string(
        o: JsonObject,
        key: String,
    ): String {
        val e = element(o, key)
        if (e !is JsonPrimitive || e is JsonNull || !e.isString) fail(WRONG_TYPE, "'$key' must be a string", key)
        if (e.content.length > FeatureHistoryFormat.MAX_STRING_CHARS) fail(LIMIT_EXCEEDED, "'$key' is too long", key)
        return e.content
    }

    /** A nested object. */
    fun obj(
        o: JsonObject,
        key: String,
    ): JsonObject = element(o, key) as? JsonObject ?: fail(WRONG_TYPE, "'$key' must be an object", key)

    /** An array of at most [FeatureHistoryFormat.MAX_ARRAY_ELEMENTS] elements. */
    fun array(
        o: JsonObject,
        key: String,
    ): JsonArray {
        val a = element(o, key) as? JsonArray ?: fail(WRONG_TYPE, "'$key' must be an array", key)
        if (a.size > FeatureHistoryFormat.MAX_ARRAY_ELEMENTS) fail(LIMIT_EXCEEDED, "'$key' has too many elements", key)
        return a
    }

    /** `true` if [key] is present and an explicit `null`; a missing key is an error (optional fields are written as null). */
    fun isNull(
        o: JsonObject,
        key: String,
    ): Boolean = element(o, key) is JsonNull

    /** An `Int` or an explicit `null`. */
    fun intOrNull(
        o: JsonObject,
        key: String,
    ): Int? = if (isNull(o, key)) null else int(o, key)

    /** A `Double` or an explicit `null`. */
    fun doubleOrNull(
        o: JsonObject,
        key: String,
    ): Double? = if (isNull(o, key)) null else double(o, key)

    /** An object or an explicit `null`. */
    fun objOrNull(
        o: JsonObject,
        key: String,
    ): JsonObject? = if (isNull(o, key)) null else obj(o, key)

    /** Decodes every element of the array [key], which must hold objects, with [decode] and the element's reader. */
    fun <T> objects(
        o: JsonObject,
        key: String,
        decode: (JsonObject, HistoryValueReader) -> T,
    ): List<T> {
        val a = array(o, key)
        val child = at(key)
        return a.mapIndexed { i, e ->
            val obj = e as? JsonObject ?: child.fail(WRONG_TYPE, "element must be an object", i.toString())
            decode(obj, child.at(i))
        }
    }

    /** The array [key] as `Int`s. */
    fun ints(
        o: JsonObject,
        key: String,
    ): List<Int> = array(o, key).mapIndexed { i, e -> intOf(e, "$path/$key/$i") }

    /** The array [key] as finite `Double`s. */
    fun doubles(
        o: JsonObject,
        key: String,
    ): List<Double> = array(o, key).mapIndexed { i, e -> doubleOf(e, "$path/$key/$i") }

    private fun rows(
        o: JsonObject,
        key: String,
    ): List<JsonArray> =
        array(o, key).mapIndexed { i, row ->
            val a = row as? JsonArray ?: fail(WRONG_TYPE, "element must be an array", "$key/$i")
            if (a.size >
                FeatureHistoryFormat.MAX_ARRAY_ELEMENTS
            ) {
                fail(LIMIT_EXCEEDED, "'$key/$i' has too many elements", "$key/$i")
            }
            a
        }

    /** The array of arrays [key] as rows of `Double`s (ADR-0182). */
    fun doubleRows(
        o: JsonObject,
        key: String,
    ): List<List<Double>> =
        rows(o, key).mapIndexed { i, row -> row.mapIndexed { j, e -> doubleOf(e, "$path/$key/$i/$j") } }

    /** The array of arrays [key] as rows of [Point3] objects (ADR-0182). */
    fun point3Rows(
        o: JsonObject,
        key: String,
    ): List<List<Point3>> =
        rows(o, key).mapIndexed { i, row ->
            row.mapIndexed { j, e ->
                val po = e as? JsonObject ?: fail(WRONG_TYPE, "element must be an object", "$key/$i/$j")
                ValueDecoder.point3(po, at(key).at(i).at(j))
            }
        }

    /** [BsplineKnots] stored under [key] (`values` and `multiplicities`) or an explicit `null` (ADR-0182). */
    fun knotsOrNull(
        o: JsonObject,
        key: String,
    ): BsplineKnots? {
        val ko = objOrNull(o, key) ?: return null
        val r = at(key)
        r.requireOnlyKeys(ko, "values", "multiplicities")
        return BsplineKnots(r.doubles(ko, "values"), r.ints(ko, "multiplicities"))
    }

    /** A [RevolveAxisSpec] stored under [key]. */
    fun revolveAxis(
        o: JsonObject,
        key: String,
    ): RevolveAxisSpec = ValueDecoder.revolveAxis(obj(o, key), at(key))

    /** A [SweepPath] stored under [key]. */
    fun sweepPath(
        o: JsonObject,
        key: String,
    ): SweepPath = ValueDecoder.sweepPath(obj(o, key), at(key))

    private companion object {
        const val MAX_NUMBER_CHARS = 32
        const val MAX_INT_CHARS = 11
        val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
        val INTEGER = Regex("-?(0|[1-9][0-9]*)")
    }
}
