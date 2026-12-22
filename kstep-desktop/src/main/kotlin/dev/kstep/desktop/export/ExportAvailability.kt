package dev.kstep.desktop.export

import dev.kstep.desktop.run.DesktopState
import dev.kstep.desktop.run.PreviewOrigin
import java.nio.file.Path

/** What the preview run of the saved script said about its sketches (ADR-0137). */
sealed interface SketchAvailability {
    data class Present(
        val count: Int,
    ) : SketchAvailability

    /** The saved script was run and registered no sketch. */
    data object Absent : SketchAvailability

    /** No run of exactly the saved script is known (unsaved edits, error, no run yet, no native bridge). */
    data object Unknown : SketchAvailability
}

/**
 * Which export formats the dialog offers (ADR-0137): pure and independent of the UI. A solid format needs the native
 * geometry bridge, and so does the drawing (ADR-0168, hidden-line removal runs on the kernel); a sketch format needs at least one sketch in the saved script, which is read from the preview run
 * (no extra probe run). `Unknown` never disables a row: the export itself fails closed with a clear message.
 */
object ExportAvailability {
    const val OCCT_REASON: String = "Requires the native geometry bridge (OCCT), which is not available."
    const val NO_SKETCH_REASON: String = "This script registers no sketch. Add sketchShape(...) to export DXF or SVG."
    const val UNKNOWN_HINT: String = "Sketch availability is known after the next successful run."

    /** Why [format] cannot be chosen now, or `null` when it can. */
    fun reason(
        format: ExportFormat,
        nativeUnavailable: Boolean,
        sketches: SketchAvailability,
    ): String? =
        when (format.kind) {
            FormatKind.SOLID, FormatKind.DRAWING -> if (nativeUnavailable) OCCT_REASON else null
            FormatKind.SKETCH -> if (sketches is SketchAvailability.Absent) NO_SKETCH_REASON else null
        }

    /** A soft hint (not a lock) for [format], or `null`. */
    fun hint(
        format: ExportFormat,
        sketches: SketchAvailability,
    ): String? = if (format.kind == FormatKind.SKETCH && sketches is SketchAvailability.Unknown) UNKNOWN_HINT else null

    /**
     * Maps the window state to the availability: known only when the CURRENT run succeeded on the saved file that is
     * being exported ([exportScript]) and the editor has no unsaved changes.
     */
    fun sketchesOf(
        state: DesktopState,
        dirty: Boolean,
        exportScript: Path?,
    ): SketchAvailability {
        if (state !is DesktopState.Ok || dirty || exportScript == null) return SketchAvailability.Unknown
        if (state.model.origin !is PreviewOrigin.SavedFile) return SketchAvailability.Unknown
        if (state.file.toAbsolutePath().normalize() != exportScript.toAbsolutePath().normalize()) {
            return SketchAvailability.Unknown
        }
        val count = state.model.sketchCount
        return if (count > 0) SketchAvailability.Present(count) else SketchAvailability.Absent
    }
}
