package dev.kstep.desktop.export

import dev.kstep.desktop.run.DesktopError
import dev.kstep.desktop.run.DesktopErrorCodes
import dev.kstep.desktop.run.ErrorParser
import dev.kstep.desktop.run.RenderReport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** What the one JSON line of the export worker says (ADR-0057). */
sealed interface ExportReport {
    /** A file with the requested content was written. */
    data object Produced : ExportReport

    /** A file was written and there is one short, plain line to add to the success message (ADR-0133). */
    data class ProducedWithNote(
        val note: String,
    ) : ExportReport

    /** The script has geometry but the native bridge is missing, so no geometry could be written. */
    data class Unavailable(
        val reason: String,
    ) : ExportReport

    data class Failed(
        val errors: List<DesktopError>,
    ) : ExportReport

    data class Unreadable(
        val detail: String,
    ) : ExportReport
}

/**
 * Judges the JSON line of `kstep export --output json` (STEP) or `kstep render --output json` (mesh formats). Pure and
 * never throws on malformed input: a script wrote part of the text, so it is hostile input.
 *
 * A STEP export without `--require-geometry` silently writes a structure-only file when OCCT is missing, so the JSON's
 * `geometry` object is mandatory evidence here: shapes registered but not merged is [ExportReport.Unavailable]; a script
 * without any shape is a valid structure-only export.
 */
object ExportReportParser {
    fun parse(
        lastLine: String,
        format: ExportFormat,
    ): ExportReport {
        val obj =
            try {
                Json.parseToJsonElement(lastLine) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return ExportReport.Unreadable("the export result is not a JSON object")
        return when (obj.str("status")) {
            "success" ->
                when {
                    format.kind == FormatKind.SKETCH -> sketchSuccess(obj)
                    format.kind == FormatKind.DRAWING -> drawingSuccess(obj)
                    format == ExportFormat.STEP -> stepSuccess(obj)
                    else -> meshSuccess(obj, lastLine, format)
                }
            "error" -> failure(obj, lastLine, format)
            else -> ExportReport.Unreadable("the export result has no status")
        }
    }

    private fun stepSuccess(obj: JsonObject): ExportReport {
        val shapeCount = (obj["shapeCount"] as? JsonPrimitive)?.intOrNull ?: 0
        val geometry = obj["geometry"] as? JsonObject
        val merged = (geometry?.get("merged") as? JsonPrimitive)?.booleanOrNull
        if (shapeCount > 0 && merged != true) {
            val reason = geometry?.str("reason") ?: (geometry?.get("occt") as? JsonObject)?.str("reason")
            return ExportReport.Unavailable(reason ?: "the native geometry bridge is unavailable")
        }
        val sketchCount = obj.count("sketchCount")
        if (sketchCount > 0) {
            val curves = obj.count("curveCount")
            return ExportReport.ProducedWithNote("Saved with $sketchCount sketch(es) ($curves curve(s)).")
        }
        return ExportReport.Produced
    }

    private fun drawingSuccess(obj: JsonObject): ExportReport {
        val projection =
            when (obj.str("projection")) {
                "first_angle" -> "first angle"
                "third_angle" -> "third angle"
                else -> return ExportReport.Unreadable("the drawing result has no valid projection")
            }
        val views = obj["views"] as? JsonArray ?: return ExportReport.Unreadable("the drawing result has no views")
        if (views.isEmpty() || views.size > MAX_DRAWING_VIEWS) {
            return ExportReport.Unreadable("the drawing result has an invalid view count")
        }
        val warnings = (obj["warnings"] as? JsonArray)?.size?.coerceIn(0, MAX_DRAWING_WARNINGS) ?: 0
        return ExportReport.ProducedWithNote(
            "Saved the drawing: ${views.size} view(s), $projection projection." +
                (if (warnings > 0) " $warnings warning(s)." else ""),
        )
    }

    private fun sketchSuccess(obj: JsonObject): ExportReport {
        val sketchCount = obj.count("sketchCount")
        if (sketchCount == 0) return ExportReport.Produced
        return ExportReport.ProducedWithNote(
            "Saved $sketchCount sketch(es) as contours (${obj.count("curveCount")} curve(s)).",
        )
    }

    private fun meshSuccess(
        obj: JsonObject,
        line: String,
        format: ExportFormat,
    ): ExportReport =
        when (val report = ErrorParser.parseRenderJson(line)) {
            is RenderReport.Geometry ->
                if (obj.count("sketchCount") > 0) {
                    ExportReport.ProducedWithNote("Sketches are not part of ${format.label}. Export STEP to keep them.")
                } else {
                    ExportReport.Produced
                }
            RenderReport.NoGeometry -> failed("the script has no geometry")
            is RenderReport.Notice -> ExportReport.Unavailable(report.occtReason ?: report.reason)
            is RenderReport.Failed -> ExportReport.Failed(report.errors)
            is RenderReport.Unreadable -> ExportReport.Unreadable(report.detail)
        }

    private fun failure(
        obj: JsonObject,
        line: String,
        format: ExportFormat,
    ): ExportReport {
        val occt = obj["occt"] as? JsonObject
        val occtAvailable = (occt?.get("available") as? JsonPrimitive)?.booleanOrNull
        return when (obj.str("errorKind")) {
            "geometry_unavailable" ->
                if (occtAvailable == false) {
                    ExportReport.Unavailable(occt.str("reason") ?: obj.str("message") ?: "OCCT is unavailable")
                } else {
                    failed("the script has no geometry to export")
                }
            "geometry_required" -> failed("the script has no geometry")
            "sketch_failed" -> failed(sketchMessage(obj))
            "sketch_required" ->
                failed("This script registers no sketch, so there is nothing to draw. Nothing was exported.")
            "sketch_export_failed" ->
                failed(
                    "The sketch could not be written as ${format.label}: ${obj.str("message") ?: "unknown reason"}. " +
                        "Nothing was exported.",
                )
            "sketch_solver_unavailable" ->
                failed("Sketches need the PlaneGCS solver, which is not available. Nothing was exported.")
            "model_validation_failed" -> failed(validationMessage(obj))
            "model_validation_unavailable" ->
                failed(
                    "The model check could not be completed: ${obj.str(
                        "message",
                    ) ?: "no verdict"}. Nothing was exported.",
                )
            "drawing_no_shape", "drawing_empty", "drawing_limit_exceeded", "drawing_failed", "invalid_request" ->
                failed(
                    "The drawing could not be made: ${obj.str("message") ?: "unknown reason"}. Nothing was exported.",
                )
            "geometry_export_failed", "mesh_not_watertight", "mesh_export_invalid", "io_error",
            "section_view_failed", "pmi_invalid",
            ->
                failed(obj.str("message") ?: "the export failed")
            else ->
                when (val report = ErrorParser.parseRenderJson(line)) {
                    is RenderReport.Failed -> ExportReport.Failed(report.errors)
                    is RenderReport.Unreadable -> ExportReport.Unreadable(report.detail)
                    else -> ExportReport.Unreadable("unexpected export result")
                }
        }
    }

    private fun sketchMessage(obj: JsonObject): String {
        val sketch = obj["sketch"] as? JsonObject
        val dof = (sketch?.get("degreesOfFreedom") as? JsonPrimitive)?.intOrNull
        val head =
            when (sketch.str("status")) {
                "under_constrained" ->
                    "A sketch is under-constrained" + (dof?.let { " ($it degree(s) of freedom left)" } ?: "")
                "over_constrained" -> "A sketch is over-constrained (redundant or contradicting constraints)"
                else -> "A sketch failed" + (sketch.str("kind")?.let { " ($it)" } ?: "")
            }
        val details =
            (sketch?.get("details") as? JsonArray)
                .orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(ErrorParser::sanitize) }
                .take(MAX_SKETCH_DETAIL_LINES)
        return "$head. Nothing was exported." + details.joinToString("") { " · $it" }
    }

    private fun validationMessage(obj: JsonObject): String {
        val lines =
            (obj["findings"] as? JsonArray).orEmpty().flatMap { finding ->
                val f = finding as? JsonObject ?: return@flatMap emptyList()
                val type = f.str("entityType") ?: "entity"
                (f["violations"] as? JsonArray).orEmpty().mapNotNull { v ->
                    (v as? JsonObject)?.let { "$type: [${it.str("code") ?: "?"}] ${it.str("message") ?: ""}" }
                }
            }
        val shown = lines.take(MAX_VIOLATION_LINES)
        val more = lines.size - shown.size
        return "The model check found ${lines.size} violation(s). Nothing was exported." +
            shown.joinToString("") { " · $it" } + (if (more > 0) " · …and $more more" else "")
    }

    private fun JsonObject.count(key: String): Int =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.coerceIn(0, MAX_COUNT) ?: 0

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    private const val MAX_VIOLATION_LINES = 5
    private const val MAX_SKETCH_DETAIL_LINES = 3
    private const val MAX_COUNT = 1_000_000
    private const val MAX_DRAWING_VIEWS = 8
    private const val MAX_DRAWING_WARNINGS = 20

    private fun failed(message: String) =
        ExportReport.Failed(
            listOf(DesktopError(DesktopErrorCodes.EXPORT_FAILED, null, null, ErrorParser.sanitize(message))),
        )

    private fun JsonObject?.str(key: String): String? =
        (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let { ErrorParser.sanitize(it) }
}
