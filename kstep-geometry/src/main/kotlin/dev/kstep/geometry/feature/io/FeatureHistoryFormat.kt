package dev.kstep.geometry.feature.io

import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.INVALID_FEATURE
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.INVALID_VALUE
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.LIMIT_EXCEEDED
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.MALFORMED_JSON
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.MISSING_FIELD
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNSUPPORTED_FORMAT
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNSUPPORTED_VERSION
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.WRONG_TYPE
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Stores a [FeatureSequence] as JSON text and reads it back (ADR-0117): a parametric feature history that survives the
 * process. The text is deterministic (fixed key order, pretty-printed) and `decode(encode(s)) == s`, bit for bit,
 * including every default value, which is always written out.
 *
 * The decoder treats the text as hostile input: size, nesting, value counts, string lengths, duplicate keys, number
 * syntax and selector depth are bounded before anything is built, and every object is checked against the keys its
 * `kind` defines. It does NOT judge geometric plausibility (coordinate ranges, point counts): that stays with the
 * kernel and [FeatureRebuilder.rebuild]. Format version 1 is the only one; a future version brings its own migrator.
 *
 * External features (sketches) need an [ExternalFeatureCodec] passed to both [encode] and [decode].
 */
object FeatureHistoryFormat {
    /** Value of the `format` marker. */
    const val FORMAT_ID: String = "kstep-feature-history"

    /** The only format version this build reads and writes. */
    const val VERSION: Int = 1

    /** Largest accepted document, in characters; checked before parsing. */
    const val MAX_DOCUMENT_CHARS: Int = 4 * 1024 * 1024

    /** Deepest accepted nesting of `[` and `{` (selector depth 32 plus the surrounding objects). */
    const val MAX_JSON_DEPTH: Int = 64

    /** Largest accepted array. */
    const val MAX_ARRAY_ELEMENTS: Int = 10_000

    /** Largest accepted number of JSON values (strings, containers, commas) in a document. */
    const val MAX_TOTAL_VALUES: Int = 500_000

    /** Longest accepted string, in characters. */
    const val MAX_STRING_CHARS: Int = 256

    private val json = Json { prettyPrint = true }

    /**
     * Writes [sequence] as version-1 JSON.
     *
     * @throws FeatureHistoryFormatException [FeatureHistoryFormatErrorKind.INVALID_FEATURE] if the sequence fails
     *   [FeatureRebuilder.validateStructure], [FeatureHistoryFormatErrorKind.NON_FINITE_NUMBER] for a `NaN` or infinite
     *   value, [FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL] for an external feature no codec stores,
     *   [FeatureHistoryFormatErrorKind.INVALID_VALUE] for a value a codec refuses (for example an unstorable name),
     *   with the `/features/i` path.
     * @throws IllegalArgumentException if [codecs] collide with each other or with a built-in kind.
     */
    fun encode(
        sequence: FeatureSequence,
        codecs: List<ExternalFeatureCodec> = emptyList(),
    ): String {
        val table = CodecTable(codecs)
        try {
            FeatureRebuilder.validateStructure(sequence)
        } catch (e: IllegalArgumentException) {
            throw FeatureHistoryFormatException(INVALID_FEATURE, "/features", sanitizeMessage(e.message.orEmpty()), e)
        }
        val encoder = FeatureEncoder(table)
        val features =
            sequence.features.mapIndexed { index, feature ->
                try {
                    encoder.feature(feature)
                } catch (e: FeatureHistoryFormatException) {
                    throw FeatureHistoryFormatException(e.kind, "/features/$index${e.path}", e.message.orEmpty(), e)
                } catch (e: IllegalArgumentException) {
                    throw FeatureHistoryFormatException(
                        INVALID_VALUE,
                        "/features/$index",
                        sanitizeMessage(e.message.orEmpty()),
                        e,
                    )
                }
            }
        val root =
            buildJsonObject {
                put("format", FORMAT_ID)
                put("version", VERSION)
                put("features", JsonArray(features))
            }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    /**
     * Reads a document written by [encode].
     *
     * @throws FeatureHistoryFormatException for every kind of malformed, hostile or unsupported input; never another
     *   exception type and never a `StackOverflowError`.
     * @throws IllegalArgumentException if [codecs] collide with each other or with a built-in kind.
     */
    fun decode(
        text: String,
        codecs: List<ExternalFeatureCodec> = emptyList(),
    ): FeatureSequence {
        val table = CodecTable(codecs)
        JsonGuard.check(text)
        val root =
            try {
                Json.parseToJsonElement(text)
            } catch (e: SerializationException) {
                throw FeatureHistoryFormatException(MALFORMED_JSON, "", "not valid JSON", e)
            } catch (e: IllegalArgumentException) {
                throw FeatureHistoryFormatException(MALFORMED_JSON, "", "not valid JSON", e)
            }
        val o =
            root as? JsonObject ?: throw FeatureHistoryFormatException(WRONG_TYPE, "", "the document must be an object")
        val r = HistoryValueReader("")
        header(o, r)
        r.requireOnlyKeys(o, "format", "version", "features")
        val array = r.array(o, "features")
        if (array.size > FeatureRebuilder.MAX_SEQUENCE_LENGTH) {
            r.fail(
                LIMIT_EXCEEDED,
                "a sequence may have at most ${FeatureRebuilder.MAX_SEQUENCE_LENGTH} features",
                "features",
            )
        }
        val decoder = FeatureDecoder(table)
        val features = r.objects(o, "features", decoder::feature)
        val sequence = FeatureSequence(features)
        try {
            FeatureRebuilder.validateStructure(sequence)
        } catch (e: IllegalArgumentException) {
            throw FeatureHistoryFormatException(INVALID_FEATURE, "/features", sanitizeMessage(e.message.orEmpty()), e)
        }
        return sequence
    }

    private fun header(
        o: JsonObject,
        r: HistoryValueReader,
    ) {
        val format = o["format"] ?: r.fail(MISSING_FIELD, "missing field 'format'", "format")
        if (format !is JsonPrimitive || format is JsonNull || !format.isString || format.content != FORMAT_ID) {
            r.fail(UNSUPPORTED_FORMAT, "not a $FORMAT_ID document", "format")
        }
        val version = o["version"] ?: r.fail(MISSING_FIELD, "missing field 'version'", "version")
        if (version !is JsonPrimitive ||
            version is JsonNull ||
            version.isString ||
            version.content != VERSION.toString()
        ) {
            r.fail(UNSUPPORTED_VERSION, "only version $VERSION is supported", "version")
        }
    }
}
