package dev.kstep.desktop.pick

import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.model.MotionModel

// What the user chose in the motion bar (ADR-0225).

/** The chosen freedom and its value; [value] null is the start position, [joint] null means no freedom yet. */
data class MotionSelection(
    val joint: String? = null,
    val value: Double? = null,
)

/** Why the motion is not shown although a value is chosen. */
enum class MotionPause(
    val reason: String,
) {
    SECTION("Turn off the section view to move the mechanism."),
    EXPLODED("Set the exploded view to 0 % to move the mechanism."),
}

/** The full bar needs this width. */
private const val FULL_BAR_DP = 240f

/** Width of the AI panel, and of a tree or feature list with its divider. */
private const val AI_DP = 360f
private const val SIDE_DP = 241f
private const val MIN_PANE_DP = 240f

/** The freedom of [selection] in [motion]; the first one when the chosen joint is not there. */
fun freedomOf(
    motion: MotionModel?,
    selection: MotionSelection,
): MotionFreedom? {
    val freedoms = motion?.freedoms.orEmpty()
    return freedoms.firstOrNull { it.joint == selection.joint } ?: freedoms.firstOrNull()
}

/**
 * [selection] fitted to [motion]: the value goes to the nearest stop; a missing joint or a value outside the range
 * means the start position.
 */
fun reconcile(
    selection: MotionSelection,
    motion: MotionModel?,
): MotionSelection {
    val freedom = freedomOf(motion, selection) ?: return MotionSelection()
    val value = selection.value
    if (freedom.joint != selection.joint || value == null || value < freedom.from || value > freedom.to) {
        return MotionSelection(freedom.joint, null)
    }
    val stop = freedom.stops[freedom.nearestStop(value)].v
    return MotionSelection(freedom.joint, stop.takeIf { it != 0.0 })
}

/** A section cut and an exploded view hold the motion; the narrowness of the window does not. */
fun motionPause(
    sectionActive: Boolean,
    explodeStep: Int,
): MotionPause? =
    when {
        sectionActive -> MotionPause.SECTION
        explodeStep > 0 -> MotionPause.EXPLODED
        else -> null
    }

/** The first single step that gives the full bar its width. */
@Suppress("LongParameterList")
fun motionRemedy(
    barWidthDp: Float,
    aiShown: Boolean,
    treeShown: Boolean,
    featuresLoaded: Boolean,
    viewerWidthDp: Float,
): String {
    if (aiShown && barWidthDp + AI_DP >= FULL_BAR_DP) return "Close AI panel"
    if (treeShown) {
        // Without the tree the feature list may take the freed room.
        val features = featuresLoaded && viewerWidthDp >= SIDE_DP + MIN_PANE_DP
        if (viewerWidthDp - (if (features) SIDE_DP else 0f) >= FULL_BAR_DP) return "Hide assembly tree"
    }
    return "Widen window"
}

/** Every way to make room, for the tooltip and the screen reader. */
fun motionRemedyDetail(
    aiShown: Boolean,
    treeShown: Boolean,
): String {
    val ways =
        listOfNotNull(
            "close the AI panel".takeIf { aiShown },
            "hide the assembly tree".takeIf { treeShown },
            "drag the divider",
        )
    val text = ways.joinToString(", ") + " or widen the window."
    return "Not enough room for the slider. " + text.replaceFirstChar { it.uppercase() }
}
