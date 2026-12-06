package dev.kstep.desktop.feature

/** The status of one row of the Features panel (ADR-0118). "OK" only means "consistent with a successful rebuild". */
enum class FeatureRowStatus { NOT_CHECKED, OK, FAILED, NOT_REACHED }

/**
 * One feature of a stored history, ready to draw.
 *
 * @property index 0-based position in the sequence.
 * @property ordinal the 1-based position as text.
 * @property kind the ADR-0117 kind discriminator (`box`, `fillet`, ...).
 * @property parameters the short parameter text (at most 60 characters) plus the reference suffix (` ← #2, #4`).
 * @property references 0-based indices of the earlier features this one consumes.
 * @property message the failure message of a FAILED row, otherwise `null`.
 * @property detail the unshortened parameter text for the detail area.
 */
data class FeatureRow(
    val index: Int,
    val ordinal: String,
    val kind: String,
    val parameters: String,
    val references: List<Int>,
    val status: FeatureRowStatus,
    val message: String?,
    val detail: String,
)

/** What the Features panel shows. */
sealed interface FeatureTreeState {
    /** No file opened; the panel is not shown. */
    data object Empty : FeatureTreeState

    /** A stored history was read. [rebuilt] is true once a rebuild has run to the end or failed at a feature. */
    data class Loaded(
        val fileName: String,
        val rows: List<FeatureRow>,
        val rebuilt: Boolean,
        val structureError: String?,
    ) : FeatureTreeState

    /** The file could not be read or is not a usable history; shown in the panel body, never as a popup. */
    data class LoadFailed(
        val fileName: String,
        val headline: String,
        val detail: String,
    ) : FeatureTreeState
}

/** The outcome of an explicit rebuild. */
sealed interface RebuildOutcome {
    data object Success : RebuildOutcome

    data class Failed(
        val featureIndex: Int,
        val message: String,
    ) : RebuildOutcome

    data class Unavailable(
        val reason: String,
    ) : RebuildOutcome
}
