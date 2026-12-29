package dev.kstep.preview.drawing

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.Placement
import dev.kstep.geometry.RevolutionFace
import dev.kstep.geometry.drawing.CutSide
import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingLimits
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingSections
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.RevolutionAxes
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.preview.PreviewSource
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.CenterlineInput
import dev.kstep.render.drawing.DrawingDoesNotFitException
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.render.drawing.DrawingLayout
import dev.kstep.render.drawing.PartsListInput
import dev.kstep.render.drawing.SectionInput
import dev.kstep.render.dxf.DrawingDxfWriter
import dev.kstep.render.pdf.DrawingPdfWriter
import dev.kstep.render.png.DrawingPngWriter
import dev.kstep.render.svg.DrawingSvgWriter
import dev.kstep.script.BomException
import dev.kstep.script.DrawingSpec
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.RecordedEvaluation
import dev.kstep.script.topAssemblyDefinitions
import dev.kstep.shape.AssemblyInstanceExpander
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.toGeometryPlacement
import java.util.IdentityHashMap

/**
 * A request for the 2D drawing views of a script's shape (ADR-0166). [projection] and [views] override the script's
 * `drawing { }` block; `null` falls back to the block, then to the defaults (first angle, front/top/side).
 */
data class DrawingRequest(
    val source: PreviewSource,
    val projection: ProjectionMethod? = null,
    val views: List<DrawingView>? = null,
    /** Adds the isometric view to the resolved views (the CLI's `--isometric`). */
    val addIsometric: Boolean = false,
    /** Output format (ADR-0169); the CLI derives it from the `--out` extension. */
    val format: DrawingFormat = DrawingFormat.SVG,
    /** Sheet format (ADR-0170); `null` falls back to the script's `drawing { }` block, then to no sheet. */
    val sheet: DrawingSheet? = null,
    /** Scale request (ADR-0170); `null` falls back to the block, then to 1:1 (auto when a sheet is set). */
    val scale: ScaleChoice? = null,
    /** Title block (ADR-0171); `null` falls back to the script's block, then none. Needs a sheet, else ignored with a warning. */
    val titleBlock: TitleBlock? = null,
    /** Automatic dimensions (ADR-0172); `null` falls back to the script's block, then none. */
    val dimensions: DrawingDimensions? = null,
    /**
     * The full section views (ADR-0176, up to [DrawingLimits.MAX_DRAWING_SECTIONS] since ADR-0178); empty falls back
     * to the script's block, then none.
     */
    val sections: List<DrawingSection> = emptyList(),
    /** Automatic centre lines (ADR-0180); `null` falls back to the script's block, then none. */
    val centerlines: Boolean? = null,
    /** PNG pixel width (ADR-0181); only valid with [format] PNG, `null` means the default of 3600. */
    val pngWidth: Int? = null,
    /** A parts list above the title block (ADR-0215); `false` = the script's block decides. */
    val partsList: Boolean = false,
)

/** Line counts of one drawn view. */
data class DrawingViewStats(
    val view: DrawingView,
    val directionId: String,
    val visible: Int,
    val hidden: Int,
)

/** What the section of a drawing consists of (ADR-0176). */
data class DrawingSectionStats(
    val name: String,
    val directionId: String,
    val parentView: DrawingView,
    val visible: Int,
    val hidden: Int,
    val hatchLines: Int,
    val cutAreaMm2: Double,
)

enum class DrawingErrorKind(
    val id: String,
) {
    NO_SHAPE("drawing_no_shape"),
    GEOMETRY_UNAVAILABLE("geometry_unavailable"),
    LIMIT_EXCEEDED("drawing_limit_exceeded"),
    FAILED("drawing_failed"),
    INVALID_REQUEST("invalid_request"),
    EMPTY("drawing_empty"),
    DOES_NOT_FIT("drawing_does_not_fit"),
}

sealed interface DrawingOutcome {
    class Rendered(
        /** The encoded drawing: UTF-8 SVG, a PDF, an ASCII DXF or a greyscale PNG, according to [format]. */
        val document: ByteArray,
        val format: DrawingFormat,
        val projection: ProjectionMethod,
        val stats: List<DrawingViewStats>,
        val warnings: List<String>,
        /** Number of placed instances drawn in the one hidden-line pass (ADR-0167). */
        val instances: Int = 1,
        /** The scale the views were drawn at, e.g. `1:2` (`1:1` without a sheet or scale). */
        val scale: String = "1:1",
        /** The sheet label such as `A3 landscape`, or `null` without a sheet. */
        val sheet: String? = null,
        /** The section (ADR-0176); empty unless one was requested. */
        val sections: List<DrawingSectionStats> = emptyList(),
    ) : DrawingOutcome

    data class ScriptFailed(
        val outcome: KStepScriptOutcome,
    ) : DrawingOutcome

    data class Failed(
        val kind: DrawingErrorKind,
        val message: String,
    ) : DrawingOutcome
}

/** One drawn instance: [shape] (owned by the caller, never closed by the renderer) moved by [placement]. [label] is for messages only. */
class DrawingInstance(
    val shape: OcctShape,
    val placement: Placement,
    val label: String,
)

private const val OCCT_UNAVAILABLE_EXCEPTION_CLASS = "dev.kstep.geometry.OcctUnavailableException"

/**
 * Evaluates a script, projects its shape into the requested views with hidden lines, lays the views out and writes
 * the SVG bytes. Never prints, never exits, and closes every shape the script registered (like `PreviewRenderer`).
 */
object DrawingRenderer {
    fun render(request: DrawingRequest): DrawingOutcome {
        checkViews(request.views)?.let { return it }
        checkPngWidth(request.format, request.pngWidth)?.let { return it }
        val evaluation = evalSource(request.source)
        return when (val outcome = evaluation.outcome) {
            is KStepScriptOutcome.Success -> renderModel(request, outcome.model)
            is KStepScriptOutcome.RuntimeError ->
                if (outcome.exceptionClass == OCCT_UNAVAILABLE_EXCEPTION_CLASS) {
                    DrawingOutcome.Failed(
                        DrawingErrorKind.GEOMETRY_UNAVAILABLE,
                        "the native geometry kernel is unavailable; a drawing needs OpenCascade",
                    )
                } else {
                    DrawingOutcome.ScriptFailed(outcome)
                }
            else -> DrawingOutcome.ScriptFailed(outcome)
        }
    }

    private fun evalSource(source: PreviewSource): RecordedEvaluation =
        when (source) {
            is PreviewSource.ScriptFile -> KStepScriptHost.evalRecording(source.file)
            is PreviewSource.InlineScript ->
                RecordedEvaluation(
                    KStepScriptHost.eval(source.code, source.displayName),
                    emptyList(),
                )
            is PreviewSource.BufferScript ->
                KStepScriptHost.evalRecording(
                    source.code,
                    source.displayName,
                    source.scriptDir,
                )
        }

    private fun checkPngWidth(
        format: DrawingFormat,
        pngWidth: Int?,
    ): DrawingOutcome.Failed? =
        when {
            pngWidth == null -> null
            format != DrawingFormat.PNG ->
                DrawingOutcome.Failed(DrawingErrorKind.INVALID_REQUEST, "a PNG width needs PNG output")
            pngWidth !in RenderLimits.DRAWING_PNG_MIN_WIDTH..RenderLimits.DRAWING_PNG_MAX_WIDTH ->
                DrawingOutcome.Failed(
                    DrawingErrorKind.INVALID_REQUEST,
                    "the PNG width must be ${RenderLimits.DRAWING_PNG_MIN_WIDTH}.." +
                        "${RenderLimits.DRAWING_PNG_MAX_WIDTH} pixels",
                )
            else -> null
        }

    private fun checkViews(views: List<DrawingView>?): DrawingOutcome.Failed? =
        if (views != null && (views.isEmpty() || views.toSet().size != views.size)) {
            DrawingOutcome.Failed(DrawingErrorKind.INVALID_REQUEST, "views must be non-empty and distinct")
        } else {
            null
        }

    private fun resolveViews(
        projection: ProjectionMethod?,
        views: List<DrawingView>?,
        addIsometric: Boolean,
        spec: dev.kstep.script.DrawingSpec?,
    ): Pair<ProjectionMethod, List<DrawingView>> {
        val method = projection ?: spec?.projection ?: ProjectionMethod.FIRST_ANGLE
        val baseViews = views ?: spec?.views ?: dev.kstep.script.DrawingSpec.DEFAULT_VIEWS
        val all =
            if (addIsometric &&
                DrawingView.ISOMETRIC !in baseViews
            ) {
                baseViews + DrawingView.ISOMETRIC
            } else {
                baseViews
            }
        return method to all
    }

    /**
     * Draws a STEP file's placed geometry (ADR-0167): every occurrence of [model] with geometry, placed by its global
     * placement, in one hidden-line pass. Does NOT close [model]; the caller owns it. An occurrence with a non-rigid
     * placement (scaling, reflection) fails the drawing (fail closed); a part without geometry is skipped with a warning.
     */
    fun renderImported(
        model: ImportedStepModel,
        projection: ProjectionMethod?,
        views: List<DrawingView>?,
        addIsometric: Boolean,
        format: DrawingFormat = DrawingFormat.SVG,
        sheet: DrawingSheet? = null,
        scale: ScaleChoice? = null,
        titleBlock: TitleBlock? = null,
        dimensions: DrawingDimensions? = null,
        sections: List<DrawingSection> = emptyList(),
        centerlines: Boolean = false,
        pngWidth: Int? = null,
    ): DrawingOutcome {
        checkViews(views)?.let { return it }
        checkPngWidth(format, pngWidth)?.let { return it }
        val (method, resolved) = resolveViews(projection, views, addIsometric, null)
        val warnings = mutableListOf<String>()
        val instances = mutableListOf<DrawingInstance>()
        var withoutGeometry = 0
        for (occurrence in model.occurrences) {
            val part = model.parts.getOrNull(occurrence.partIndex)
            val shape = part?.shape
            if (shape == null) {
                withoutGeometry++
                continue
            }
            val label = clean(occurrence.path.joinToString("/")).take(MAX_LABEL_CHARS)
            val placement =
                occurrence.global.placement
                    ?: return DrawingOutcome.Failed(
                        DrawingErrorKind.FAILED,
                        "occurrence '$label' has a non-rigid placement (scaling, reflection or numeric noise); " +
                            "the drawing cannot place it",
                    )
            instances += DrawingInstance(shape, placement, label)
        }
        if (withoutGeometry > 0) {
            warnings += "kstep drawing: $withoutGeometry occurrence(s) have no geometry and are not drawn."
        }
        if (instances.isEmpty()) {
            return DrawingOutcome.Failed(DrawingErrorKind.NO_SHAPE, "the STEP file has no placed geometry")
        }
        return renderInstances(
            instances,
            method,
            resolved,
            warnings,
            format,
            sheet,
            scale,
            titleBlock,
            dimensions,
            sections,
            centerlines,
            pngWidth,
        )
    }

    private fun renderModel(
        request: DrawingRequest,
        model: KStepModel,
    ): DrawingOutcome {
        try {
            val spec = model.drawing
            val (method, views) = resolveViews(request.projection, request.views, request.addIsometric, spec)
            val warnings = mutableListOf<String>()
            if (model.shapes.isEmpty()) {
                return DrawingOutcome.Failed(
                    DrawingErrorKind.NO_SHAPE,
                    "the script registers no shape; a drawing needs a solid (sketches are drawn with svg(...) in export { })",
                )
            }
            val instances: List<DrawingInstance>
            // True when the drawing is an expansion of the assembly structure (ADR-0234).
            var assembled = false
            // The part numbers that appear in the views, for the warning of the parts list (ADR-0215).
            val drawnNumbers = HashSet<String>()
            if (spec?.part != null) {
                val assignment =
                    model.shapes.firstOrNull { it.productDefinition === spec.part }
                        ?: return DrawingOutcome.Failed(
                            DrawingErrorKind.NO_SHAPE,
                            "the part named in drawing(of = ...) has no shape",
                        )
                instances = listOf(DrawingInstance(assignment.shape, Placement.IDENTITY, "part"))
                drawnNumbers +=
                    assignment.productDefinition.formation.ofProduct.id
            } else {
                val expansion =
                    try {
                        AssemblyInstanceExpander.expand(
                            model.roots,
                            model.shapes.map { it.productDefinition },
                            // sketch products are not drawn (ADR-0144): their placements are not an error here
                            model.placements.filter { p ->
                                model.sketches.none { it.productDefinition === p.usage.relatedProductDefinition }
                            },
                        )
                    } catch (e: ShapeExportException) {
                        return DrawingOutcome.Failed(
                            DrawingErrorKind.FAILED,
                            "invalid assembly placement: ${clean(e.message)}",
                        )
                    }
                if (expansion.instances.isEmpty()) {
                    if (model.shapes.size > 1) {
                        warnings +=
                            "kstep drawing: the model has ${model.shapes.size} shapes; drawing shape 1 only (use drawing(of = ...))."
                    }
                    instances = listOf(DrawingInstance(model.shapes.first().shape, Placement.IDENTITY, "shape 1"))
                    drawnNumbers +=
                        model.shapes
                            .first()
                            .productDefinition.formation.ofProduct.id
                } else {
                    assembled = true
                    val shapeOf =
                        IdentityHashMap<ProductDefinition, ShapeAssignment>()
                    for (assignment in model.shapes) {
                        if (shapeOf.put(assignment.productDefinition, assignment) != null) {
                            return DrawingOutcome.Failed(
                                DrawingErrorKind.FAILED,
                                "more than one shape is bound to product definition " +
                                    "'${assignment.productDefinition.id}'; combine several bodies with OcctKernel.compound(...) (ADR-0036)",
                            )
                        }
                    }
                    val drawn = IdentityHashMap<ProductDefinition, Boolean>()
                    expansion.instances.forEach { drawn[it.productDefinition] = true }
                    expansion.instances.forEach { drawnNumbers += it.productDefinition.formation.ofProduct.id }
                    val notDrawn = model.shapes.size - drawn.size
                    if (notDrawn > 0) {
                        warnings +=
                            "kstep drawing: $notDrawn shape(s) are not part of the assembly structure and are not drawn."
                    }
                    instances =
                        expansion.instances.map { i ->
                            DrawingInstance(
                                shapeOf.getValue(i.productDefinition).shape,
                                i.placement.toGeometryPlacement(),
                                clean(i.path.joinToString("/")).ifEmpty { "root" }.take(MAX_LABEL_CHARS),
                            )
                        }
                }
            }
            val sheet = request.sheet ?: spec?.sheet
            var partsList: PartsListInput? = null
            if (request.partsList || spec?.partsList == true) {
                when (
                    val list = buildPartsList(model, sheet, spec?.part != null, drawnNumbers, request.format)
                ) {
                    is PartsListResult.Failed -> return DrawingOutcome.Failed(list.kind, list.message)
                    is PartsListResult.Ok -> {
                        partsList = list.input
                        warnings += list.warnings
                    }
                }
            }
            var titleBlock = request.titleBlock ?: spec?.titleBlock
            // ADR-0234: without a sheet there is no title block, so there is nothing to complete or to warn about.
            if (sheet != null) {
                val open = titleBlock != null && titleBlock.revision == null && model.revisions.isNotEmpty()
                val subject = if (open) subjectOf(model, spec, assembled) else null
                val (completed, warning) = withModelRevision(model, titleBlock, subject, request.format)
                titleBlock = completed
                warning?.let { warnings += it }
            }
            return renderInstances(
                instances,
                method,
                views,
                warnings,
                request.format,
                sheet,
                request.scale ?: spec?.scale,
                titleBlock,
                request.dimensions ?: spec?.dimensions,
                request.sections.ifEmpty { spec?.sections.orEmpty() },
                request.centerlines ?: spec?.centerlines ?: false,
                request.pngWidth,
                partsList,
            )
        } finally {
            model.shapes.forEach { runCatching { it.shape.close() } }
        }
    }

    // What the drawing is about, for the REV. cell (ADR-0234): the part of drawing(of = ...), the one top assembly of
    // an assembly drawing, or the one shape of a model without assembly usages. Else `null`.
    private fun subjectOf(
        model: KStepModel,
        spec: DrawingSpec?,
        assembled: Boolean,
    ): ProductDefinition? =
        when {
            spec?.part != null -> spec.part
            assembled ->
                try {
                    topAssemblyDefinitions(model).singleOrNull()
                } catch (e: BomException) {
                    null
                }
            model.roots.none { it is NextAssemblyUsageOccurrence } && model.shapes.size == 1 ->
                model.shapes
                    .single()
                    .productDefinition
            else -> null
        }

    /**
     * The shared core (ADR-0167): limits, placement copies, one hidden-line pass, layout, SVG. The shapes of
     * [instances] belong to the caller and are never closed; the placed copies made here are always closed.
     */
    fun renderInstances(
        instances: List<DrawingInstance>,
        method: ProjectionMethod,
        views: List<DrawingView>,
        warnings: List<String>,
        format: DrawingFormat = DrawingFormat.SVG,
        sheet: DrawingSheet? = null,
        scale: ScaleChoice? = null,
        titleBlock: TitleBlock? = null,
        dimensions: DrawingDimensions? = null,
        sections: List<DrawingSection> = emptyList(),
        centerlines: Boolean = false,
        pngWidth: Int? = null,
        partsList: PartsListInput? = null,
    ): DrawingOutcome {
        checkPngWidth(format, pngWidth)?.let { return it }
        if (sections.isNotEmpty()) {
            DrawingSections.validate(sections)?.let {
                return DrawingOutcome.Failed(DrawingErrorKind.INVALID_REQUEST, it)
            }
            for (section in sections) {
                if (section.parentView(views) == null) {
                    return DrawingOutcome.Failed(
                        DrawingErrorKind.INVALID_REQUEST,
                        "section ${section.name}: needs a ${section.parentCandidates().joinToString(
                            " or ",
                        ) { it.id }} " +
                            "view to show the cutting plane",
                    )
                }
            }
            if (instances.size > DrawingLimits.MAX_SECTION_INSTANCES) {
                return DrawingOutcome.Failed(
                    DrawingErrorKind.LIMIT_EXCEEDED,
                    "a drawing with a section may have at most ${DrawingLimits.MAX_SECTION_INSTANCES} instances, " +
                        "got ${instances.size}",
                )
            }
        }
        if (instances.size > DrawingLimits.MAX_DRAWING_INSTANCES) {
            return DrawingOutcome.Failed(
                DrawingErrorKind.LIMIT_EXCEEDED,
                "the drawing has ${instances.size} instances; the limit is ${DrawingLimits.MAX_DRAWING_INSTANCES}",
            )
        }
        if (OcctKernel.availability() !is OcctAvailability.Available) {
            return DrawingOutcome.Failed(
                DrawingErrorKind.GEOMETRY_UNAVAILABLE,
                "the native geometry kernel is unavailable; a drawing needs OpenCascade",
            )
        }
        val directions = views.map { it.direction(method) }
        val copies = mutableListOf<OcctShape>()
        val cuts = mutableListOf<dev.kstep.geometry.SectionCut>()
        try {
            // Face pre-check over the whole assembly, before any copy: faces per distinct shape times its instances.
            val facesOf = IdentityHashMap<OcctShape, Int>()
            var totalFaces = 0L
            for (inst in instances) {
                val faces =
                    try {
                        facesOf.getOrPut(inst.shape) { inst.shape.topology.faces }
                    } catch (e: IllegalStateException) {
                        return DrawingOutcome.Failed(DrawingErrorKind.FAILED, "a shape is already closed")
                    } catch (e: OcctUnavailableException) {
                        return unavailable()
                    }
                totalFaces += faces
                if (totalFaces > DrawingLimits.MAX_DRAWING_INPUT_FACES) {
                    return DrawingOutcome.Failed(
                        DrawingErrorKind.LIMIT_EXCEEDED,
                        "the drawing has more than ${DrawingLimits.MAX_DRAWING_INPUT_FACES} faces over all instances",
                    )
                }
            }
            val identity = Placement.IDENTITY.rowMajor3x4()
            val originalUsed = IdentityHashMap<OcctShape, Boolean>()
            val placed = ArrayList<OcctShape>(instances.size)
            for (inst in instances) {
                if (inst.placement.rowMajor3x4().contentEquals(identity) &&
                    originalUsed.put(inst.shape, true) == null
                ) {
                    placed += inst.shape
                } else {
                    val copy =
                        try {
                            OcctKernel.transformed(inst.shape, inst.placement)
                        } catch (e: OcctUnavailableException) {
                            return unavailable()
                        } catch (e: IllegalArgumentException) {
                            return DrawingOutcome.Failed(
                                DrawingErrorKind.LIMIT_EXCEEDED,
                                "placement out of range for '${inst.label}'",
                            )
                        } catch (e: OcctGeometryException) {
                            return DrawingOutcome.Failed(DrawingErrorKind.FAILED, "placing '${inst.label}' failed")
                        } catch (e: IllegalStateException) {
                            return DrawingOutcome.Failed(DrawingErrorKind.FAILED, "a shape is already closed")
                        }
                    copies += copy
                    placed += copy
                }
            }
            val projected: List<ProjectedView> =
                try {
                    OcctKernel.projectHiddenLines(placed, directions)
                } catch (e: OcctUnavailableException) {
                    return unavailable()
                } catch (e: IllegalArgumentException) {
                    return DrawingOutcome.Failed(DrawingErrorKind.LIMIT_EXCEEDED, clean(e.message))
                } catch (e: OcctGeometryException) {
                    return DrawingOutcome.Failed(
                        DrawingErrorKind.FAILED,
                        "hidden-line projection failed: ${clean(e.message)}",
                    )
                } catch (e: IllegalStateException) {
                    return DrawingOutcome.Failed(
                        DrawingErrorKind.FAILED,
                        "hidden-line projection failed: ${clean(e.message)}",
                    )
                }
            val sectionOutputs = ArrayList<SectionOutput>()
            for (section in sections) {
                when (val r = computeSection(section, placed, method, views, projected, cuts)) {
                    is SectionResult.Failed -> return r.outcome
                    is SectionResult.Ok -> sectionOutputs += r.output
                }
            }
            val byView = LinkedHashMap<DrawingView, ProjectedView>()
            views.forEachIndexed { i, v -> byView[v] = projected[i] }
            byView.forEach { (v, p) ->
                if (p.isEmpty) {
                    return DrawingOutcome.Failed(DrawingErrorKind.EMPTY, "the ${v.id} view has no lines (empty shape?)")
                }
            }
            val centerWarnings = ArrayList<String>()
            var centerInput: CenterlineInput? = null
            if (centerlines) {
                val faces = ArrayList<RevolutionFace>()
                try {
                    for (shape in placed) {
                        val room = RevolutionAxes.MAX_AXES - faces.size
                        if (room <= 0) break
                        faces += OcctKernel.revolutionAxes(shape).take(room)
                    }
                } catch (e: OcctUnavailableException) {
                    return unavailable()
                } catch (e: IllegalStateException) {
                    return DrawingOutcome.Failed(
                        DrawingErrorKind.FAILED,
                        "reading the axes failed: ${clean(e.message)}",
                    )
                }
                if (faces.size >= RevolutionAxes.MAX_AXES) {
                    centerWarnings +=
                        "kstep drawing: centre lines use only the first ${RevolutionAxes.MAX_AXES} round faces."
                }
                val axes = RevolutionAxes.build(faces)
                centerInput =
                    CenterlineInput(
                        byView.mapValues { (v, _) -> RevolutionAxes.inView(axes, v.direction(method)) },
                        sectionOutputs.associate { so ->
                            so.input.section.name to
                                RevolutionAxes.inView(
                                    axes,
                                    so.input.section.viewDirection(method),
                                    CutSide(so.input.section.planePoint(), so.input.section.removedNormal(method)),
                                )
                        },
                    )
            }
            var laidOut: dev.kstep.render.drawing.LaidOutDrawing? = null
            var pngWarnings: List<String> = emptyList()
            val document =
                try {
                    val layout =
                        DrawingLayout.arrange(
                            byView,
                            method,
                            sheet,
                            scale,
                            titleBlock,
                            dimensions,
                            sectionOutputs.map { it.input },
                            centerInput,
                            partsList,
                        )
                    laidOut = layout
                    when (format) {
                        DrawingFormat.SVG -> DrawingSvgWriter.write(layout).toByteArray(Charsets.UTF_8)
                        DrawingFormat.PDF -> DrawingPdfWriter.write(layout)
                        DrawingFormat.DXF -> DrawingDxfWriter.write(layout)
                        DrawingFormat.PNG ->
                            DrawingPngWriter
                                .write(layout, pngWidth ?: RenderLimits.DRAWING_PNG_DEFAULT_WIDTH)
                                .also { pngWarnings = it.warnings }
                                .bytes
                    }
                } catch (e: DrawingDoesNotFitException) {
                    return DrawingOutcome.Failed(DrawingErrorKind.DOES_NOT_FIT, clean(e.message))
                } catch (e: IllegalArgumentException) {
                    return DrawingOutcome.Failed(DrawingErrorKind.LIMIT_EXCEEDED, clean(e.message))
                }
            val stats =
                byView.map { (v, p) ->
                    DrawingViewStats(v, p.direction.name.lowercase(), p.visibleCount, p.hiddenCount)
                }
            return DrawingOutcome.Rendered(
                document,
                format,
                method,
                stats,
                warnings + laidOut?.warnings.orEmpty() + centerWarnings +
                    when (format) {
                        DrawingFormat.PDF ->
                            laidOut?.titleBlock?.nonWinAnsiWarnings().orEmpty() +
                                laidOut?.partsList?.nonWinAnsiWarnings().orEmpty()
                        DrawingFormat.DXF ->
                            laidOut?.titleBlock?.nonAsciiWarnings().orEmpty() +
                                laidOut?.partsList?.nonAsciiWarnings().orEmpty()
                        DrawingFormat.PNG -> pngWarnings
                        DrawingFormat.SVG -> emptyList()
                    },
                instances.size,
                laidOut?.scale?.toString() ?: "1:1",
                laidOut?.sheet?.label,
                sectionOutputs.map { so ->
                    val placedSection = laidOut?.sections?.firstOrNull { it.name == so.input.section.name }
                    val p = so.input.projected
                    DrawingSectionStats(
                        so.input.section.name,
                        p.direction.name.lowercase(),
                        so.input.parent,
                        p.visibleCount,
                        p.hiddenCount,
                        placedSection?.hatch?.size ?: 0,
                        so.cutAreaMm2,
                    )
                },
            )
        } finally {
            cuts.forEach { runCatching { it.close() } }
            copies.forEach { runCatching { it.close() } }
        }
    }

    private class SectionOutput(
        val input: SectionInput,
        val cutAreaMm2: Double,
    )

    private sealed interface SectionResult {
        class Ok(
            val output: SectionOutput,
        ) : SectionResult

        class Failed(
            val outcome: DrawingOutcome.Failed,
        ) : SectionResult
    }

    private fun fail(
        kind: DrawingErrorKind,
        message: String,
    ) = SectionResult.Failed(DrawingOutcome.Failed(kind, message))

    private fun mmText(v: Double): String =
        java.math
            .BigDecimal(v)
            .setScale(3, java.math.RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()

    /**
     * The section of a drawing (ADR-0176): checks the plane against the part, cuts every placed instance, projects the
     * kept shapes into the section view and builds the layout input. The [cuts] list receives every native result so the
     * caller can close them on every path.
     */
    private fun computeSection(
        section: DrawingSection,
        placed: List<OcctShape>,
        method: ProjectionMethod,
        views: List<DrawingView>,
        mainProjected: List<ProjectedView>,
        cuts: MutableList<dev.kstep.geometry.SectionCut>,
    ): SectionResult {
        val parent =
            section.parentView(views)
                ?: return fail(
                    DrawingErrorKind.INVALID_REQUEST,
                    "section ${section.name}: no view shows the cutting plane",
                )
        val axisIndex =
            when (section.axis) {
                SectionAxis.X -> 0
                SectionAxis.Y -> 1
                SectionAxis.Z -> 2
            }
        val axisName = section.axis.id
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (shape in placed) {
            val b =
                try {
                    shape.boundingBox
                } catch (e: IllegalStateException) {
                    return fail(DrawingErrorKind.FAILED, "a shape is already closed")
                } catch (e: OcctUnavailableException) {
                    return fail(DrawingErrorKind.GEOMETRY_UNAVAILABLE, "the native geometry kernel is unavailable")
                } ?: continue
            lo = minOf(lo, doubleArrayOf(b.minX, b.minY, b.minZ)[axisIndex])
            hi = maxOf(hi, doubleArrayOf(b.maxX, b.maxY, b.maxZ)[axisIndex])
        }
        if (!lo.isFinite() || !hi.isFinite()) {
            return fail(DrawingErrorKind.FAILED, "section ${section.name}: the part has no extent")
        }
        val eps = maxOf(1e-6, 1e-6 * (hi - lo))
        if (!(section.offset > lo + eps && section.offset < hi - eps)) {
            return fail(
                DrawingErrorKind.INVALID_REQUEST,
                "section ${section.name}: the plane $axisName = ${mmText(section.offset)} mm lies outside the part " +
                    "($axisName ${mmText(lo)} .. ${mmText(hi)} mm)",
            )
        }
        val direction = section.viewDirection(method)
        val faces = ArrayList<dev.kstep.geometry.drawing.SectionFace>()
        val kept = ArrayList<OcctShape>()
        var area = 0.0
        var loopPoints = 0
        for (shape in placed) {
            val cut =
                try {
                    OcctKernel.sectionCut(
                        shape,
                        section.planePoint(),
                        section.removedNormal(method),
                        direction,
                        maxLoopPoints = DrawingLimits.MAX_SECTION_LOOP_POINTS - loopPoints,
                    )
                } catch (e: OcctUnavailableException) {
                    return fail(DrawingErrorKind.GEOMETRY_UNAVAILABLE, "the native geometry kernel is unavailable")
                } catch (e: IllegalArgumentException) {
                    return fail(DrawingErrorKind.LIMIT_EXCEEDED, "section ${section.name}: ${clean(e.message)}")
                } catch (e: OcctGeometryException) {
                    return fail(DrawingErrorKind.FAILED, "section ${section.name}: cut failed: ${clean(e.message)}")
                } catch (e: IllegalStateException) {
                    return fail(DrawingErrorKind.FAILED, "section ${section.name}: cut failed: ${clean(e.message)}")
                }
            cuts += cut
            cut.kept?.let { kept += it }
            faces += cut.faces
            area += cut.cutAreaMm2
            loopPoints += cut.faces.sumOf { f -> f.loops.sumOf { it.size / 2 } }
            if (faces.size > DrawingLimits.MAX_SECTION_FACES) {
                return fail(
                    DrawingErrorKind.LIMIT_EXCEEDED,
                    "section ${section.name} has more than ${DrawingLimits.MAX_SECTION_FACES} cut faces",
                )
            }
        }
        if (faces.isEmpty() || kept.isEmpty()) {
            return fail(
                DrawingErrorKind.EMPTY,
                "section ${section.name}: the cutting plane at $axisName = ${mmText(
                    section.offset,
                )} mm cuts no material",
            )
        }
        val used = mainProjected.sumOf { v -> v.polylines.sumOf { it.pointCount } }
        val budget = DrawingLimits.MAX_DRAWING_POINTS - used
        if (budget < 1) {
            return fail(
                DrawingErrorKind.LIMIT_EXCEEDED,
                "the drawing exceeds ${DrawingLimits.MAX_DRAWING_POINTS} projected points",
            )
        }
        val sectionView =
            try {
                OcctKernel.projectHiddenLines(kept, listOf(direction), maxPoints = budget).single()
            } catch (e: OcctUnavailableException) {
                return fail(DrawingErrorKind.GEOMETRY_UNAVAILABLE, "the native geometry kernel is unavailable")
            } catch (e: IllegalArgumentException) {
                return fail(DrawingErrorKind.LIMIT_EXCEEDED, "section ${section.name}: ${clean(e.message)}")
            } catch (e: OcctGeometryException) {
                return fail(
                    DrawingErrorKind.FAILED,
                    "section ${section.name}: hidden-line projection failed: ${clean(e.message)}",
                )
            } catch (e: IllegalStateException) {
                return fail(
                    DrawingErrorKind.FAILED,
                    "section ${section.name}: hidden-line projection failed: ${clean(e.message)}",
                )
            }
        if (sectionView.isEmpty) {
            return fail(DrawingErrorKind.EMPTY, "section ${section.name}: the section view has no lines")
        }
        val trace =
            try {
                section.traceIn(parent.direction(method), method)
            } catch (e: IllegalArgumentException) {
                return fail(DrawingErrorKind.INVALID_REQUEST, "section ${section.name}: ${clean(e.message)}")
            }
        return SectionResult.Ok(SectionOutput(SectionInput(section, sectionView, faces, parent, trace), area))
    }

    private fun unavailable() =
        DrawingOutcome.Failed(DrawingErrorKind.GEOMETRY_UNAVAILABLE, "the native geometry kernel is unavailable")

    private const val MAX_LABEL_CHARS = 200

    private fun clean(message: String?): String = message.orEmpty().take(300).filter { it.code >= 0x20 }
}
