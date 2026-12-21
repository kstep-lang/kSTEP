package dev.kstep.preview.drawing

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.preview.PreviewSource
import dev.kstep.render.drawing.DrawingLayout
import dev.kstep.render.svg.DrawingSvgWriter
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.RecordedEvaluation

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
)

/** Line counts of one drawn view. */
data class DrawingViewStats(
    val view: DrawingView,
    val directionId: String,
    val visible: Int,
    val hidden: Int,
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
}

sealed interface DrawingOutcome {
    class Rendered(
        val svg: ByteArray,
        val projection: ProjectionMethod,
        val stats: List<DrawingViewStats>,
        val warnings: List<String>,
    ) : DrawingOutcome

    data class ScriptFailed(
        val outcome: KStepScriptOutcome,
    ) : DrawingOutcome

    data class Failed(
        val kind: DrawingErrorKind,
        val message: String,
    ) : DrawingOutcome
}

private const val OCCT_UNAVAILABLE_EXCEPTION_CLASS = "dev.kstep.geometry.OcctUnavailableException"

/**
 * Evaluates a script, projects its shape into the requested views with hidden lines, lays the views out and writes
 * the SVG bytes. Never prints, never exits, and closes every shape the script registered (like `PreviewRenderer`).
 */
object DrawingRenderer {
    fun render(request: DrawingRequest): DrawingOutcome {
        request.views?.let { v ->
            if (v.isEmpty() || v.toSet().size != v.size) {
                return DrawingOutcome.Failed(DrawingErrorKind.INVALID_REQUEST, "views must be non-empty and distinct")
            }
        }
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

    private fun renderModel(
        request: DrawingRequest,
        model: KStepModel,
    ): DrawingOutcome {
        try {
            val spec = model.drawing
            val method = request.projection ?: spec?.projection ?: ProjectionMethod.FIRST_ANGLE
            val baseViews = request.views ?: spec?.views ?: dev.kstep.script.DrawingSpec.DEFAULT_VIEWS
            val views =
                if (request.addIsometric &&
                    DrawingView.ISOMETRIC !in baseViews
                ) {
                    baseViews + DrawingView.ISOMETRIC
                } else {
                    baseViews
                }
            val warnings = mutableListOf<String>()

            val assignment =
                when {
                    model.shapes.isEmpty() ->
                        return DrawingOutcome.Failed(
                            DrawingErrorKind.NO_SHAPE,
                            "the script registers no shape; a drawing needs a solid (sketches are drawn with svg(...) in export { })",
                        )
                    spec?.part != null -> model.shapes.firstOrNull { it.productDefinition === spec.part }
                    else -> model.shapes.first()
                }
                    ?: return DrawingOutcome.Failed(
                        DrawingErrorKind.NO_SHAPE,
                        "the part named in drawing(of = ...) has no shape",
                    )
            if (spec?.part == null && model.shapes.size > 1) {
                warnings +=
                    "kstep drawing: the model has ${model.shapes.size} shapes; drawing shape 1 only (use drawing(of = ...))."
            }
            if (model.placements.isNotEmpty()) {
                warnings +=
                    "kstep drawing: assembly placements are not applied yet; the part is drawn at its own origin."
            }
            if (OcctKernel.availability() !is OcctAvailability.Available) {
                return DrawingOutcome.Failed(
                    DrawingErrorKind.GEOMETRY_UNAVAILABLE,
                    "the native geometry kernel is unavailable; a drawing needs OpenCascade",
                )
            }

            val directions = views.map { it.direction(method) }
            val projected: List<ProjectedView> =
                try {
                    assignment.shape.projectHiddenLines(directions)
                } catch (e: OcctUnavailableException) {
                    return DrawingOutcome.Failed(
                        DrawingErrorKind.GEOMETRY_UNAVAILABLE,
                        "the native geometry kernel is unavailable",
                    )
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
            val byView = LinkedHashMap<DrawingView, ProjectedView>()
            views.forEachIndexed { i, v -> byView[v] = projected[i] }
            byView.forEach { (v, p) ->
                if (p.isEmpty) {
                    return DrawingOutcome.Failed(DrawingErrorKind.EMPTY, "the ${v.id} view has no lines (empty shape?)")
                }
            }
            val svg =
                try {
                    DrawingSvgWriter.write(DrawingLayout.arrange(byView, method))
                } catch (e: IllegalArgumentException) {
                    return DrawingOutcome.Failed(DrawingErrorKind.LIMIT_EXCEEDED, clean(e.message))
                }
            val stats =
                byView.map { (v, p) ->
                    DrawingViewStats(v, p.direction.name.lowercase(), p.visibleCount, p.hiddenCount)
                }
            return DrawingOutcome.Rendered(svg.toByteArray(Charsets.UTF_8), method, stats, warnings)
        } finally {
            model.shapes.forEach { runCatching { it.shape.close() } }
        }
    }

    private fun clean(message: String?): String = message.orEmpty().take(300).filter { it.code >= 0x20 }
}
