package dev.kstep.preview

import dev.kstep.core.ap242.ModelValidationResult
import dev.kstep.geometry.OcctAvailability
import dev.kstep.render.export.MeshExportResult
import dev.kstep.render.gltf.GlbWriteResult
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.ModelValidationOutcome
import dev.kstep.script.StandardValue
import dev.kstep.shape.kinematics.SolvedPosition

enum class PreviewContentKind { GEOMETRY, SUMMARY, NOTICE }

data class PreviewGeometryStats(
    val shapeCount: Int,
    val previewedShapeIndex: Int,
    /** 2D-projected, painter-culled -- `kstep render --output json`'s `triangleCount`. */
    val projectedTriangleCount: Int,
    /** Raw world-space mesh -- `kstep render --output json`'s `meshTriangleCount`. */
    val meshTriangleCount: Int,
    /** Drawn instances: the placed-assembly instance count (ADR-0035), `1` for a single-shape preview. */
    val instanceCount: Int = 1,
    /** Distinct shaped parts among the drawn instances. */
    val distinctShapeCount: Int = 1,
)

/**
 * Deliberately NOT the [dev.kstep.script.KStepModel] itself: [PreviewRenderer] closes every
 * registered `OcctShape` before returning, so handing a caller the model back would hand it a
 * half-closed object. These three numbers are everything `kstep render --output json` ever read
 * off it.
 */
data class PreviewModelStats(
    val rootCount: Int,
    val shapeCount: Int,
    val hasGeometry: Boolean,
    /** Number of sketches the script registered via `sketchShape`; not drawn in mesh formats (L3, ADR-0133). */
    val sketchCount: Int = 0,
)

/** One drawn part (an assembly instance, or the single previewed shape) as a range of GLB triangles (ADR-0053). */
class RenderedPart(
    val name: String,
    val firstTriangle: Int,
    val triangleCount: Int,
    val placement: dev.kstep.geometry.Placement,
    val color: dev.kstep.geometry.MeshColor,
    /** 1-based script line of the `place`/`shape` call behind this part (ADR-0091), or `null` when unknown. */
    val sourceLine: Int? = null,
)

/**
 * One node of the assembly hierarchy (ADR-0054). [parent] is the index of the parent node (`-1` for the root); [part]
 * is the index into the outcome's `parts` list for a leaf, `-1` for a group.
 */
class RenderedTreeNode(
    val name: String,
    val parent: Int,
    val part: Int,
)

/** The assembly hierarchy in pre-order: every node's [RenderedTreeNode.parent] is smaller than its own index. */
class RenderedAssemblyTree(
    val nodes: List<RenderedTreeNode>,
)

sealed interface PreviewOutcome {
    /**
     * A container was produced -- ALWAYS, per ADR-0011's Container-Regel: geometry, a
     * product-structure summary card, or a Pflicht-Fallback notice card, in the requested
     * container either way. Deliberately a plain class, not a data class: [bytes] is a
     * `ByteArray`, and a data class's generated `equals`/`hashCode` would compare it by
     * identity -- a silent trap for any future test doing `outcomeA shouldBe outcomeB`.
     */
    class Rendered(
        val bytes: ByteArray,
        /** Concrete -- never [RenderFormat.AUTO]. */
        val format: RenderFormat,
        val contentKind: PreviewContentKind,
        /**
         * Non-null iff [contentKind] == [PreviewContentKind.NOTICE]; one of
         * [RenderFallbackReasons]' constants.
         */
        val fallbackReason: String?,
        /** Non-empty iff NOTICE -- the lines `kstep render` prints to stderr unconditionally. */
        val noticeLines: List<String>,
        val occt: OcctAvailability,
        /**
         * `null` only for the "script threw OcctUnavailableException before stepFile ran"
         * fallback, where no `KStepModel` was ever produced.
         */
        val model: PreviewModelStats?,
        val geometry: PreviewGeometryStats?,
        val glb: GlbWriteResult?,
        /**
         * Non-fatal diagnostics the CALLER prints (the multi-shape R-3 warning). Moved out of
         * `resolveContent`'s direct `System.err.println` so this module stays I/O-free and
         * `CliRenderIntegrationTest`'s R21 stderr assertions keep passing verbatim.
         */
        val warnings: List<String>,
        /** Non-null iff the format is STL/3MF and geometry was exported (ADR-0049). */
        val meshExport: MeshExportResult? = null,
        /**
         * Per-part triangle ranges of the written GLB (GEOMETRY + GLB only, otherwise `null`): GLB triangle
         * indices, contiguous, ascending, no zero-length entries (ADR-0053).
         */
        val parts: List<RenderedPart>? = null,
        /** The assembly hierarchy over [parts] (ADR-0054); `null` for a single shape or a non-GLB container. */
        val tree: RenderedAssemblyTree? = null,
        /** File names declared by the script's `export { }` block (ADR-0063); empty without a block. */
        val exportTargets: List<RenderedExportTarget> = emptyList(),
        /** Input files the script read through `inputFile`/`readInput` (ADR-0080): relative, sorted; empty for none. */
        val dependencies: List<String> = emptyList(),
        /** The clean validation result; non-null only when the request asked for `validateModel` (ADR-0024). */
        val validation: ModelValidationResult? = null,
        /** The values the script read with `standard(...)` (ADR-0203). */
        val standardValues: List<StandardValue> = emptyList(),
        /** The solved position (ADR-0218); non-null only when the request asked for one and a model was positioned. */
        val position: SolvedPosition? = null,
        /** The mechanism name of [position], cleaned for display (ADR-0205). */
        val positionMechanism: String? = null,
        /** The run read values of a values file (ADR-0205); nothing derived from the model may be shown (ADR-0222). */
        val withholds: Boolean = false,
        /** The precomputed motion (ADR-0225); non-null only when asked for and a mechanism can be shown. */
        val motion: PreviewMotion? = null,
        /** The declared configuration data (ADR-0240); `null` = not requested or no model. */
        val configuration: PreviewConfiguration? = null,
    ) : PreviewOutcome

    /** The requested position was refused (ADR-0218); nothing was rendered. [message] is cleaned for display. */
    class PositionFailed(
        val code: String,
        val message: String,
        val dependencies: List<String> = emptyList(),
    ) : PreviewOutcome

    /**
     * `validateModel` was requested and the model has population-level violations ([ModelValidationOutcome.Checked]
     * with an invalid result) or no verdict could be reached ([ModelValidationOutcome.Unavailable]; fail closed).
     * Nothing was rendered.
     */
    class ModelValidationFailed(
        val outcome: ModelValidationOutcome,
        val dependencies: List<String> = emptyList(),
    ) : PreviewOutcome

    /**
     * The script itself failed (compile/validation/runtime, excluding the OCCT-unavailable
     * special case). Carries the raw outcome so `kstep-cli`'s existing, unchanged
     * `printExportError` renders it exactly as before.
     */
    data class ScriptFailed(
        val outcome: KStepScriptOutcome,
        /** Input files named before the script failed (ADR-0080); a missing file is listed too. */
        val dependencies: List<String> = emptyList(),
    ) : PreviewOutcome

    /**
     * The request itself is out of bounds (width/height vs `RenderLimits`). [message] is the
     * VERBATIM text `runRender` printed before this extraction -- do not reword it.
     */
    data class InvalidRequest(
        val message: String,
    ) : PreviewOutcome
}

/** One declared export target of a script (ADR-0063): [format] is the transport id (`step`, `glb`, `stl`, `3mf`). */
data class RenderedExportTarget(
    val format: String,
    val fileName: String,
)
