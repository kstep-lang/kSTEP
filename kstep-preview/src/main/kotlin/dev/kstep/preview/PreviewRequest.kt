package dev.kstep.preview

import dev.kstep.script.StandardValueFiles
import dev.kstep.shape.kinematics.JointPosition
import java.io.File

object PreviewDefaults {
    const val WIDTH_PX: Int = 1024
    const val HEIGHT_PX: Int = 768
}

/**
 * Where a preview's `*.kstep.kts` source comes from. Both variants land on the SAME
 * [dev.kstep.script.KStepScriptHost.eval] overload family -- the inline variant is what
 * `kstep asciidoc`'s fenced/delimited blocks use, and it needs no temp file
 * ([dev.kstep.script.KStepScriptHost] already has a `(code, fileName)` overload).
 */
sealed interface PreviewSource {
    /** Used in error messages and as the text card's title line. */
    val displayName: String

    data class ScriptFile(
        val file: File,
    ) : PreviewSource {
        override val displayName: String get() = file.name
    }

    /**
     * [displayName] SHOULD end in `.kstep.kts` -- it becomes the script source's file name in
     * compiler diagnostics, so e.g. `bracket.adoc-block2.kstep.kts` points a doc author straight
     * at the offending block.
     */
    data class InlineScript(
        val code: String,
        override val displayName: String,
    ) : PreviewSource

    /**
     * Text that is not (yet) the file it belongs to, such as an unsaved editor buffer (ADR-0086): evaluated as
     * [displayName] in [scriptDir], so input files resolve next to the real script, exactly like [ScriptFile].
     */
    data class BufferScript(
        val code: String,
        override val displayName: String,
        val scriptDir: File,
    ) : PreviewSource
}

data class PreviewRequest(
    val source: PreviewSource,
    val format: RenderFormat = RenderFormat.AUTO,
    val width: Int = PreviewDefaults.WIDTH_PX,
    val height: Int = PreviewDefaults.HEIGHT_PX,
    val withStep: Boolean = false,
    /**
     * Step (2) of ADR-0011's `--format auto` resolution order (an explicit `--out`'s
     * extension). `null` skips that step -- `kstep asciidoc` always passes a concrete
     * [format] and therefore never needs it.
     */
    val outPathHint: String? = null,
    /** Absolute chordal tolerance in mm for the STL/3MF tessellation (ADR-0049 D3); `null` = automatic. */
    val meshToleranceMm: Double? = null,
    /** Fail instead of writing a mesh that is not closed/consistently oriented (ADR-0049 D4). Applied by the caller. */
    val requireWatertight: Boolean = false,
    /**
     * Run the opt-in model validation (ADR-0024) after evaluation and before any rendering work; a violation or a
     * missing verdict yields [PreviewOutcome.ModelValidationFailed]. Off by default.
     */
    val validateModel: Boolean = false,
    /** Part parameter overrides for the script evaluation (ADR-0192); used by `kstep export --target` mesh targets. */
    val parameters: Map<String, Double> = emptyMap(),
    /** The values files of rule skeletons (ADR-0205); only for file and buffer sources, never for inline source. */
    val standardValues: StandardValueFiles = StandardValueFiles.NONE,
    /** One position of a mechanism of the script (ADR-0218); `null` = the `place(...)` position. */
    val at: JointPosition? = null,
    /** Also precompute the motion of the mechanisms (ADR-0225); only for a GLB in the `place(...)` position. */
    val includeMotion: Boolean = false,
    /** Also project the declared configuration data (ADR-0240) for the desktop. */
    val includeConfiguration: Boolean = false,
)
