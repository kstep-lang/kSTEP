package dev.kstep.desktop.status

import java.util.Locale

/** How much a status segment matters when the line is too narrow (ADR-0094). */
enum class SegmentPriority { ESSENTIAL, HIGH, MEDIUM, LOW }

/** One piece of the run status. [dropRank] orders segments of the same priority: the lower rank goes first. */
data class StatusSegment(
    val text: String,
    val priority: SegmentPriority,
    val dropRank: Int = 0,
    /** More than the line shows, for the tooltip and assistive technology; empty when there is nothing more. */
    val detail: String = "",
)

/** [shown] is what fits, [full] is everything (tooltip and accessibility text), [droppedCount] the segments left out. */
data class FittedStatus(
    val shown: String,
    val full: String,
    val droppedCount: Int,
    val detail: String = "",
)

/**
 * The pure rules of the run status (ADR-0094). The line is made of whole segments; when it is too narrow the least
 * important segments are left out, never cut in the middle. The state, "hidden", "Exploded view", the moved view, the
 * section and "unsaved changes" are essential and never left out. No Compose here.
 */
object StatusSegments {
    /** A conservative width of one character at 12 sp: better one segment too early than a cut one. */
    const val CHAR_DP = 7.0f

    @Suppress("LongParameterList")
    fun build(
        knowledgeLabel: String?,
        runState: String?,
        durationMs: Long?,
        triangles: Int?,
        triangleWarning: String?,
        note: String?,
        transientNotice: String?,
        aiStatus: String?,
        hidden: Int,
        transparent: Int,
        dirty: Boolean,
        explodedPercent: Int = 0,
        section: String = "",
        sectionWarning: String = "",
        sectionDetail: String = "",
        motion: String = "",
    ): List<StatusSegment> {
        val all =
            listOf(
                StatusSegment(knowledgeLabel.orEmpty(), SegmentPriority.HIGH),
                StatusSegment(runState.orEmpty(), SegmentPriority.ESSENTIAL),
                StatusSegment(durationMs?.let { "$it ms" }.orEmpty(), SegmentPriority.LOW, 0),
                StatusSegment(
                    triangles?.let { String.format(Locale.ROOT, "%,d", it) + " triangles" }.orEmpty(),
                    SegmentPriority.LOW,
                    1,
                ),
                StatusSegment(triangleWarning.orEmpty(), SegmentPriority.MEDIUM),
                StatusSegment(note.orEmpty(), SegmentPriority.MEDIUM),
                StatusSegment(transientNotice.orEmpty(), SegmentPriority.HIGH),
                StatusSegment(aiStatus.orEmpty(), SegmentPriority.HIGH),
                StatusSegment(if (hidden > 0) "$hidden hidden" else "", SegmentPriority.ESSENTIAL),
                StatusSegment(if (transparent > 0) "$transparent transparent" else "", SegmentPriority.MEDIUM),
                // essential: the picture is not the model's real geometry, the hint must not be dropped (ADR-0152)
                StatusSegment(
                    if (explodedPercent > 0) "Exploded view $explodedPercent %" else "",
                    SegmentPriority.ESSENTIAL,
                ),
                // essential: a moved picture must never look like the modelled position (ADR-0225)
                StatusSegment(motion, SegmentPriority.ESSENTIAL),
                // essential: a cut picture must never look like the whole model (ADR-0155)
                StatusSegment(section, SegmentPriority.ESSENTIAL),
                StatusSegment(sectionWarning, SegmentPriority.HIGH, detail = sectionDetail),
                StatusSegment(if (dirty) "unsaved changes" else "", SegmentPriority.ESSENTIAL),
            )
        return all.filter { it.text.isNotBlank() }
    }

    /**
     * Leaves segments out until the joined text has at most [maxChars] characters: first the low ones (lowest rank first),
     * then the medium, then the high ones; within a class the last one goes first. Essential segments stay. The order of
     * the remaining segments is kept.
     */
    fun fit(
        segments: List<StatusSegment>,
        maxChars: Int,
    ): FittedStatus {
        val full = segments.joinToString(StatusLineText.SEPARATOR) { it.text }
        val order =
            segments.indices
                .filter { segments[it].priority != SegmentPriority.ESSENTIAL }
                .sortedWith(
                    compareByDescending<Int> { segments[it].priority.ordinal }
                        .thenBy { segments[it].dropRank }
                        .thenByDescending { it },
                )
        val kept = BooleanArray(segments.size) { true }
        var shown = full
        var dropped = 0
        for (index in order) {
            if (shown.length <= maxChars) break
            kept[index] = false
            dropped++
            shown = segments.filterIndexed { i, _ -> kept[i] }.joinToString(StatusLineText.SEPARATOR) { it.text }
        }
        val detail = segments.filter { it.detail.isNotEmpty() }.joinToString(StatusLineText.SEPARATOR) { it.detail }
        return FittedStatus(shown, full, dropped, detail)
    }

    fun maxChars(widthDp: Float): Int = (widthDp / CHAR_DP).toInt()
}
