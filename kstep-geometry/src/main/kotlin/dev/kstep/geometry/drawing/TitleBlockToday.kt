package dev.kstep.geometry.drawing

import java.time.Clock
import java.time.LocalDate

/**
 * The opt-in `today` keyword of the title block `date` field (ADR-0179). The keyword is the exact, case-sensitive text
 * `today`; every other value stays free text. Resolution happens once in the front ends (script worker, CLI parent,
 * MCP server), never in [TitleBlock] or the renderer, which stay pure. The clock is only read when the keyword is
 * present.
 */
object TitleBlockDate {
    const val TODAY_KEYWORD: String = "today"

    /** True only for the exact text `today`. */
    fun isToday(value: String?): Boolean = value == TODAY_KEYWORD

    /** The ISO 8601 date (`YYYY-MM-DD`) of [clock] for the keyword, otherwise [value] unchanged. */
    fun resolveToday(
        value: String?,
        clock: Clock,
    ): String? = if (isToday(value)) LocalDate.now(clock).toString() else value
}

/** A copy of this block whose `date` is resolved when it is the keyword `today`; all other fields are untouched. */
fun TitleBlock.withTodayResolved(clock: Clock): TitleBlock =
    if (TitleBlockDate.isToday(date)) copy(date = TitleBlockDate.resolveToday(date, clock)) else this
