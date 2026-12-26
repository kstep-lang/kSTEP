package dev.kstep.rules.report

import java.time.LocalDate
import java.time.format.DateTimeParseException

private const val MAX_REPORT_YEAR = 9999
private val DAY = Regex("""\d{4}-\d{2}-\d{2}""")

/** A day `YYYY-MM-DD` in the years 1 to 9999, or null. */
fun parseReportDay(text: String): LocalDate? {
    if (!DAY.matches(text)) return null
    val day =
        try {
            LocalDate.parse(text)
        } catch (_: DateTimeParseException) {
            return null
        }
    return day.takeIf { it.year in 1..MAX_REPORT_YEAR }
}
