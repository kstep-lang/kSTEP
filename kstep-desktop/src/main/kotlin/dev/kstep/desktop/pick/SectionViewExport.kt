package dev.kstep.desktop.pick

import dev.kstep.cli.SectionViewCamera
import dev.kstep.cli.SectionViewPlane
import dev.kstep.cli.SectionViewRequest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Whether the section on screen can be saved as a STEP saved view (ADR-0156), and if so what is written. */
sealed interface SectionViewPlan {
    class Ready(
        val spec: SectionViewRequest,
        val viewName: String,
        val planeCount: Int,
        /** `"X 40 %"`, `"Box 50 %"` or `"Custom box"`. */
        val modeLabel: String,
    ) : SectionViewPlan

    data class Refused(
        val reason: String,
    ) : SectionViewPlan
}

/** The pure translation of the section settings (percent of the [SectionFrame]) into planes and a fixed camera. */
object SectionViewExport {
    const val NO_SECTION = "no section active"
    const val CONTOUR = "contour sections are not supported"
    const val NO_GEOMETRY = "no geometry"
    const val BOX_3_AXES =
        "Box sections over all three axes cannot be saved as a STEP view: the CAx-IF practice allows only planes " +
            "perpendicular to one common plane."
    const val STALE_PREVIEW = "Update the preview first."
    const val SECTION_CHANGED = "The section changed since this dialog opened. Close it and export again."

    private const val AXES = 3
    private const val FULL = 100.0
    private const val DISTANCE_FACTOR = 2.0
    private const val WINDOW_FACTOR = 1.2
    private const val PARALLEL = 0.999

    fun plan(
        state: SectionState,
        frame: SectionFrame?,
        previewMatchesSaved: Boolean,
    ): SectionViewPlan {
        refusal(state, frame)?.let { return SectionViewPlan.Refused(it) }
        if (!previewMatchesSaved) return SectionViewPlan.Refused(STALE_PREVIEW)
        val box = checkNotNull(frame)
        val planes = planes(state, box)
        val name = viewName(state)
        return SectionViewPlan.Ready(
            SectionViewRequest(name, planes, camera(state, box, planes)),
            name,
            planes.size,
            sectionSummary(state),
        )
    }

    /**
     * Why a dialog that was opened for [requested] must not write it any more, given the [current] plan; `null` if the
     * section on screen is still exactly the one the dialog would save.
     */
    fun staleReason(
        current: SectionViewPlan,
        requested: SectionViewRequest?,
    ): String? =
        when (current) {
            is SectionViewPlan.Refused -> current.reason
            is SectionViewPlan.Ready -> SECTION_CHANGED.takeIf { current.spec != requested }
        }

    /** Why the section itself cannot be saved, apart from the state of the preview; `null` if it can. */
    fun refusal(
        state: SectionState,
        frame: SectionFrame?,
    ): String? =
        when {
            !state.active -> NO_SECTION
            state.mode == SectionMode.Contour -> CONTOUR
            frame == null -> NO_GEOMETRY
            state.mode != SectionMode.Box -> null
            else -> {
                val cutAxes =
                    (0 until AXES).count { state.boxMinPercent[it] > 0.0 || state.boxMaxPercent[it] < FULL }
                when (cutAxes) {
                    0 -> NO_SECTION
                    AXES -> BOX_3_AXES
                    else -> null
                }
            }
        }

    /** ASCII, at most 64 characters. */
    fun viewName(state: SectionState): String =
        if (state.mode == SectionMode.Box) {
            state.boxSizePercent?.let { "kSTEP section box ${it.roundToInt()} %" } ?: "kSTEP section custom box"
        } else {
            "kSTEP section ${sectionSummary(state)}"
        }

    private fun planes(
        state: SectionState,
        frame: SectionFrame,
    ): List<SectionViewPlane> {
        fun plane(
            axis: Int,
            percent: Double,
            sign: Double,
        ): SectionViewPlane {
            val origin = centre(frame)
            origin[axis] = frame.world(axis, percent)
            val normal = DoubleArray(AXES)
            normal[axis] = sign
            return SectionViewPlane(origin[0], origin[1], origin[2], normal[0], normal[1], normal[2])
        }
        if (state.mode == SectionMode.Box) {
            // a side at 0 or 100 percent cuts nothing
            return (0 until AXES).flatMap { axis ->
                listOfNotNull(
                    state.boxMinPercent[axis].takeIf { it > 0.0 }?.let { plane(axis, it, 1.0) },
                    state.boxMaxPercent[axis].takeIf { it < FULL }?.let { plane(axis, it, -1.0) },
                )
            }
        }
        val axis =
            when (state.mode) {
                SectionMode.X -> 0
                SectionMode.Y -> 1
                else -> 2
            }
        // the normal points to the side that stays
        return listOf(plane(axis, state.positionPercent, if (state.keep == SectionKeep.Below) -1.0 else 1.0))
    }

    /** Plane: onto the cut face, from the removed side. Box: the isometric view from (1, 1, 1). */
    private fun camera(
        state: SectionState,
        frame: SectionFrame,
        planes: List<SectionViewPlane>,
    ): SectionViewCamera {
        val direction =
            if (state.mode == SectionMode.Box) {
                val c = -1.0 / sqrt(AXES.toDouble())
                doubleArrayOf(c, c, c)
            } else {
                planes.first().let { doubleArrayOf(it.nx, it.ny, it.nz) }
            }
        val diagonal = sqrt((0 until AXES).sumOf { (frame.max[it] - frame.min[it]).let { d -> d * d } })
        val size = maxOf(diagonal, 1.0)
        val distance = size * DISTANCE_FACTOR
        val centre = centre(frame)
        val eye = DoubleArray(AXES) { centre[it] - direction[it] * distance }
        val alongZ = abs(direction[2]) > PARALLEL
        return SectionViewCamera(
            eye[0],
            eye[1],
            eye[2],
            direction[0],
            direction[1],
            direction[2],
            0.0,
            if (alongZ) 1.0 else 0.0,
            if (alongZ) 0.0 else 1.0,
            distance,
            size * WINDOW_FACTOR,
        )
    }

    private fun centre(frame: SectionFrame) = DoubleArray(AXES) { frame.min[it] / 2.0 + frame.max[it] / 2.0 }
}
