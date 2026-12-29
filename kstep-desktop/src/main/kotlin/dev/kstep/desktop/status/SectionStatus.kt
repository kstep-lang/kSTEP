package dev.kstep.desktop.status

import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionResult
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.sectionSummary
import dev.kstep.render.section.UncapReason

private const val MAX_NAMES = 10

/** The status segment of the section view (ADR-0155): empty while it is off. */
fun sectionStatusText(
    state: SectionState,
    computing: Boolean,
    failed: Boolean = false,
): String =
    when {
        !state.active -> ""
        !state.cuts -> "No contour yet"
        computing -> "Computing section…"
        failed && state.mode == SectionMode.Contour -> "Contour could not be computed"
        failed -> "Section could not be computed"
        state.mode == SectionMode.Box -> "Section box"
        state.mode == SectionMode.Contour ->
            "Section contour ${"XYZ"[state.contourAxis]}, ${state.contourPointCount} points"
        else -> "Section ${sectionSummary(state)}"
    }

/** How many parts were cut but got no cap. */
fun sectionWarningText(result: SectionResult?): String {
    val count = result?.uncapped?.size ?: 0
    if (result == null || count == 0) return ""
    val parts = if (count == 1) "1 part" else "$count parts"
    return if (result.uncappedReason.values.all { it == UncapReason.OPEN_MESH }) {
        "$parts not closed (open mesh)"
    } else {
        "$parts without cap"
    }
}

/** The names behind [sectionWarningText], at most ten. */
fun uncappedDetail(names: List<String>): String =
    if (names.isEmpty()) {
        ""
    } else {
        "No cap: " + names.take(MAX_NAMES).joinToString(", ") + if (names.size > MAX_NAMES) ", …" else ""
    }
