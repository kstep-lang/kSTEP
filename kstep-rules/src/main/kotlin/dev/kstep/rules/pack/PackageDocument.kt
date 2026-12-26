package dev.kstep.rules.pack

import dev.kstep.rules.json.JsonGuard
import dev.kstep.rules.json.JsonGuardLimits
import dev.kstep.rules.json.JsonProblem
import dev.kstep.rules.json.decodeStrictUtf8
import dev.kstep.rules.pack.RulePackageErrorKind.LIMIT_EXCEEDED
import dev.kstep.rules.pack.RulePackageErrorKind.MALFORMED_JSON
import dev.kstep.rules.pack.RulePackageErrorKind.TOO_LARGE
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The three document formats of this package. [quotes]: whether a message may name what it found in the input. It
 * may not for skeletons and values, which hold or describe data that stays with the customer (ADR-0204).
 */
internal enum class PackageDocument(
    val label: String,
    val quotes: Boolean,
) {
    PACKAGE("rule package", true),
    SKELETON("rule skeleton", false),
    VALUES("rule values", false),
}

/** Size, UTF-8, guard, parser, root object: the common front of all three formats. */
internal fun openDocument(
    bytes: ByteArray,
    document: PackageDocument,
): PackageValueReader {
    fun refuse(
        kind: RulePackageErrorKind,
        message: String,
    ): Nothing = throw RulePackageException(kind, "", message, document)

    if (bytes.size > RulePackageLimits.MAX_DOCUMENT_BYTES) {
        refuse(TOO_LARGE, "document has more than ${RulePackageLimits.MAX_DOCUMENT_BYTES} bytes")
    }
    val text = decodeStrictUtf8(bytes) ?: refuse(MALFORMED_JSON, "not valid UTF-8")
    val limits =
        JsonGuardLimits(
            depth = RulePackageLimits.MAX_JSON_DEPTH,
            totalValues = RulePackageLimits.MAX_TOTAL_VALUES,
            rawStringChars = RulePackageLimits.MAX_RAW_STRING_CHARS,
            numberChars = RulePackageLimits.MAX_NUMBER_CHARS,
            quoteKeys = document.quotes,
        )
    JsonGuard.check(text, limits) { problem, message ->
        val kind =
            when (problem) {
                JsonProblem.TOO_DEEP -> RulePackageErrorKind.TOO_DEEP
                JsonProblem.LIMIT_EXCEEDED -> LIMIT_EXCEEDED
                JsonProblem.MALFORMED -> MALFORMED_JSON
                JsonProblem.NON_FINITE -> RulePackageErrorKind.NON_FINITE_NUMBER
            }
        refuse(kind, message)
    }
    val root =
        try {
            Json.parseToJsonElement(text)
        } catch (_: SerializationException) {
            // No cause and no parser message: both quote the input.
            refuse(MALFORMED_JSON, "not a JSON document")
        }
    val o = root as? JsonObject ?: refuse(WRONG_TYPE, "the document must be an object")
    return PackageValueReader(o, "", document)
}
