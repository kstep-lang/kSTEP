package dev.kstep.script

import dev.kstep.sketch.SketchErrorKind
import dev.kstep.sketch.SketchException

/** The shared status vocabulary of a sketch for CLI JSON, MCP and Desktop (L3, ADR-0133). The [id] strings are the contract. */
enum class SketchStatus(
    val id: String,
) {
    FULLY_CONSTRAINED("fully_constrained"),
    UNDER_CONSTRAINED("under_constrained"),
    OVER_CONSTRAINED("over_constrained"),
    FAILED("failed"),
    ;

    companion object {
        /** Maps the free degrees of freedom of a solved sketch: 0 is fully constrained, anything else under-constrained. */
        fun ofDegreesOfFreedom(dof: Int): SketchStatus = if (dof <= 0) FULLY_CONSTRAINED else UNDER_CONSTRAINED
    }
}

/** Maps a sketch failure to a status; everything that is not a constraint problem is [SketchStatus.FAILED]. */
fun SketchException.status(): SketchStatus =
    when (kind) {
        SketchErrorKind.OVER_CONSTRAINED -> SketchStatus.OVER_CONSTRAINED
        SketchErrorKind.UNDER_CONSTRAINED -> SketchStatus.UNDER_CONSTRAINED
        else -> SketchStatus.FAILED
    }

/** The structured part of a sketch failure carried by a runtime error outcome. */
data class SketchFailure(
    val status: SketchStatus,
    /** The [SketchErrorKind] name, `null` when the solver is unavailable. */
    val kind: String?,
    val degreesOfFreedom: Int?,
    val details: List<String>,
    val solverUnavailable: Boolean,
)
