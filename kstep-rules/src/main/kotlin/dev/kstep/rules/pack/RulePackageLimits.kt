package dev.kstep.rules.pack

/**
 * Size limits of `rule-package/0` (ADR-0201), `rule-skeleton/0` and `rule-values/0` (ADR-0204). String lengths count
 * UTF-16 code units.
 */
object RulePackageLimits {
    const val MAX_DOCUMENT_BYTES: Int = 4 * 1024 * 1024

    /** The format needs a depth of 5. */
    const val MAX_JSON_DEPTH: Int = 8
    const val MAX_TOTAL_VALUES: Int = 250_000
    const val MAX_TABLES: Int = 256
    const val MAX_KEYS: Int = 4
    const val MAX_COLUMNS: Int = 32

    /** Rows of one table. */
    const val MAX_ROWS: Int = 10_000

    /** Plausibility checks of one table of a skeleton. */
    const val MAX_CHECKS: Int = 16

    /** Rules of a skeleton. */
    const val MAX_RULES: Int = 256

    /** Cells of one table of a values file. For a whole file, [MAX_TOTAL_VALUES] or the size can be reached first. */
    const val MAX_CELLS: Int = 20_000

    /** Identifiers, `edition`, key cells and `by`. */
    const val MAX_ID_CHARS: Int = 64
    const val MAX_TITLE_CHARS: Int = 256

    /** `coverage`. */
    const val MAX_TEXT_CHARS: Int = 4_096
    const val MAX_JURISDICTIONS: Int = 64
    const val MAX_SECTORS: Int = 32
    const val MAX_NUMBER_CHARS: Int = 64
    const val MAX_SIGNIFICANT_DIGITS: Int = 15

    /** A string as written in the document: every character may be a six-character `\uXXXX` escape. */
    internal const val MAX_RAW_STRING_CHARS: Int = 6 * MAX_TEXT_CHARS
}
