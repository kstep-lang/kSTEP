package dev.kstep.rules.report

import java.time.LocalDate

/**
 * A rejected value of one field. The message never contains the value: it ends up in error messages and logs.
 * [field] is the JSON key, so that the reader can point at it.
 */
internal class InvalidFieldException(
    val field: String,
    message: String,
) : IllegalArgumentException("$field $message")

private val SHA256 = Regex("[0-9a-f]{64}")
private val DOMAIN = Regex("[a-z][a-z0-9_-]*(\\.[a-z0-9_-]+)*")
private val DRIVE = Regex("^[A-Za-z]:[\\\\/]")

internal fun requireField(
    condition: Boolean,
    field: String,
    message: () -> String,
) {
    if (!condition) throw InvalidFieldException(field, message())
}

private fun requireString(
    field: String,
    value: String,
    max: Int,
    multiLine: Boolean,
) {
    requireField(value.length <= max, field) { "must have at most $max characters" }
    requireField(value.any { !Character.isWhitespace(it) && !Character.isSpaceChar(it) }, field) {
        "must not be blank"
    }
    var i = 0
    while (i < value.length) {
        val codePoint = value.codePointAt(i)
        val allowedBreak = multiLine && (codePoint == '\n'.code || codePoint == '\t'.code)
        val forbidden =
            when (Character.getType(codePoint).toByte()) {
                Character.CONTROL,
                Character.FORMAT,
                Character.LINE_SEPARATOR,
                Character.PARAGRAPH_SEPARATOR,
                Character.SURROGATE,
                -> !allowedBreak
                else -> false
            }
        requireField(!forbidden, field) { "must not contain control, format or unpaired surrogate characters" }
        i += Character.charCount(codePoint)
    }
}

/** One line of at most [max] characters: not blank, no control or format characters, no unpaired surrogate. */
internal fun requireLine(
    field: String,
    value: String,
    max: Int = ReportLimits.MAX_ID_CHARS,
) = requireString(field, value, max, multiLine = false)

/** Like [requireLine], but `\n` and `\t` are allowed. */
internal fun requireText(
    field: String,
    value: String,
) = requireString(field, value, ReportLimits.MAX_TEXT_CHARS, multiLine = true)

internal fun requireSha256(
    field: String,
    value: String,
) = requireField(value.length == 64 && SHA256.matches(value), field) { "must be 64 lower-case hex digits" }

internal fun requireDomain(
    field: String,
    value: String,
) = requireField(value.length <= ReportLimits.MAX_KIND_CHARS && DOMAIN.matches(value), field) {
    "must be a dotted lower-case name of at most ${ReportLimits.MAX_KIND_CHARS} characters"
}

internal fun requireDate(
    field: String,
    value: LocalDate,
) = requireField(value.year in 1..9999, field) { "must have a year from 1 to 9999" }

/**
 * A file path relative to the project, with `/` as the only separator. Pure string check (no `java.nio.file.Path`),
 * so every operating system judges alike.
 */
internal fun requireRelativeFile(
    field: String,
    value: String,
) {
    requireLine(field, value, ReportLimits.MAX_PATH_CHARS)
    requireField('\\' !in value, field) { "must use '/' as the only separator" }
    requireField(':' !in value, field) { "must not contain ':'" }
    requireField(value.split('/').none { it.isEmpty() || it == "." || it == ".." }, field) {
        "must be a relative path without empty, '.' or '..' segments"
    }
}

/** A model path or a source reference: anything, as long as it does not name a place on a local disk. */
internal fun requireNoLocalPath(
    field: String,
    value: String,
) {
    requireLine(field, value, ReportLimits.MAX_PATH_CHARS)
    val start = value.trimStart()
    val local =
        start.startsWith('/') ||
            start.startsWith('\\') ||
            DRIVE.containsMatchIn(start) ||
            start.startsWith("file:", ignoreCase = true) ||
            value.split('/', '\\').any { it == ".." }
    requireField(!local, field) { "must not be a local file path" }
}
