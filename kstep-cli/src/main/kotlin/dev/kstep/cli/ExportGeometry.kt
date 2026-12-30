package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.SketchStatus
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.Ap242SketchExporter
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.SketchExportException
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.pmi.PmiException
import dev.kstep.shape.validation.ValidationPropertyException
import dev.kstep.step21.Part21EncodingException
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21WriteException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.system.exitProcess

// `kstep export` with geometry (ADR-0027). The decision logic is a pure function so it can be unit
// tested without OCCT; the actual merge lives in Ap242ShapeExporter.

/** What `kstep export` does about the script's `shape(...)` registrations. */
internal sealed interface ExportGeometryPlan {
    /** Write the product structure only (`Part21Writer.write`, byte-identical to pre-ADR-0027). */
    data class StructureOnly(
        /** Non-null when shapes were registered but could not be merged (stderr warning text). */
        val unmergedReason: String? = null,
        /** Non-null when `place(...)` calls were made but no geometry is merged, so they have no effect. */
        val ignoredPlacementsNote: String? = null,
    ) : ExportGeometryPlan

    /** Merge every registered shape via [Ap242ShapeExporter]. */
    data object Merge : ExportGeometryPlan

    /**
     * Write the registered sketches (one or several) plus the product structure as wireframe products via
     * [Ap242SketchExporter]; needs no OCCT (ADR-0130, ADR-0132).
     */
    data class MergeSketch(
        /** Non-null when shapes were registered but not written because OCCT is unavailable (stderr warning text). */
        val unmergedShapesReason: String? = null,
        /** Non-null when `place(...)` calls or instance colours were made but have no effect (no geometric child). */
        val ignoredPlacementsNote: String? = null,
        /**
         * True when at least one placement or instance colour targets a sketch product and the sketches are written
         * without shapes: placements and colours are then applied and validated fail closed (ADR-0144, D8).
         */
        val placeSketches: Boolean = false,
    ) : ExportGeometryPlan

    /** Fail closed (exit 1, nothing written). */
    data class Fail(
        val errorKind: String,
        val code: String,
        val message: String,
    ) : ExportGeometryPlan
}

internal fun planExportGeometry(
    shapeCount: Int,
    requireGeometry: Boolean,
    occt: OcctAvailability,
    placementCount: Int = 0,
    instanceColourCount: Int = 0,
    sketchCount: Int = 0,
    rootCount: Int = 0,
    placedSketchCount: Int = 0,
): ExportGeometryPlan =
    when {
        // sketches only: pure Kotlin, no OCCT, with or without roots (ADR-0132); placements/colours have no geometric child
        // ... unless one of them targets a sketch product (ADR-0144): then they are applied and validated
        sketchCount > 0 && shapeCount == 0 ->
            ExportGeometryPlan.MergeSketch(
                ignoredPlacementsNote =
                    if (placedSketchCount > 0) {
                        null
                    } else {
                        ignoredNote(placementCount, instanceColourCount, "the script registers no shape(...)")
                    },
                placeSketches = placedSketchCount > 0,
            )
        sketchCount > 0 && occt is OcctAvailability.Available -> ExportGeometryPlan.Merge
        sketchCount > 0 && requireGeometry -> geometryUnavailable(occt)
        sketchCount > 0 ->
            ExportGeometryPlan.MergeSketch(
                unmergedShapesReason = (occt as OcctAvailability.Unavailable).reason,
                ignoredPlacementsNote =
                    ignoredNote(placementCount, instanceColourCount, "no geometry was merged (OCCT unavailable)"),
            )
        shapeCount == 0 && requireGeometry ->
            ExportGeometryPlan.Fail(
                "geometry_required",
                KStepScriptOutcomeCodes.GEOMETRY_REQUIRED,
                "--require-geometry set, but the script registers no shape(...). Nothing was written.",
            )
        shapeCount == 0 ->
            ExportGeometryPlan.StructureOnly(
                ignoredPlacementsNote =
                    ignoredNote(placementCount, instanceColourCount, "the script registers no shape(...)"),
            )
        occt is OcctAvailability.Available -> ExportGeometryPlan.Merge
        requireGeometry -> geometryUnavailable(occt)
        else ->
            ExportGeometryPlan.StructureOnly(
                (occt as OcctAvailability.Unavailable).reason,
                ignoredNote(placementCount, instanceColourCount, "no geometry was merged (OCCT unavailable)"),
            )
    }

private fun geometryUnavailable(occt: OcctAvailability): ExportGeometryPlan.Fail =
    ExportGeometryPlan.Fail(
        "geometry_unavailable",
        KStepScriptOutcomeCodes.GEOMETRY_UNAVAILABLE,
        "--require-geometry set, but OCCT is unavailable (${(occt as OcctAvailability.Unavailable).reason}). " +
            "Nothing was written.",
    )

private fun ignoredNote(
    placements: Int,
    instanceColours: Int,
    reason: String,
): String? {
    val parts =
        listOfNotNull(
            placements.takeIf { it > 0 }?.let { "$it placement(s)" },
            instanceColours.takeIf { it > 0 }?.let { "$it instance colour(s)" },
        )
    return parts.takeIf { it.isNotEmpty() }?.let { "${it.joinToString(" and ")} ignored: $reason" }
}

/** Result of the geometry step, for the success report. */
internal data class GeometryReport(
    val merged: Boolean,
    val shapeCount: Int,
    val occt: OcctAvailability,
    val unmergedReason: String? = null,
    /** Number of `place(...)` registrations of the model. */
    val placementCount: Int = 0,
    /** Number of assembly usages that received a placement chain (CDSR) in the merged file. */
    val usageCount: Int = 0,
    /** Number of sketch curves written over all sketches (ADR-0130, ADR-0132); 0 when no sketch was exported. */
    val curveCount: Int = 0,
    /** Number of sketches written (ADR-0132); 0 when no sketch was exported. */
    val sketchCount: Int = 0,
    /** One summary per written sketch (L3, ADR-0133); empty when no sketch was exported. */
    val sketches: List<SketchSummary> = emptyList(),
    /** Number of parts that got geometric validation properties (ADR-0223); 0 without the flag. */
    val validationPropertyParts: Int = 0,
)

/** The per-sketch line of the success report: name, status and size (ADR-0133). */
internal data class SketchSummary(
    val name: String,
    val status: SketchStatus,
    val degreesOfFreedom: Int,
    val curveCount: Int,
)

internal fun sketchSummaries(model: KStepModel): List<SketchSummary> =
    model.sketches.map {
        SketchSummary(
            model.display.clean(it.shapeName),
            SketchStatus.ofDegreesOfFreedom(it.degreesOfFreedom),
            it.degreesOfFreedom,
            it.curves.size,
        )
    }

private const val MAX_SKETCH_SUMMARIES = 64

/** Adds `sketchCount`, `curveCount`, `sketches[]` (at most 64) and `sketchesTruncated` to a success document; no-op without sketches. */
internal fun JsonObjectBuilder.putSketchReport(geometry: GeometryReport?) {
    if (geometry == null || geometry.sketchCount <= 0) return
    put("sketchCount", geometry.sketchCount)
    put("curveCount", geometry.curveCount)
    putJsonArray("sketches") {
        geometry.sketches.take(MAX_SKETCH_SUMMARIES).forEach { s ->
            add(
                buildJsonObject {
                    put("name", s.name)
                    put("status", s.status.id)
                    put("degreesOfFreedom", s.degreesOfFreedom)
                    put("curveCount", s.curveCount)
                },
            )
        }
    }
    if (geometry.sketches.size > MAX_SKETCH_SUMMARIES) put("sketchesTruncated", true)
}

/**
 * Merges the model's shapes into one Part-21 text. Failures of the merge itself (as opposed to
 * "OCCT is not available", which is decided by [planExportGeometry]) are NOT silently downgraded
 * to a structure-only file: they are returned as an error message (fail closed).
 */
internal fun mergeGeometry(
    model: KStepModel,
    kinematics: Boolean = false,
    validationProperties: Boolean = false,
): Result<String> =
    try {
        Result.success(
            Ap242ShapeExporter.export(
                model.header,
                model.roots,
                model.shapes,
                model.placements,
                model.usageStyles,
                model.sketches,
                model.pmi,
                if (kinematics) model.mechanisms else emptyList(),
                validationProperties,
                revisionStatuses = model.revisionStatuses,
                revisionSequences = model.revisionSequences,
                usageEffectivities = model.usageEffectivities,
                configurations = model.configurations,
                changeRequests = model.changeRequests,
                changeOrders = model.changeOrders,
            ),
        )
    } catch (e: ValidationPropertyException) {
        Result.failure(GeometryExportFailure(e.message ?: "validation properties export failed", e.code))
    } catch (e: KinematicsException) {
        Result.failure(GeometryExportFailure(e.message ?: "kinematics export failed", e.code))
    } catch (e: PmiException) {
        Result.failure(GeometryExportFailure(e.message ?: "PMI export failed", KStepScriptOutcomeCodes.PMI_INVALID))
    } catch (e: ShapeExportException) {
        Result.failure(GeometryExportFailure(e.message ?: "geometry export failed"))
    } catch (e: OcctGeometryException) {
        Result.failure(GeometryExportFailure("OCCT failed to produce STEP geometry (${e::class.simpleName})"))
    } catch (e: OcctUnavailableException) {
        Result.failure(GeometryExportFailure("OCCT became unavailable during export (${e::class.simpleName})"))
    } catch (e: IllegalStateException) {
        Result.failure(
            GeometryExportFailure(
                "a registered shape is no longer usable, probably already closed " +
                    "(do not wrap shapes passed to shape(...) in use { }): ${e::class.simpleName}",
            ),
        )
    } catch (e: Part21WriteException) {
        Result.failure(GeometryExportFailure(e.message ?: "Part 21 write failed"))
    } catch (e: Part21EncodingException) {
        Result.failure(GeometryExportFailure(e.message ?: "Part 21 encoding failed"))
    } catch (e: Part21LimitExceededException) {
        Result.failure(GeometryExportFailure(e.message ?: "Part 21 limit exceeded"))
    }

/** Writes the model's sketches and product structure as wireframe STEP text; fail closed like [mergeGeometry] (ADR-0132). */
internal fun mergeSketch(
    model: KStepModel,
    placeSketches: Boolean = false,
): Result<String> =
    try {
        Result.success(
            if (placeSketches) {
                Ap242SketchExporter.export(
                    model.header,
                    model.roots,
                    model.sketches,
                    model.placements,
                    model.usageStyles,
                )
            } else {
                Ap242SketchExporter.export(model.header, model.roots, model.sketches)
            },
        )
    } catch (e: SketchExportException) {
        Result.failure(GeometryExportFailure(e.message ?: "sketch export failed (${e.kind})"))
    } catch (e: ShapeExportException) {
        Result.failure(GeometryExportFailure(e.message ?: "sketch placement failed"))
    } catch (e: Part21WriteException) {
        Result.failure(GeometryExportFailure(e.message ?: "Part 21 write failed"))
    } catch (e: Part21EncodingException) {
        Result.failure(GeometryExportFailure(e.message ?: "Part 21 encoding failed"))
    } catch (e: Part21LimitExceededException) {
        Result.failure(GeometryExportFailure(e.message ?: "Part 21 limit exceeded"))
    }

/** Number of placed assembly usages in a merged file (one `CONTEXT_DEPENDENT_SHAPE_REPRESENTATION` instance head each; anchored at line start so string literals cannot inflate it). */
internal fun countPlacedUsages(text: String): Int =
    Regex("^#\\d+\\s*=\\s*CONTEXT_DEPENDENT_SHAPE_REPRESENTATION\\(", RegexOption.MULTILINE).findAll(text).count()

internal class GeometryExportFailure(
    message: String,
    /** The `KSTEP-S-nnn` code this failure is reported with; the generic geometry-export code by default. */
    val code: String = KStepScriptOutcomeCodes.GEOMETRY_EXPORT_FAILED,
) : RuntimeException(message)

/** Releases every native shape handle; safe to call repeatedly. Must run before any `exitProcess`. */
internal fun closeShapes(model: KStepModel) {
    model.shapes.forEach { runCatching { it.shape.close() } }
}

internal fun geometryJson(report: GeometryReport): JsonElement =
    buildJsonObject {
        put("merged", report.merged)
        put("shapeCount", report.shapeCount)
        put("placementCount", report.placementCount)
        put("usageCount", report.usageCount)
        if (report.curveCount > 0) {
            put("curveCount", report.curveCount)
            put("sketch", true)
        }
        // only when it says something the legacy single-sketch report does not (ADR-0132)
        if (report.sketchCount > 1 || (report.sketchCount > 0 && report.shapeCount > 0)) {
            put("sketchCount", report.sketchCount)
        }
        putJsonObject("occt") {
            when (val occt = report.occt) {
                is OcctAvailability.Available -> {
                    put("available", true)
                    put("version", occt.occtVersion)
                }
                is OcctAvailability.Unavailable -> {
                    put("available", false)
                    put("reason", occt.reason)
                }
            }
        }
        if (report.validationPropertyParts > 0) put("validationPropertyParts", report.validationPropertyParts)
        report.unmergedReason?.let { put("reason", it) }
    }

/** The `errorKind` of a failed geometry merge: a PMI problem keeps its own kind (KSTEP-S-019), everything else is generic. */
internal fun geometryFailureKind(code: String): String =
    when {
        code == KStepScriptOutcomeCodes.PMI_INVALID -> "pmi_invalid"
        code.startsWith(KINEMATICS_CODE_PREFIX) -> KINEMATICS_EXPORT_FAILED
        code.startsWith(EXCHANGE_CODE_PREFIX) -> VALIDATION_PROPERTIES_EXPORT_FAILED
        else -> "geometry_export_failed"
    }

internal const val KINEMATICS_EXPORT_FAILED = "kinematics_export_failed"
private const val KINEMATICS_CODE_PREFIX = "KSTEP-K-"
internal const val VALIDATION_PROPERTIES_EXPORT_FAILED = "validation_properties_export_failed"
private const val EXCHANGE_CODE_PREFIX = "KSTEP-E-"

/** The stderr note of `kstep export --validation-properties` (ADR-0223), counts only. */
internal fun validationPropertiesNote(
    parts: Int,
    otherTargets: Boolean = false,
): String =
    "kstep export: geometric validation properties of $parts part(s) written to the STEP file (experimental, not " +
        "checked in another CAD system)" +
        (if (otherTargets) "; the other targets contain none" else "")

internal fun printGeometryExportError(
    jsonOutput: Boolean,
    errorKind: String,
    code: String,
    message: String,
): Nothing {
    if (jsonOutput) {
        outLine(
            buildJsonObject {
                put("status", "error")
                put("errorKind", errorKind)
                put("code", code)
                put("message", message)
                put("command", "export")
            }.toString(),
        )
    } else {
        outLine("Geometry export failed: $message")
    }
    exitProcess(1)
}

/**
 * The stderr note of `kstep export` for a model with mechanisms (ADR-0218, ADR-0221), `null` without one. [written] says
 * whether a STEP file with the kinematics is being written; [otherTargets] whether other files are written as well.
 */
internal fun kinematicsNote(
    model: KStepModel,
    written: Boolean = false,
    otherTargets: Boolean = false,
): String? {
    val mechanisms = model.mechanisms.size
    if (mechanisms == 0) return null
    if (!written) {
        return "kstep export: the model declares $mechanisms mechanism(s); the output shows the place(...) " +
            "position only and contains no kinematics. Only a STEP file can carry them, with --kinematics " +
            "(experimental)."
    }
    val drives = model.mechanisms.sumOf { it.driven.size }
    return "kstep export: kinematics of $mechanisms mechanism(s) written to the STEP file (experimental, not " +
        "checked in another CAD system)" +
        (if (drives > 0) "; $drives drive(...) not written" else "") +
        (if (otherTargets) "; the other targets contain no kinematics" else "")
}
