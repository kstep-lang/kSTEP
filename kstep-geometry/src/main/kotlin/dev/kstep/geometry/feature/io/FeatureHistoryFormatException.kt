package dev.kstep.geometry.feature.io

/** Why [FeatureHistoryFormat] rejected a document (ADR-0117). */
enum class FeatureHistoryFormatErrorKind {
    /** The document is longer than [FeatureHistoryFormat.MAX_DOCUMENT_CHARS]; nothing was parsed. */
    TOO_LARGE,

    /** Nesting deeper than [FeatureHistoryFormat.MAX_JSON_DEPTH]. */
    TOO_DEEP,

    /** A count limit (values, array elements, string length, sequence length) was exceeded. */
    LIMIT_EXCEEDED,

    /** Not well-formed JSON, or a duplicate or escaped object key. */
    MALFORMED_JSON,

    /** The `format` marker is missing or not [FeatureHistoryFormat.FORMAT_ID]. */
    UNSUPPORTED_FORMAT,

    /** The `version` is not exactly [FeatureHistoryFormat.VERSION]. */
    UNSUPPORTED_VERSION,

    /** A `kind` discriminator that no built-in table and no registered codec knows. */
    UNKNOWN_KIND,

    /** A required field is absent. */
    MISSING_FIELD,

    /** A field that the object's kind does not define. */
    UNKNOWN_FIELD,

    /** A value of the wrong JSON type (for example a quoted number). */
    WRONG_TYPE,

    /** A number that is not finite (`NaN`, `Infinity`, `1e999`). */
    NON_FINITE_NUMBER,

    /** A well-typed value that a constructor or factory rejected (zero direction, bad tolerance, overflow). */
    INVALID_VALUE,

    /** An external feature or source without a matching [ExternalFeatureCodec] or registry entry. */
    UNREGISTERED_EXTERNAL,

    /** The decoded or supplied sequence fails [dev.kstep.geometry.feature.FeatureRebuilder.validateStructure]. */
    INVALID_FEATURE,
}

/**
 * A feature-history document could not be encoded or decoded. [path] is a JSON-pointer-like location such as
 * `/features/3/edges/selector/left`. The message quotes at most 64 characters of input, with control characters
 * escaped, so it is safe to log.
 */
class FeatureHistoryFormatException(
    val kind: FeatureHistoryFormatErrorKind,
    path: String,
    message: String,
    cause: Throwable? = null,
) : RuntimeException("$kind at '${sanitizePath(path)}': $message", cause) {
    /** The location, with control and non-ASCII characters of input keys escaped. */
    val path: String = sanitizePath(path)
}

private const val MAX_PATH_CHARS = 512

/** Escapes control and non-ASCII characters of an input-derived path and caps its length. */
private fun sanitizePath(path: String): String {
    val sb = StringBuilder()
    for (ch in path.take(MAX_PATH_CHARS)) {
        if (ch.code in 0x20..0x7E) sb.append(ch) else sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
    }
    return sb.toString()
}

internal const val MAX_QUOTED_INPUT_CHARS: Int = 64

/** Quotes untrusted [text] for a message: capped, control and non-ASCII characters escaped. */
internal fun quoteInput(text: String): String {
    val sb = StringBuilder("'")
    for (ch in text.take(MAX_QUOTED_INPUT_CHARS)) {
        if (ch.code in 0x20..0x7E && ch != '\\') {
            sb.append(ch)
        } else {
            sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
        }
    }
    if (text.length > MAX_QUOTED_INPUT_CHARS) sb.append("...")
    return sb.append('\'').toString()
}

/** Escapes control and non-ASCII characters of [text] and caps it at 200 characters, for messages from constructors. */
internal fun sanitizeMessage(text: String): String {
    val sb = StringBuilder()
    for (ch in text.take(200)) {
        if (ch.code in 0x20..0x7E) sb.append(ch) else sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
    }
    return sb.toString()
}
