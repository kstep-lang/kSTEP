package dev.kstep.rules.pack

import dev.kstep.rules.report.maskInput

/** Why a rule package was rejected. Several kinds share one [code]. */
enum class RulePackageErrorKind(
    val code: String,
) {
    /** Absolute, `..`, `\`, `:`, device name, link or escape from the folder. */
    PATH_REFUSED("KSTEP-N-001"),

    /** Missing, a folder, not a regular file or an I/O error. */
    FILE_NOT_USABLE("KSTEP-N-002"),
    TOO_LARGE("KSTEP-N-003"),
    TOO_DEEP("KSTEP-N-003"),
    LIMIT_EXCEEDED("KSTEP-N-003"),

    /** Also invalid UTF-8 and duplicate or escaped keys. */
    MALFORMED_JSON("KSTEP-N-004"),
    UNSUPPORTED_SCHEMA("KSTEP-N-005"),
    MISSING_FIELD("KSTEP-N-006"),
    UNKNOWN_FIELD("KSTEP-N-006"),
    WRONG_TYPE("KSTEP-N-006"),
    NON_FINITE_NUMBER("KSTEP-N-006"),
    INVALID_VALUE("KSTEP-N-006"),
    DUPLICATE("KSTEP-N-006"),

    /** A values file that does not belong to the skeleton (`rule-values/0`, ADR-0204). */
    SKELETON_MISMATCH("KSTEP-N-014"),
}

/**
 * A rejected rule package, skeleton or values file. [path] is a JSON pointer into the document (empty for the whole
 * document or a file problem). The message never quotes field contents or file paths, and there is deliberately no
 * `cause`: parser and I/O messages quote them. For `rule-package/0` only, unknown field names, unknown units and
 * duplicate keys are quoted, masked and short; for skeletons and values nothing from the input is quoted (ADR-0204).
 */
class RulePackageException internal constructor(
    val kind: RulePackageErrorKind,
    path: String,
    message: String,
    document: PackageDocument = PackageDocument.PACKAGE,
) : RuntimeException(
        "${kind.code} ${document.label} ${kind.name} at '${maskInput(path, MAX_PATH)}': ${message.take(MAX_DETAIL)}",
    ) {
    /** Same as [kind]`.code`. */
    val code: String get() = kind.code
    val path: String = maskInput(path, MAX_PATH)

    private companion object {
        // maskInput appends "..." to a cut path, so [path] has at most 200 characters.
        const val MAX_PATH = 197
        const val MAX_DETAIL = 130
    }
}

/** An unknown name from the document, safe to quote: at most 64 printable ASCII characters. */
internal fun quoted(text: String): String = maskInput(text).take(RulePackageLimits.MAX_ID_CHARS)
