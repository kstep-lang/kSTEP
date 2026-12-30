package dev.kstep.preview

import dev.kstep.core.ap242.ModelValidationResult
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.FaceColouring
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.PartFaceColoring
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.Placement
import dev.kstep.geometry.PreviewMeshing
import dev.kstep.geometry.TriangleMesh
import dev.kstep.geometry.style.ShapeStyle
import dev.kstep.geometry.style.StepColour
import dev.kstep.render.RenderLimits
import dev.kstep.render.export.MeshExportPart
import dev.kstep.render.export.MeshExportResult
import dev.kstep.render.export.MeshExportScene
import dev.kstep.render.export.StlWriter
import dev.kstep.render.export.ThreeMfWriter
import dev.kstep.render.gltf.GlbExtras
import dev.kstep.render.gltf.GlbWriteResult
import dev.kstep.render.gltf.GlbWriter
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.mesh.ProjectedTriangle
import dev.kstep.render.text.TextCardRenderer
import dev.kstep.script.DisplayText
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.ModelValidationOutcome
import dev.kstep.script.RecordedEvaluation
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.UnavailableKind
import dev.kstep.script.at
import dev.kstep.script.validateModel
import dev.kstep.shape.AssemblyInstanceExpander
import dev.kstep.shape.PlacedInstance
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.SolvedPosition
import dev.kstep.shape.kinematics.Travel
import dev.kstep.shape.kinematics.TravelException
import dev.kstep.shape.toGeometryPlacement
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap
import javax.imageio.ImageIO

/**
 * Thrown by [PreviewRenderer] when in-memory image encoding fails -- effectively unreachable on
 * a standard JDK (a PNG `ImageWriter` is always registered), kept only so this failure mode
 * degrades into a clean, structured error instead of an unchecked `false` return being silently
 * ignored. Distinct from `PreviewIoException` (`dev.kstep.docs`/`kstep-cli`'s own file-write
 * wrapper): this is about encoding bytes in memory, never about writing them to disk --
 * [PreviewRenderer] itself performs no file I/O at all.
 */
class PreviewEncodingException(
    message: String,
) : RuntimeException(message)

private class ProducedBytes(
    val bytes: ByteArray,
    val glb: GlbWriteResult? = null,
    val meshExport: MeshExportResult? = null,
    val parts: List<RenderedPart>? = null,
    val tree: RenderedAssemblyTree? = null,
    /** For each source span the index of its part, `-1` for a vanished one. */
    val partOfSpan: IntArray? = null,
)

/** One part's range in the SOURCE mesh (before the GLB writer drops degenerate triangles). */
internal class PartSpan(
    val name: String,
    val sourceFirstTriangle: Int,
    val sourceTriangleCount: Int,
    val placement: Placement,
    val color: MeshColor,
    val sourceLine: Int? = null,
)

/**
 * Maps source-mesh part spans onto GLB triangle indices, given the ascending source indices of the triangles the GLB
 * writer actually kept. A part whose triangles were all dropped disappears (ADR-0053).
 */
internal fun mapSpansToGlb(
    spans: List<PartSpan>,
    kept: IntArray,
): List<RenderedPart> = mapSpansToGlbIndexed(spans, kept).first

/**
 * Like [mapSpansToGlb], plus, per span, the index of its part in the resulting list (`-1` for a span that vanished);
 * the assembly tree (ADR-0054) is re-indexed with it.
 */
internal fun mapSpansToGlbIndexed(
    spans: List<PartSpan>,
    kept: IntArray,
): Pair<List<RenderedPart>, IntArray> {
    val out = ArrayList<RenderedPart>(spans.size)
    val partOfSpan = IntArray(spans.size) { -1 }
    var pointer = 0
    for ((i, span) in spans.withIndex()) {
        val end = span.sourceFirstTriangle.toLong() + span.sourceTriangleCount
        while (pointer < kept.size && kept[pointer] < span.sourceFirstTriangle) pointer++
        val glbFirst = pointer
        while (pointer < kept.size && kept[pointer] < end) pointer++
        val count = pointer - glbFirst
        if (count > 0) {
            partOfSpan[i] = out.size
            out += RenderedPart(span.name, glbFirst, count, span.placement, span.color, span.sourceLine)
        }
    }
    return out to partOfSpan
}

private fun single(
    first: ShapeAssignment,
    mesh: TriangleMesh,
    color: MeshColor,
    sourceLine: Int?,
): PartSpan =
    PartSpan(partDisplayName(first.productDefinition), 0, mesh.triangleCount, Placement.IDENTITY, color, sourceLine)

private fun partDisplayName(pd: ProductDefinition): String =
    pd.formation.ofProduct.name
        .ifEmpty { pd.formation.ofProduct.id }
        .ifEmpty { pd.id }

private sealed interface RenderContent {
    /**
     * The UNprojected world-space mesh -- only the `RenderFormat.GLB` branch of [renderBytes]
     * uses this; SVG/PNG keep working exclusively off [triangles], the already-culled/
     * painter-ordered 2D projection.
     */
    data class Geometry(
        val mesh: TriangleMesh,
        val triangles: List<ProjectedTriangle>,
        val shapeCount: Int,
        val previewedShapeIndex: Int,
        /** Drawn instances of a placed assembly (ADR-0035); `null` for the single-shape preview. */
        val instanceCount: Int? = null,
        val distinctShapeCount: Int? = null,
        /**
         * The part colours of the script (ADR-0039), as a coloured mesh over [mesh]; `null` when no shape carries a
         * colour, in which case every output is byte-identical to the uncoloured rendering.
         */
        val colored: ColoredMesh? = null,
        /** One entry per distinct (mesh, colour) with its placements -- the input of the STL/3MF writers (ADR-0049). */
        val exportParts: List<MeshExportPart> = emptyList(),
        /** Source-triangle ranges per part, in merge order (ADR-0053). */
        val partSpans: List<PartSpan> = emptyList(),
        /** The assembly hierarchy over [partSpans] (ADR-0054); `null` for the single-shape preview. */
        val rawTree: RawAssemblyTree? = null,
        /** The placed instances of an assembly, span `i` being instance `i`; empty for a single shape. */
        val instances: List<PlacedInstance> = emptyList(),
    ) : RenderContent

    // Carries no lines of its own -- renderBytes computes the summary card's text fresh from
    // PreviewSummary.modelLines with the real script name/--with-step flag, so this variant is
    // just a marker distinguishing "no geometry, nothing went wrong" from Notice.
    data object Summary : RenderContent

    data class Notice(
        val lines: List<String>,
        val reason: String,
    ) : RenderContent
}

// Part colours go straight into the albedo multiplier; reduces to NEUTRAL only for white, which is exact (ADR-0039).
// Welle Y: the alpha comes along (ADR-0044 amendment); opaque colours (a = 1) take the unchanged render path.
private fun StepColour.toMeshColor() = MeshColor(r, g, b, a)

/** A triangulated part, plus its per-face colours when the part styles faces (ADR-0119); `coloring == null` means none. */
private class StyledMesh(
    val mesh: TriangleMesh,
    val coloring: PartFaceColoring?,
)

/**
 * Triangulates [shape] and maps its [ShapeStyle.faces] colours onto the mesh (ADR-0119). Without any face colour this is
 * exactly the unchanged [OcctShape.triangulate] call. Face indices beyond the shape's faces are dropped with one warning
 * each (the export path throws for them; the preview only warns). If the per-face counts cannot be mapped to the mesh,
 * the part falls back to its part/instance colour.
 */
private fun triangulateStyled(
    shape: OcctShape,
    style: ShapeStyle,
    toleranceMm: Double?,
    warnings: MutableList<String>,
    preview: Boolean,
    previewMaxTriangles: Int = PreviewMeshing.MAX_PREVIEW_TRIANGLES,
): StyledMesh {
    val byIndex = java.util.TreeMap<Int, MeshColor>()
    for (face in style.faces) face.colour?.let { byIndex[face.faceIndex] = it.toMeshColor() }
    val mapped =
        FaceColouring.triangulateWithFaceColours(
            shape,
            byIndex,
            toleranceMm,
            preview = preview,
            previewMaxTriangles = previewMaxTriangles,
        )
    warnings += mapped.warnings
    return StyledMesh(mapped.mesh, mapped.coloring)
}

// The one exceptionClass value KStepScriptOutcome.RuntimeError carries when
// OcctKernel.makeBox/extrudeProfile/fillet throws BEFORE stepFile ever runs, on a machine
// without the native OCCT bridge (see ADR-0011's B6 finding). This is the "no model at all, just
// a RuntimeError" half of the Pflicht-Fallback; resolveContent's own catch clauses cover the
// "model exists, but its shape didn't triangulate" half.
private const val OCCT_UNAVAILABLE_EXCEPTION_CLASS = "dev.kstep.geometry.OcctUnavailableException"

/**
 * `true` when the rendered geometry is drawn as SVG or PNG (ADR-0165): only then the finer preview mesh is used.
 * GLB, STL and 3MF export the very same mesh, so they keep the export meshing; the text card has no mesh at all.
 * `AUTO` without an extension hint resolves to SVG for geometry.
 */
private fun wantsPreviewMesh(request: PreviewRequest): Boolean {
    val format =
        if (request.format != RenderFormat.AUTO) {
            request.format
        } else {
            request.outPathHint?.let { RenderFormat.fromExtension(it) } ?: RenderFormat.AUTO
        }
    return format == RenderFormat.SVG || format == RenderFormat.PNG || format == RenderFormat.AUTO
}

/**
 * Evaluate -> detect geometry -> resolve container -> render bytes -> close shapes.
 * The single implementation of docs/adr/ADR-0011-headless-preview-rendering.adoc's
 * Container-Regel and Pflicht-Fallback, shared by `kstep render` (`kstep-cli`) and
 * `kstep asciidoc` (`kstep-docs/kstep-asciidoc`) -- see ADR-0019 for why this was extracted
 * rather than copied.
 *
 * NEVER calls `exitProcess`, never writes a file, never prints. Every `OcctShape` the produced
 * model registered is closed before this returns, on every path (success, notice, and
 * exception), via a `finally` -- unlike the pre-extraction code, no `System.exit` can skip it.
 */
object PreviewRenderer {
    /** Fewest and most pictures of one motion sequence (ADR-0228). */
    const val MIN_MOTION_PICTURES: Int = 2
    const val MAX_MOTION_PICTURES: Int = 600

    private val logger = KotlinLogging.logger {}

    fun render(request: PreviewRequest): PreviewOutcome {
        if (request.width < RenderLimits.MIN_DIMENSION_PX ||
            request.width > RenderLimits.MAX_DIMENSION_PX ||
            request.height < RenderLimits.MIN_DIMENSION_PX ||
            request.height > RenderLimits.MAX_DIMENSION_PX
        ) {
            return PreviewOutcome.InvalidRequest(
                "Error: --width/--height must each be between ${RenderLimits.MIN_DIMENSION_PX} and " +
                    "${RenderLimits.MAX_DIMENSION_PX}, got ${request.width}x${request.height}",
            )
        }
        if (request.width.toLong() * request.height.toLong() > RenderLimits.MAX_TOTAL_PIXELS) {
            return PreviewOutcome.InvalidRequest(
                "Error: --width * --height must not exceed ${RenderLimits.MAX_TOTAL_PIXELS} pixels, " +
                    "got ${request.width}x${request.height}",
            )
        }

        val target =
            if (request.format != RenderFormat.AUTO) {
                request.format
            } else {
                request.outPathHint?.let { RenderFormat.fromExtension(it) }
            }
        request.meshToleranceMm?.let { tol ->
            if (!(tol.isFinite() && tol > 0.0)) {
                return PreviewOutcome.InvalidRequest(
                    "Error: --tolerance must be a finite number greater than 0, got $tol",
                )
            }
            if (target?.isMeshExport != true) {
                return PreviewOutcome.InvalidRequest("Error: --tolerance is only valid with -f stl or -f 3mf")
            }
        }
        if (request.requireWatertight && target?.isMeshExport != true) {
            return PreviewOutcome.InvalidRequest("Error: --require-watertight is only valid with -f stl or -f 3mf")
        }

        val evaluation = evalSource(request.source, request.parameters, request.standardValues)
        val dependencies = evaluation.dependencies
        return when (val outcome = evaluation.outcome) {
            is KStepScriptOutcome.Success -> renderSuccess(request, outcome.model, dependencies)
            is KStepScriptOutcome.RuntimeError ->
                if (outcome.exceptionClass == OCCT_UNAVAILABLE_EXCEPTION_CLASS ||
                    outcome.code == KStepScriptOutcomeCodes.SKETCH_SOLVER_UNAVAILABLE
                ) {
                    if (request.validateModel) {
                        // No model exists, so no verdict is possible; never read as valid (ADR-0024).
                        PreviewOutcome.ModelValidationFailed(
                            ModelValidationOutcome.Unavailable(
                                kind = UnavailableKind.EVALUATION_FAILED,
                                message =
                                    "the script could not run (native geometry kernel unavailable); " +
                                        "there is no model to validate",
                                exceptionClass = outcome.exceptionClass,
                            ),
                            dependencies,
                        )
                    } else {
                        renderNoModelOcctFallback(request, outcome, dependencies)
                    }
                } else {
                    PreviewOutcome.ScriptFailed(outcome, dependencies)
                }
            else -> PreviewOutcome.ScriptFailed(outcome, dependencies)
        }
    }

    /**
     * The pictures of one animation of the script (ADR-0228, ADR-0229), handed to [sink] one by one. Withheld values
     * are checked before anything is measured; every shape is closed before this returns, on every path. Exceptions of
     * [sink] are passed on unchanged.
     */
    fun renderMotionPictures(
        request: MotionPicturesRequest,
        sink: MotionPictureSink,
    ): MotionPicturesOutcome {
        if (request.frames !in MIN_MOTION_PICTURES..MAX_MOTION_PICTURES ||
            request.width !in RenderLimits.MIN_DIMENSION_PX..RenderLimits.MAX_DIMENSION_PX ||
            request.height !in RenderLimits.MIN_DIMENSION_PX..RenderLimits.MAX_DIMENSION_PX ||
            request.width.toLong() * request.height > RenderLimits.MAX_TOTAL_PIXELS
        ) {
            return MotionPicturesOutcome.Refused(null, "the number or size of the pictures is out of range")
        }
        val outcome = evalSource(request.source, emptyMap(), StandardValueFiles.NONE).outcome
        if (outcome !is KStepScriptOutcome.Success) return MotionPicturesOutcome.ScriptFailed(outcome)
        val model = outcome.model
        return try {
            motionPictures(request, model, sink)
        } finally {
            closeShapes(model)
        }
    }

    private fun motionPictures(
        request: MotionPicturesRequest,
        model: KStepModel,
        sink: MotionPictureSink,
    ): MotionPicturesOutcome {
        val display = model.display
        // First of all: nothing of a run with withheld values is measured or drawn.
        if (display.withholds) return MotionPicturesOutcome.Withheld

        fun refused(
            code: String?,
            message: String?,
        ) = MotionPicturesOutcome.Refused(code, display.clean(message.orEmpty()))

        if (request.animation != PictureAnimation.MOTION && request.joint != null) {
            return refused(null, "a joint can only be chosen for a motion")
        }

        val content: RenderContent.Geometry
        val warnings: List<String>
        var travel: Travel? = null
        var freedom: PreviewFreedom? = null
        try {
            // Before the geometry, so that a wrong joint is reported first.
            if (request.animation == PictureAnimation.MOTION) travel = Travel.of(model.mechanisms, request.joint)
            val resolved =
                resolveContent(model, OcctKernel.availability(), request.width, request.height, null, preview = true)
            content =
                resolved.first as? RenderContent.Geometry ?: return refused(
                    null,
                    (resolved.first as? RenderContent.Notice)?.let { noticeReason(it.reason) }
                        ?: "the script gives no geometry",
                )
            warnings = resolved.second
            if (content.instances.isEmpty()) {
                when (request.animation) {
                    PictureAnimation.MOTION ->
                        return refused(null, "the script places no assembly, so there is nothing that could move")
                    PictureAnimation.EXPLOSION -> return refused(null, EXPLOSION_NEEDS_PARTS)
                    PictureAnimation.TURNTABLE, PictureAnimation.SECTION -> Unit
                }
            }
            freedom =
                travel?.let {
                    motionAtEvenValues(
                        it,
                        model.roots,
                        model.shapes.map { shape -> shape.productDefinition },
                        model.placements,
                        content.instances,
                        request.frames,
                    )
                }
        } catch (e: TravelException) {
            return refused(e.code, e.message)
        } catch (e: KinematicsException) {
            return refused(e.code, e.message)
        } catch (e: ShapeExportException) {
            return refused(null, e.message)
        } catch (e: Refused) {
            return refused(null, motionRefusalText(e.reason))
        } catch (e: IllegalArgumentException) {
            return refused(null, "a position could not be computed")
        } catch (e: IllegalStateException) {
            return refused(null, "a position could not be computed")
        }
        val base = content.colored ?: MeshComposition.mergeColored(listOf(PlacedMesh(content.mesh)))
        val moved = freedom
        val range = travel
        if (moved != null && range != null) {
            try {
                writeMotionPictures(
                    base,
                    content.partSpans,
                    moved,
                    request.width,
                    request.height,
                    request.checkCancelled,
                    sink,
                )
            } catch (e: Refused) {
                return refused(null, motionRefusalText(e.reason))
            }
            return MotionPicturesOutcome.Done(
                ShownAnimation.Travel(moved.joint, moved.unit, range.from, range.to, moved.held),
                frames = moved.stops.size,
                warnings = warnings.map(display::clean),
            )
        }
        var section: SectionPlan? = null
        var shown: ShownAnimation = ShownAnimation.Turntable
        val count: Int
        val drawn: Boolean
        try {
            val sequence =
                when (request.animation) {
                    PictureAnimation.EXPLOSION -> {
                        val plan = explosionPlan(base, content.partSpans, request.frames)
                        shown = ShownAnimation.Explosion(plan.parts, plan.moving)
                        plan.sequence
                    }
                    PictureAnimation.SECTION -> {
                        val plan =
                            sectionPlan(
                                base,
                                content.partSpans,
                                request.sectionAxis,
                                request.frames,
                                request.checkCancelled,
                            )
                        section = plan
                        shown = ShownAnimation.Section(request.sectionAxis, plan.from, plan.to)
                        plan.sequence
                    }
                    // a motion was drawn above
                    PictureAnimation.TURNTABLE, PictureAnimation.MOTION -> turntableSequence(base, request.frames)
                }
            count = sequence.count
            // Only AnimationRefused is caught: what the sink and checkCancelled throw reaches the caller unchanged.
            drawn = sequence.write(request.width, request.height, request.checkCancelled, sink)
        } catch (e: AnimationRefused) {
            return refused(null, e.message)
        }
        if (!drawn) return refused(null, "nothing of the model can be drawn")
        return MotionPicturesOutcome.Done(
            shown,
            frames = count,
            warnings = warnings.map(display::clean) + listOfNotNull(section?.uncappedWarning(content.partSpans)),
        )
    }

    private fun noticeReason(reason: String): String =
        if (reason == RenderFallbackReasons.OCCT_UNAVAILABLE) {
            "the geometry kernel (OCCT) is not available"
        } else {
            "the geometry of the script could not be drawn ($reason)"
        }

    private fun motionRefusalText(reason: MotionRefusal): String =
        when (reason) {
            MotionRefusal.TOO_LARGE -> "the motion is too large: at most 4096 parts and 32 groups of moving parts"
            MotionRefusal.PLACEMENT_LIMIT -> "a position is outside the placement limits"
            MotionRefusal.NO_PARTS -> "no drawn part moves"
            MotionRefusal.NO_RANGE, MotionRefusal.NO_TRAVEL -> "the joint has no travel"
        }

    private fun evalSource(
        source: PreviewSource,
        parameters: Map<String, Double>,
        standardValues: StandardValueFiles,
    ): RecordedEvaluation =
        when (source) {
            is PreviewSource.ScriptFile -> KStepScriptHost.evalRecording(source.file, parameters, standardValues)
            is PreviewSource.InlineScript ->
                RecordedEvaluation(KStepScriptHost.eval(source.code, source.displayName, parameters), emptyList())
            is PreviewSource.BufferScript ->
                KStepScriptHost.evalRecording(
                    source.code,
                    source.displayName,
                    source.scriptDir,
                    parameters,
                    standardValues = standardValues,
                )
        }

    private fun renderSuccess(
        request: PreviewRequest,
        model: KStepModel,
        dependencies: List<String>,
    ): PreviewOutcome {
        try {
            var validation: ModelValidationResult? = null
            if (request.validateModel) {
                when (val verdict = model.validateModel()) {
                    is ModelValidationOutcome.Checked ->
                        if (verdict.result.isValid) {
                            validation = verdict.result
                        } else {
                            return PreviewOutcome.ModelValidationFailed(verdict, dependencies)
                        }
                    is ModelValidationOutcome.Unavailable ->
                        return PreviewOutcome.ModelValidationFailed(verdict, dependencies)
                }
            }
            // ADR-0218: the positioned model shares the shapes, which are closed once below.
            var positioned = model
            var position: SolvedPosition? = null
            request.at?.let { at ->
                try {
                    val result = model.at(at)
                    positioned = result.model
                    position = result.position
                } catch (e: KinematicsException) {
                    return PreviewOutcome.PositionFailed(
                        e.code,
                        model.display.clean(e.message.orEmpty()),
                        dependencies,
                    )
                }
            }
            val occt = OcctKernel.availability()
            val (content, warnings) =
                resolveContent(
                    positioned,
                    occt,
                    request.width,
                    request.height,
                    request.meshToleranceMm,
                    wantsPreviewMesh(request),
                )
            return finishRender(request, content, positioned, occt, warnings, dependencies, validation, position)
        } catch (e: IllegalArgumentException) {
            // ADR-0210: a refused mesh export names a part. Without a cause, which holds the text as it was.
            val message = e.message.orEmpty()
            val shown = model.display.clean(message)
            if (shown == message) throw e
            throw IllegalArgumentException(shown)
        } finally {
            closeShapes(model)
        }
    }

    /** Closes every triangulated shape [model] carries -- safe to call with `model = null` (the
     *  "no model at all" Pflicht-Fallback never has a shape to close) and safe to call more than
     *  once, since each individual close is itself wrapped in [runCatching]. */
    private fun closeShapes(model: KStepModel?) {
        model?.shapes?.forEach { assignment -> runCatching { assignment.shape.close() } }
    }

    /** The "no model at all" half of the Pflicht-Fallback -- see [OCCT_UNAVAILABLE_EXCEPTION_CLASS]. */
    private fun renderNoModelOcctFallback(
        request: PreviewRequest,
        outcome: KStepScriptOutcome.RuntimeError,
        dependencies: List<String>,
    ): PreviewOutcome {
        val occt = OcctKernel.availability()
        val content =
            RenderContent.Notice(
                PreviewSummary.noticeLines(request.source.displayName, outcome.message, occt, model = null),
                RenderFallbackReasons.OCCT_UNAVAILABLE,
            )
        return finishRender(
            request,
            content,
            model = null,
            occt = occt,
            warnings = emptyList(),
            dependencies = dependencies,
        )
    }

    private fun finishRender(
        request: PreviewRequest,
        content: RenderContent,
        model: KStepModel?,
        occt: OcctAvailability,
        warnings: List<String>,
        dependencies: List<String>,
        validation: ModelValidationResult? = null,
        position: SolvedPosition? = null,
    ): PreviewOutcome {
        val scriptName = request.source.displayName
        val format = resolveFormat(request, content)
        val produced =
            renderBytes(format, content, scriptName, model, occt, request.withStep, request.width, request.height)
        val bytes = produced.bytes
        val glbResult = produced.glb
        // ADR-0210: warnings name parts and indices of the script.
        val display = model?.display ?: DisplayText.NONE
        val meshExport = produced.meshExport?.let { withShownWarnings(it, display) }
        val parts = produced.parts
        val tree = produced.tree

        val contentKind =
            when (content) {
                is RenderContent.Geometry -> PreviewContentKind.GEOMETRY
                is RenderContent.Summary -> PreviewContentKind.SUMMARY
                is RenderContent.Notice -> PreviewContentKind.NOTICE
            }
        val geometryStats =
            if (content is RenderContent.Geometry) {
                PreviewGeometryStats(
                    shapeCount = content.shapeCount,
                    previewedShapeIndex = content.previewedShapeIndex,
                    projectedTriangleCount = content.triangles.size,
                    meshTriangleCount = content.mesh.triangleCount,
                    instanceCount = content.instanceCount ?: 1,
                    distinctShapeCount = content.distinctShapeCount ?: 1,
                )
            } else {
                null
            }
        val modelStats =
            model?.let {
                PreviewModelStats(
                    it.roots.size,
                    it.shapes.size,
                    it.hasGeometry,
                    it.sketches.size,
                )
            }

        val motion =
            if (request.includeMotion && request.at == null && position == null) {
                motionOf(format, content, model, produced, display)
            } else {
                null
            }

        return PreviewOutcome.Rendered(
            bytes = bytes,
            format = format,
            contentKind = contentKind,
            fallbackReason = (content as? RenderContent.Notice)?.reason,
            noticeLines = (content as? RenderContent.Notice)?.lines ?: emptyList(),
            occt = occt,
            model = modelStats,
            geometry = geometryStats,
            glb = glbResult,
            warnings = warnings.map(display::clean) + (meshExport?.warnings ?: emptyList()),
            meshExport = meshExport,
            parts = parts,
            tree = tree,
            exportTargets = model?.exportTargets.orEmpty().map { RenderedExportTarget(it.format.id, it.fileName) },
            dependencies = dependencies,
            validation = validation,
            standardValues = model?.standardValues.orEmpty(),
            position = position,
            positionMechanism = position?.let { display.clean(it.mechanism.name) },
            withholds = display.withholds,
            motion = motion,
            configuration = if (request.includeConfiguration) model?.let(::projectConfiguration) else null,
        )
    }

    // ADR-0225: an extra of the desktop preview. It must never fail the preview; no message is logged.
    private fun motionOf(
        format: RenderFormat,
        content: RenderContent,
        model: KStepModel?,
        produced: ProducedBytes,
        display: DisplayText,
    ): PreviewMotion? {
        if (format != RenderFormat.GLB || content !is RenderContent.Geometry || model == null) return null
        val partOfSpan = produced.partOfSpan ?: return null
        return try {
            motionFrames(
                mechanisms = model.mechanisms,
                roots = model.roots,
                withBody = model.shapes.map { it.productDefinition },
                placements = model.placements,
                instances = content.instances,
                partOfInstance = partOfSpan,
                partCount = produced.parts?.size ?: 0,
                withholds = display.withholds,
            )
        } catch (e: RuntimeException) {
            logger.warn { "the motion of the preview was not prepared (${e::class.simpleName})" }
            null
        }
    }

    private fun withShownWarnings(
        export: MeshExportResult,
        display: DisplayText,
    ): MeshExportResult {
        val warnings = export.warnings.map(display::clean)
        if (warnings == export.warnings) return export
        return MeshExportResult(
            bytes = export.bytes,
            format = export.format,
            triangleCount = export.triangleCount,
            vertexCount = export.vertexCount,
            droppedTriangleCount = export.droppedTriangleCount,
            partCount = export.partCount,
            buildItemCount = export.buildItemCount,
            watertight = export.watertight,
            openEdgeCount = export.openEdgeCount,
            nonManifoldEdgeCount = export.nonManifoldEdgeCount,
            colorsDropped = export.colorsDropped,
            warnings = warnings,
        )
    }

    /** @return the resolved content plus any non-fatal warnings the caller should print (the
     *  no-structure multi-shape R-3 warning, shapes outside the assembly) -- kept out of this
     *  function's own I/O so this module stays print-free (see this file's own top-level KDoc). */
    private fun resolveContent(
        model: KStepModel,
        occt: OcctAvailability,
        width: Int,
        height: Int,
        toleranceMm: Double?,
        preview: Boolean,
    ): Pair<RenderContent, List<String>> {
        if (!model.hasGeometry) {
            return RenderContent.Summary to emptyList()
        }
        val warnings = mutableListOf<String>()

        fun notice(
            message: String,
            reason: String,
        ) = RenderContent.Notice(PreviewSummary.noticeLines("(script)", message, occt, model), reason) to warnings

        val expansion =
            try {
                AssemblyInstanceExpander.expand(
                    model.roots,
                    model.shapes.map { it.productDefinition },
                    // sketch products are not drawn in the preview (ADR-0144): their placements are not an error here
                    model.placements.filter { p ->
                        model.sketches.none { it.productDefinition === p.usage.relatedProductDefinition }
                    },
                )
            } catch (e: ShapeExportException) {
                return notice(e.message ?: "invalid assembly placement", RenderFallbackReasons.PLACEMENT_INVALID)
            }
        val assembly = expansion.instances.isNotEmpty()
        if (!assembly && model.shapes.size > 1) {
            warnings +=
                "kstep render: model carries ${model.shapes.size} shape(s) but no assembly usage places them; " +
                "previewing shape 1 of ${model.shapes.size} -- without an assembly structure a combined " +
                "preview would overlay all shapes at the origin (see " +
                "docs/adr/ADR-0035-placement-aware-render.adoc; ADR-0011, R-3)."
        }
        val content =
            try {
                if (assembly) {
                    val unplaced = model.shapes.size - identityCount(expansion.instances)
                    if (unplaced > 0) {
                        warnings +=
                            "kstep render: $unplaced shape(s) are not part of the assembly structure and are " +
                            "not drawn (see docs/adr/ADR-0035-placement-aware-render.adoc)."
                    }
                    assemblyGeometry(model, expansion.instances, width, height, toleranceMm, warnings, preview)
                } else {
                    val first = model.shapes.first()
                    val styled = triangulateStyled(first.shape, first.style, toleranceMm, warnings, preview)
                    val mesh = styled.mesh
                    val faceColoring = styled.coloring
                    val colour = first.style.colour
                    val singlePart =
                        listOf(
                            MeshExportPart(
                                "${first.productDefinition.id}",
                                mesh,
                                colour?.toMeshColor() ?: MeshColor.NEUTRAL,
                                listOf(Placement.IDENTITY),
                            ),
                        )
                    if (colour == null && faceColoring == null) {
                        val triangles = MeshProjection.project(mesh, width.toDouble(), height.toDouble())
                        RenderContent.Geometry(
                            mesh,
                            triangles,
                            model.shapes.size,
                            previewedShapeIndex = 0,
                            exportParts = singlePart,
                            partSpans =
                                listOf(
                                    single(first, mesh, MeshColor.NEUTRAL, model.shapeSourceLines.getOrNull(0)),
                                ),
                        )
                    } else {
                        val baseColour = colour?.toMeshColor() ?: MeshColor.NEUTRAL
                        val colored =
                            MeshComposition.mergeColored(
                                listOf(PlacedMesh(mesh, color = baseColour)),
                                listOf(faceColoring),
                            )
                        val triangles = MeshProjection.project(colored, width.toDouble(), height.toDouble())
                        RenderContent.Geometry(
                            colored.mesh,
                            triangles,
                            model.shapes.size,
                            previewedShapeIndex = 0,
                            colored = colored,
                            exportParts = singlePart,
                            partSpans =
                                listOf(
                                    single(first, mesh, baseColour, model.shapeSourceLines.getOrNull(0)),
                                ),
                        )
                    }
                }
            } catch (e: OcctUnavailableException) {
                return notice(e.message ?: "OCCT unavailable", RenderFallbackReasons.OCCT_UNAVAILABLE)
            } catch (e: ShapeExportException) {
                return notice(e.message ?: "invalid assembly placement", RenderFallbackReasons.PLACEMENT_INVALID)
            } catch (e: IllegalStateException) {
                return notice(
                    "shape already closed by the script before rendering: ${e.message}",
                    RenderFallbackReasons.SHAPE_CLOSED_BY_SCRIPT,
                )
            } catch (e: OcctGeometryException) {
                return notice(e.message ?: "triangulation failed", RenderFallbackReasons.TRIANGULATION_FAILED)
            } catch (e: IllegalArgumentException) {
                // OcctShape.triangulate() also documents @throws IllegalArgumentException for the
                // native MAX_TRIANGLES guard -- see the pre-extraction RenderCommand.kt's identical
                // catch clause for the full reasoning; preserved verbatim here.
                return notice(e.message ?: "triangulation failed", RenderFallbackReasons.TRIANGULATION_FAILED)
            }
        return content to warnings
    }

    private fun identityCount(instances: List<PlacedInstance>): Int {
        val seen = IdentityHashMap<ProductDefinition, Boolean>()
        for (i in instances) seen[i.productDefinition] = true
        return seen.size
    }

    /**
     * Builds the merged world-space geometry of a placed assembly (ADR-0035): every distinct shaped
     * definition is triangulated exactly once, then placed once per instance. The running triangle
     * total is checked after each triangulation, BEFORE [MeshComposition.merge] allocates anything.
     */
    private fun assemblyGeometry(
        model: KStepModel,
        instances: List<PlacedInstance>,
        width: Int,
        height: Int,
        toleranceMm: Double?,
        warnings: MutableList<String>,
        preview: Boolean,
    ): RenderContent.Geometry {
        val shapeOf = IdentityHashMap<ProductDefinition, ShapeAssignment>()
        for (assignment in model.shapes) {
            if (shapeOf.put(assignment.productDefinition, assignment) != null) {
                throw ShapeExportException(
                    "more than one shape is bound to product definition '${assignment.productDefinition.id}'; " +
                        "exactly one shape per product definition is supported -- combine several bodies with " +
                        "OcctKernel.compound(...) (ADR-0036)",
                )
            }
        }
        // First-appearance order, so triangulation (and any failure) is deterministic.
        val instanceCountOf = IdentityHashMap<ProductDefinition, Int>()
        val distinctInOrder = mutableListOf<ProductDefinition>()
        for (instance in instances) {
            val pd = instance.productDefinition
            val previous = instanceCountOf.put(pd, (instanceCountOf[pd] ?: 0) + 1)
            if (previous == null) distinctInOrder += pd
        }
        val meshOf = IdentityHashMap<ProductDefinition, TriangleMesh>()
        // Face colours (ADR-0119) are per definition, like the shared mesh: every instance of a part shows them.
        val faceColoringOf = IdentityHashMap<ProductDefinition, PartFaceColoring>()
        var total = 0L
        for (pd in distinctInOrder) {
            val count = instanceCountOf.getValue(pd)
            val assignment = shapeOf.getValue(pd)
            // The whole drawing shares the preview budget: a part placed `count` times may use 1/count of what is
            // left, so a big assembly falls back to the export mesh instead of multiplying the finer mesh
            // (ADR-0165, D3). Parts over budget keep the export mesh, exactly as before.
            val perPartBudget = ((PreviewMeshing.MAX_PREVIEW_TRIANGLES - total) / count).toInt().coerceAtLeast(1)
            val styled =
                triangulateStyled(assignment.shape, assignment.style, toleranceMm, warnings, preview, perPartBudget)
            val mesh = styled.mesh
            styled.coloring?.let { faceColoringOf[pd] = it }
            meshOf[pd] = mesh
            total += mesh.triangleCount.toLong() * count
            require(total <= OcctKernel.MAX_TRIANGLES) {
                "placed assembly exceeds the limit of ${OcctKernel.MAX_TRIANGLES} triangles " +
                    "(at least $total over ${instances.size} instance(s))"
            }
        }
        // Instance colours (ADR-0045): keyed by usage identity (NAUO ids are not guaranteed unique); they win over the
        // part colour, alpha included (the winning source supplies its whole colour, Welle Y).
        val styleOf = IdentityHashMap<NextAssemblyUsageOccurrence, StepColour>()
        for (style in model.usageStyles) styleOf[style.usage] = style.colour

        // own occurrence colour > colour of the part > colours of outer sub-assembly occurrences, innermost first
        // (ADR-0046 D5, the order OCCT's own presentation logic measures)
        fun outerColour(instance: PlacedInstance): StepColour? {
            for (i in instance.usagePath.size - 2 downTo 0) styleOf[instance.usagePath[i]]?.let { return it }
            return null
        }

        fun colourOf(instance: PlacedInstance): StepColour? =
            instance.usage?.let { styleOf[it] }
                ?: shapeOf.getValue(instance.productDefinition).style.colour
                ?: outerColour(instance)
        val anyColour =
            faceColoringOf.isNotEmpty() ||
                shapeOf.values.any { it.style.colour != null } ||
                instances.any { colourOf(it) != null }
        val parts =
            instances.map { instance ->
                PlacedMesh(
                    meshOf.getValue(instance.productDefinition),
                    instance.placement.toGeometryPlacement(),
                    colourOf(instance)?.toMeshColor() ?: MeshColor.NEUTRAL,
                )
            }
        val colored =
            if (anyColour) {
                MeshComposition.mergeColored(parts, instances.map { faceColoringOf[it.productDefinition] })
            } else {
                null
            }
        val merged = colored?.mesh ?: MeshComposition.merge(parts)
        // Export parts (ADR-0049): one per distinct (mesh identity, colour), first-seen order, all placements.
        val exportOrder = mutableListOf<Triple<ProductDefinition, MeshColor, MutableList<Placement>>>()
        for ((i, instance) in instances.withIndex()) {
            val part = parts[i]
            val existing =
                exportOrder.firstOrNull {
                    it.first === instance.productDefinition && it.second == part.color
                }
            if (existing != null) {
                existing.third += part.placement
            } else {
                exportOrder += Triple(instance.productDefinition, part.color, mutableListOf(part.placement))
            }
        }
        val exportParts =
            exportOrder.map { (pd, colour, placements) ->
                MeshExportPart("${pd.id}", meshOf.getValue(pd), colour, placements)
            }
        // Script lines (ADR-0091): the instance's own place(...) call, else the shape(...) call of its part.
        val shapeLineOf = IdentityHashMap<ProductDefinition, Int>()
        for ((i, assignment) in model.shapes.withIndex()) {
            model.shapeSourceLines.getOrNull(i)?.let { shapeLineOf[assignment.productDefinition] = it }
        }
        val placeLineOf = IdentityHashMap<NextAssemblyUsageOccurrence, Int>()
        for ((i, placement) in model.placements.withIndex()) {
            model.placementSourceLines.getOrNull(i)?.let { placeLineOf[placement.usage] = it }
        }
        val spans = ArrayList<PartSpan>(instances.size)
        var cursor = 0
        for ((i, instance) in instances.withIndex()) {
            val count = parts[i].mesh.triangleCount
            spans +=
                PartSpan(
                    partDisplayName(instance.productDefinition),
                    cursor,
                    count,
                    parts[i].placement,
                    parts[i].color,
                    instance.usage?.let { placeLineOf[it] } ?: shapeLineOf[instance.productDefinition],
                )
            cursor += count
        }
        val chains =
            instances.mapIndexed { i, instance ->
                val path = instance.usagePath
                val rootPd =
                    (path.firstOrNull()?.relatingProductDefinition as? ProductDefinition)
                        ?: instance.productDefinition
                InstanceChain(
                    rootKey = rootPd,
                    rootName = partDisplayName(rootPd),
                    steps =
                        path.map { usage ->
                            val related = usage.relatedProductDefinition as? ProductDefinition
                            ChainStep(usage, related?.let { partDisplayName(it) } ?: usage.name.ifEmpty { usage.id })
                        },
                    leafName = spans[i].name,
                    leafSpan = i,
                )
            }
        val triangles =
            if (colored != null) {
                MeshProjection.project(colored, width.toDouble(), height.toDouble())
            } else {
                MeshProjection.project(merged, width.toDouble(), height.toDouble())
            }
        return RenderContent.Geometry(
            merged,
            triangles,
            model.shapes.size,
            previewedShapeIndex = 0,
            instanceCount = instances.size,
            distinctShapeCount = instanceCountOf.size,
            colored = colored,
            exportParts = exportParts,
            partSpans = spans,
            rawTree = buildAssemblyTree(chains),
            instances = instances,
        )
    }

    private fun resolveFormat(
        request: PreviewRequest,
        content: RenderContent,
    ): RenderFormat {
        if (request.format != RenderFormat.AUTO) return request.format
        request.outPathHint?.let { RenderFormat.fromExtension(it)?.let { fromExt -> return fromExt } }
        return if (content is RenderContent.Geometry) RenderFormat.SVG else RenderFormat.TEXT
    }

    /** @return the rendered bytes, plus the [GlbWriteResult] when [format] is [RenderFormat.GLB]
     *  (`null` for every other format, which has nothing analogous to report). */
    private fun renderBytes(
        format: RenderFormat,
        content: RenderContent,
        scriptName: String,
        model: KStepModel?,
        occt: OcctAvailability,
        withStep: Boolean,
        width: Int,
        height: Int,
    ): ProducedBytes {
        // Lazy for the same reason the pre-extraction writeContainer computed it lazily: a
        // `-f glb --with-step` render on real geometry never reads this at all (the GLB branch
        // sets summaryLines = emptyList() in that case) -- computing it eagerly would pay for a
        // full Part21Writer.write serialization of the whole model just to discard it.
        val lines by lazy {
            when (content) {
                is RenderContent.Geometry ->
                    PreviewSummary.modelLines(
                        scriptName,
                        requireNotNull(model) { "RenderContent.Geometry always carries a real model" },
                        occt,
                        withStep,
                        contentLines =
                            listOf(
                                "Geometry",
                                if (content.instanceCount != null) {
                                    "  assembly: ${content.instanceCount} instance(s) of " +
                                        "${content.distinctShapeCount} part(s)"
                                } else {
                                    "  previewed shape index ${content.previewedShapeIndex}"
                                },
                            ),
                    )
                is RenderContent.Summary ->
                    PreviewSummary.modelLines(
                        scriptName,
                        requireNotNull(model) { "RenderContent.Summary always carries a real model" },
                        occt,
                        withStep,
                    )
                is RenderContent.Notice -> content.lines
            }
        }
        return when (format) {
            RenderFormat.SVG -> {
                val svgBytes =
                    if (content is RenderContent.Geometry) {
                        MeshPreview.svgBytes(content.triangles, width, height)
                    } else {
                        TextCardRenderer.toSvg(lines, width, height).toByteArray(Charsets.UTF_8)
                    }
                ProducedBytes(svgBytes)
            }
            RenderFormat.PNG -> {
                if (content is RenderContent.Geometry) {
                    ProducedBytes(MeshPreview.pngBytes(content.triangles, width, height))
                } else {
                    val out = ByteArrayOutputStream()
                    val wrote = ImageIO.write(TextCardRenderer.toImage(lines, width, height), "png", out)
                    if (!wrote) {
                        throw PreviewEncodingException("no ImageIO writer available for 'png'")
                    }
                    ProducedBytes(out.toByteArray())
                }
            }
            RenderFormat.TEXT -> {
                ProducedBytes((lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
            }
            RenderFormat.GLB -> {
                // A full-text summary in `extras` only for the geometry-free case -- mirrors how
                // SVG/PNG paint the text card only when there is no triangle mesh to draw.
                val extras =
                    GlbExtras(
                        scriptName = scriptName,
                        summaryLines = if (content is RenderContent.Geometry) emptyList() else lines,
                    )
                val result =
                    if (content is RenderContent.Geometry) {
                        content.colored?.let { GlbWriter.write(it, extras) } ?: GlbWriter.write(content.mesh, extras)
                    } else {
                        GlbWriter.writeEmptyScene(extras)
                    }
                val mapped =
                    if (content is RenderContent.Geometry) {
                        mapSpansToGlbIndexed(content.partSpans, result.keptSourceTriangles)
                    } else {
                        null
                    }
                val tree = mapped?.let { (content as RenderContent.Geometry).rawTree?.reindexed(it.second) }
                ProducedBytes(
                    result.bytes,
                    glb = result,
                    parts = mapped?.first,
                    tree = tree,
                    partOfSpan = mapped?.second,
                )
            }
            RenderFormat.STL, RenderFormat.THREE_MF -> {
                // ADR-0049 D9: a printer file is NEVER a text card or an empty model -- no geometry means no bytes.
                if (content is RenderContent.Geometry) {
                    val scene = MeshExportScene(scriptName, content.exportParts)
                    val result =
                        if (format == RenderFormat.STL) StlWriter.write(scene) else ThreeMfWriter.write(scene)
                    ProducedBytes(result.bytes, meshExport = result)
                } else {
                    ProducedBytes(ByteArray(0))
                }
            }
            RenderFormat.AUTO -> error("unreachable -- format must be resolved before renderBytes")
        }
    }
}
