package dev.kstep.rules.pack

import dev.kstep.rules.report.requireField

private val ID = Regex("[a-z][a-z0-9]*(-[a-z0-9]+)*")
private val EDITION = Regex("[A-Za-z0-9][A-Za-z0-9 .:_+/()-]*")
private val JURISDICTION = Regex("[A-Z]{2}")

// The length is always checked before the pattern.

internal fun requireId(
    field: String,
    value: String,
) = requireField(value.length <= RulePackageLimits.MAX_ID_CHARS && ID.matches(value), field) {
    "must be a lower-case name such as 'a-1' of at most ${RulePackageLimits.MAX_ID_CHARS} characters"
}

internal fun requireEdition(
    field: String,
    value: String,
) = requireField(
    value.length <= RulePackageLimits.MAX_ID_CHARS &&
        EDITION.matches(value) &&
        !value.endsWith(' ') &&
        "  " !in value,
    field,
) { "must be at most ${RulePackageLimits.MAX_ID_CHARS} ASCII characters without double or trailing spaces" }

/** Printable ASCII, not empty, without space at either end. */
internal fun requireKeyCell(
    field: String,
    value: String,
) = requireField(
    value.isNotEmpty() &&
        value.length <= RulePackageLimits.MAX_ID_CHARS &&
        value.all { it.code in 0x20..0x7E } &&
        value.first() != ' ' &&
        value.last() != ' ',
    field,
) { "must be 1 to ${RulePackageLimits.MAX_ID_CHARS} printable ASCII characters without outer spaces" }

internal fun requireJurisdiction(
    field: String,
    value: String,
) = requireField(value.length == 2 && JURISDICTION.matches(value), field) {
    "must be two upper-case letters, or '*' as the only entry"
}
