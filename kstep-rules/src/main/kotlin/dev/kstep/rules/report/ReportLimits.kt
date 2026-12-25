package dev.kstep.rules.report

/** Size limits of `verify-report/1` (ADR-0196). String lengths count UTF-16 code units. */
object ReportLimits {
    const val MAX_DOCUMENT_BYTES: Int = 8 * 1024 * 1024
    const val MAX_JSON_DEPTH: Int = 32
    const val MAX_TOTAL_VALUES: Int = 500_000
    const val MAX_RESULTS: Int = 10_000
    const val MAX_OUT_OF_SCOPE: Int = 10_000
    const val MAX_INPUTS: Int = 1_000
    const val MAX_PACKAGES: Int = 256

    /** Identifiers, names, `role`, `by`, `edition`, `tool.name`, `tool.version`. */
    const val MAX_ID_CHARS: Int = 256

    /** `domain` and `subject.kind`. */
    const val MAX_KIND_CHARS: Int = 128
    const val MAX_UNIT_CHARS: Int = 32

    /** File paths, model paths and `requirement.source`. */
    const val MAX_PATH_CHARS: Int = 1_024

    /** `reason`, `coverage`, `notice`. */
    const val MAX_TEXT_CHARS: Int = 4_096
    const val MAX_NUMBER_CHARS: Int = 64

    /** A string as written in the document: every character may be a six-character `\uXXXX` escape. */
    internal const val MAX_RAW_STRING_CHARS: Int = 6 * MAX_TEXT_CHARS
}
