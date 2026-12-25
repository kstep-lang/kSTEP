package dev.kstep.rules.report

/** Why a document was rejected. */
enum class VerifyReportErrorKind {
    TOO_LARGE,
    TOO_DEEP,
    LIMIT_EXCEEDED,
    MALFORMED_JSON,
    UNSUPPORTED_SCHEMA,
    MISSING_FIELD,
    WRONG_TYPE,
    NON_FINITE_NUMBER,
    UNKNOWN_VALUE,
    INVALID_VALUE,
    VERDICT_MISMATCH,
}

/**
 * A rejected `verify-report/1` document. [path] is a JSON pointer (empty for the whole document). The message never
 * quotes field contents, and there is deliberately no `cause`: parser messages quote the input.
 */
class VerifyReportFormatException(
    val kind: VerifyReportErrorKind,
    path: String,
    message: String,
) : RuntimeException("verify-report ${kind.name} at '${maskInput(path, MAX_PATH)}': $message") {
    val path: String = maskInput(path, MAX_PATH)

    private companion object {
        const val MAX_PATH = 200
    }
}

/** At most [max] characters of [text], everything outside printable ASCII escaped. */
internal fun maskInput(
    text: String,
    max: Int = 64,
): String {
    val out = StringBuilder()
    for (ch in text.take(max)) {
        if (ch.code in 0x20..0x7E && ch != '\\') {
            out.append(ch)
        } else {
            out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
        }
    }
    if (text.length > max) out.append("...")
    return out.toString()
}
