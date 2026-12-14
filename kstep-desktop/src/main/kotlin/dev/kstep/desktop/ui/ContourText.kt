package dev.kstep.desktop.ui

import dev.kstep.desktop.pick.ContourCheck
import dev.kstep.desktop.pick.ContourRules
import java.math.BigDecimal

private const val MAX_TEXT = 4096
private const val NUMBER_CHARS = "0123456789.eE+-"
private val BLANKS = Regex("[ \t]+")

/** The points typed as text, one `u v` pair per line. */
internal sealed interface ContourTextResult {
    class Ok(
        val points: DoubleArray,
    ) : ContourTextResult

    /** [line] counts from 1, or is `null` when the whole contour is wrong. */
    class Error(
        val line: Int?,
        val reason: String,
    ) : ContourTextResult {
        val message: String get() = if (line == null) reason else "line $line: $reason"
    }
}

/** Parses and validates; the length of the text and the number of lines are checked before any number is read. */
internal fun parseContourText(text: String): ContourTextResult {
    val tooMany = ContourTextResult.Error(null, ContourRules.BAD_COUNT)
    if (text.length > MAX_TEXT) return tooMany
    val lines =
        text
            .lineSequence()
            .mapIndexed { i, line -> i + 1 to line.trim() }
            .filter { it.second.isNotEmpty() }
            .toList()
    if (lines.size > ContourRules.MAX_POINTS) return tooMany
    val values = DoubleArray(lines.size * 2)
    lines.forEachIndexed { i, (number, line) ->
        val tokens = line.split(BLANKS)
        val pair = tokens.mapNotNull(::percent)
        if (tokens.size != 2 || pair.size != 2) return ContourTextResult.Error(number, ContourRules.BAD_VALUE)
        values[i * 2] = pair[0]
        values[i * 2 + 1] = pair[1]
    }
    return when (val check = ContourRules.validate(values)) {
        is ContourCheck.Ok -> ContourTextResult.Ok(check.points)
        is ContourCheck.Bad -> ContourTextResult.Error(null, check.reason)
    }
}

private fun percent(token: String): Double? =
    token
        .takeIf { t -> t.all { it in NUMBER_CHARS } }
        ?.toDoubleOrNull()
        ?.takeIf { it >= 0.0 && it <= 100.0 }

/** The text [parseContourText] reads back to the same values. */
internal fun formatContourText(points: DoubleArray): String =
    (0 until points.size / 2).joinToString("\n") { "${plain(points[it * 2])} ${plain(points[it * 2 + 1])}" }

private fun plain(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
