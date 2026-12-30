package dev.kstep.cli

import dev.kstep.cli.okf.ConvertFiles
import dev.kstep.cli.okf.DisplayName
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.preview.PreviewContentKind
import dev.kstep.preview.PreviewEncodingException
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.RenderFormat
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.ScriptExportFormat
import dev.kstep.script.ScriptExportNames
import dev.kstep.script.ScriptExportTarget
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.StandardsException
import dev.kstep.script.declaredRevisionOf
import dev.kstep.script.passedText
import dev.kstep.shape.PlacedSketches
import dev.kstep.shape.SketchDxfWriter
import dev.kstep.shape.SketchExportException
import dev.kstep.shape.SketchSvgWriter
import dev.kstep.shape.StepFileWriter
import dev.kstep.shape.kinematics.KStepKinematicsCodes
import dev.kstep.shape.validation.KStepExchangeCodes
import dev.kstep.step21.Part21EncodingException
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21WriteException
import dev.kstep.step21.Part21Writer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

// `kstep export --target/--all-targets` (ADR-0065): writes the targets a script declares in its
// `export { }` block. Everything is checked and produced in memory first; only then is any file
// written (each one atomically through ConvertFiles.writeAtomic, shared with `kstep convert`).
// Plain outLine/errLine (CliOutput.kt) like the rest of the CLI's own result rendering (see Main.kt).

internal enum class ExportTargetsErrorKind(
    val id: String,
) {
    NO_EXPORT_TARGETS("no_export_targets"),
    TARGET_NOT_DECLARED("export_target_not_declared"),
    TARGET_INVALID("export_target_invalid"),
    INVALID_REQUEST("invalid_request"),
    OUT_DIR_INVALID("out_dir_invalid"),
    TARGET_EXISTS("target_exists"),
    TARGETS_CHANGED("export_targets_changed"),
    GEOMETRY_UNAVAILABLE("geometry_unavailable"),
    MESH_EXPORT_INVALID("mesh_export_invalid"),
    MESH_EXPORT_FAILED("geometry_export_failed"),
    WRITE_FAILED("write_failed"),
    SKETCH_REQUIRED("sketch_required"),
    SKETCH_EXPORT_FAILED("sketch_export_failed"),
}

internal sealed interface TargetSelectionResult {
    data class Ok(
        val targets: List<ScriptExportTarget>,
    ) : TargetSelectionResult

    data class Failed(
        val kind: ExportTargetsErrorKind,
        val message: String,
    ) : TargetSelectionResult
}

private val FORMAT_IDS: Map<String, ScriptExportFormat> = ScriptExportFormat.entries.associateBy { it.id }

private fun shownName(name: String): String = DisplayName.escaped(name)

/**
 * Pure. Re-validates ALL declared targets (the public constructor of [ScriptExportTarget] checks nothing, so a model may
 * carry names the `export { }` builder would have refused): every name through [ScriptExportNames.validate], formats
 * and (case-insensitive) names unique, at most [ScriptExportNames.MAX_TARGETS]. One bad entry rejects the whole list
 * (ADR-0063 D5). Then selects according to [selection], in selection order.
 */
internal fun selectExportTargets(
    declared: List<ScriptExportTarget>,
    selection: ExportTargetSelection,
): TargetSelectionResult {
    if (declared.isEmpty()) {
        return TargetSelectionResult.Failed(
            ExportTargetsErrorKind.NO_EXPORT_TARGETS,
            "the script declares no export { } targets",
        )
    }
    val invalid = invalidReason(declared)
    if (invalid != null) {
        return TargetSelectionResult.Failed(
            ExportTargetsErrorKind.TARGET_INVALID,
            "the declared export targets are not valid ($invalid); nothing was written",
        )
    }
    return when (selection) {
        ExportTargetSelection.All -> TargetSelectionResult.Ok(declared)
        is ExportTargetSelection.Named -> {
            val chosen = ArrayList<ScriptExportTarget>()
            for (selector in selection.selectors) {
                val byFormat = FORMAT_IDS[selector]
                val match =
                    if (byFormat != null) {
                        declared.firstOrNull { it.format == byFormat }
                    } else {
                        declared.firstOrNull { it.fileName == selector }
                    }
                if (match == null) {
                    return TargetSelectionResult.Failed(
                        ExportTargetsErrorKind.TARGET_NOT_DECLARED,
                        "the script does not declare an export target \"${shownName(selector)}\"",
                    )
                }
                if (match in chosen) {
                    return TargetSelectionResult.Failed(
                        ExportTargetsErrorKind.INVALID_REQUEST,
                        "\"${shownName(selector)}\" selects a target that is already selected",
                    )
                }
                chosen += match
            }
            TargetSelectionResult.Ok(chosen)
        }
    }
}

private fun invalidReason(declared: List<ScriptExportTarget>): String? {
    if (declared.size > ScriptExportNames.MAX_TARGETS) return "more than ${ScriptExportNames.MAX_TARGETS} targets"
    if (declared.map { it.format }.toSet().size != declared.size) return "a format is declared twice"
    if (declared.map { it.fileName.lowercase() }.toSet().size != declared.size) return "a file name is declared twice"
    for (t in declared) {
        try {
            ScriptExportNames.validate(t.format, t.fileName)
        } catch (e: IllegalArgumentException) {
            return "\"${shownName(t.fileName)}\": ${e.message}"
        }
    }
    return null
}

/** The STEP text of a model, without any printing or exiting. */
internal sealed interface StepProduction {
    data class Ok(
        val text: String,
        val geometry: GeometryReport?,
        /** Lines for stderr, printed before the file is written. */
        val stderrNotes: List<String>,
    ) : StepProduction

    data class Failed(
        val errorKind: String,
        val code: String?,
        val message: String,
        /** Non-null for a Part 21 writer failure: reported like a script runtime error. */
        val runtime: KStepScriptOutcome.RuntimeError?,
    ) : StepProduction
}

internal fun produceStepText(
    model: KStepModel,
    requireGeometry: Boolean,
    kinematics: Boolean = false,
    validationProperties: Boolean = false,
): StepProduction =
    when (
        // both refusals come before anything is derived from the model
        val step =
            (if (kinematics) refuseKinematics(model) else null)
                ?: (if (validationProperties) refuseValidationProperties(model) else null)
                ?: produceUncleanedStepText(
                    model,
                    requireGeometry || kinematics || validationProperties,
                    kinematics,
                    validationProperties,
                )
    ) {
        is StepProduction.Ok -> step
        // ADR-0205: a failure text can quote a name or a string of the script.
        is StepProduction.Failed ->
            step.copy(
                message = model.display.clean(step.message),
                runtime = step.runtime?.let { it.copy(message = model.display.clean(it.message)) },
            )
    }

// ADR-0221: refused before anything is derived from the model.
private fun refuseKinematics(model: KStepModel): StepProduction.Failed? {
    val code: String
    val message: String
    when {
        model.display.withholds -> {
            code = KStepKinematicsCodes.EXPORT_WITHHELD
            message = "the script read withheld values; no kinematics are written with them. Nothing was written."
        }
        model.mechanisms.isEmpty() -> {
            code = KStepKinematicsCodes.UNKNOWN_JOINT
            message = "--kinematics set, but the model declares no mechanism. Nothing was written."
        }
        else -> return null
    }
    return StepProduction.Failed(KINEMATICS_EXPORT_FAILED, code, message, null)
}

// ADR-0223: derived numbers could reveal a withheld value; nothing is measured at all.
private fun refuseValidationProperties(model: KStepModel): StepProduction.Failed? =
    if (model.display.withholds) {
        StepProduction.Failed(
            VALIDATION_PROPERTIES_EXPORT_FAILED,
            KStepExchangeCodes.EXPORT_WITHHELD,
            "the script read withheld values; no validation properties are written with them. Nothing was written.",
            null,
        )
    } else {
        null
    }

private fun produceUncleanedStepText(
    model: KStepModel,
    requireGeometry: Boolean,
    kinematics: Boolean,
    validationProperties: Boolean,
): StepProduction {
    val shapeCount = model.shapes.size
    // Only probe the native bridge when geometry is actually in play.
    val occt = if (shapeCount > 0) OcctKernel.availability() else OcctAvailability.Unavailable("not queried")
    val placementCount = model.placements.size
    val plan =
        planExportGeometry(
            shapeCount,
            requireGeometry,
            occt,
            placementCount,
            model.usageStyles.size,
            model.sketches.size,
            model.roots.size,
            PlacedSketches.count(model.sketches, model.placements, model.usageStyles),
        )
    // kinematics assigns links to the components of a merged assembly; wireframe-only files have none
    if (kinematics && plan !is ExportGeometryPlan.Merge && plan !is ExportGeometryPlan.Fail) {
        return StepProduction.Failed(
            KINEMATICS_EXPORT_FAILED,
            KStepKinematicsCodes.NOT_EXPORTABLE,
            "--kinematics needs shape(...) geometry for the components. Nothing was written.",
            null,
        )
    }
    // validation properties are those of the solids of a merged file
    if (validationProperties && plan !is ExportGeometryPlan.Merge && plan !is ExportGeometryPlan.Fail) {
        return StepProduction.Failed(
            VALIDATION_PROPERTIES_EXPORT_FAILED,
            KStepExchangeCodes.NOT_EXPORTABLE,
            "--validation-properties needs shape(...) geometry. Nothing was written.",
            null,
        )
    }
    return when (plan) {
        is ExportGeometryPlan.Fail -> StepProduction.Failed(plan.errorKind, plan.code, plan.message, null)
        is ExportGeometryPlan.Merge -> {
            val merged = mergeGeometry(model, kinematics, validationProperties)
            val text = merged.getOrNull()
            if (text == null) {
                val failureCode =
                    (merged.exceptionOrNull() as? GeometryExportFailure)?.code
                        ?: KStepScriptOutcomeCodes.GEOMETRY_EXPORT_FAILED
                StepProduction.Failed(
                    geometryFailureKind(failureCode),
                    failureCode,
                    merged.exceptionOrNull()?.message ?: "geometry export failed",
                    null,
                )
            } else {
                StepProduction.Ok(
                    text,
                    GeometryReport(
                        merged = true,
                        shapeCount = shapeCount,
                        occt = occt,
                        placementCount = placementCount,
                        usageCount = countPlacedUsages(text),
                        curveCount = model.sketches.sumOf { it.curves.size },
                        sketchCount = model.sketches.size,
                        validationPropertyParts = if (validationProperties) shapeCount else 0,
                        sketches = sketchSummaries(model),
                    ),
                    emptyList(),
                )
            }
        }
        is ExportGeometryPlan.MergeSketch -> {
            val merged = mergeSketch(model, plan.placeSketches)
            val text = merged.getOrNull()
            if (text == null) {
                StepProduction.Failed(
                    "geometry_export_failed",
                    KStepScriptOutcomeCodes.GEOMETRY_EXPORT_FAILED,
                    merged.exceptionOrNull()?.message ?: "sketch export failed",
                    null,
                )
            } else {
                val notes = ArrayList<String>()
                revisionStatusNote(model)?.let { notes += it }
                revisionSequenceNote(model)?.let { notes += it }
                usageEffectivityNote(model)?.let { notes += it }
                configurationNote(model)?.let { notes += it }
                changeNote(model)?.let { notes += it }
                plan.ignoredPlacementsNote?.let { notes += "kstep export: $it." }
                plan.unmergedShapesReason?.let {
                    notes +=
                        "kstep export: geometry NOT written: OCCT unavailable ($it); " +
                        "$shapeCount shape(s) skipped, sketches and product structure written."
                }
                StepProduction.Ok(
                    text,
                    GeometryReport(
                        merged = true,
                        // shapes that were registered, whether or not they were written: see unmergedReason
                        shapeCount = shapeCount,
                        occt = occt,
                        unmergedReason = plan.unmergedShapesReason,
                        placementCount = if (plan.placeSketches) placementCount else 0,
                        usageCount = if (plan.placeSketches) countPlacedUsages(text) else 0,
                        curveCount = model.sketches.sumOf { it.curves.size },
                        sketchCount = model.sketches.size,
                        sketches = sketchSummaries(model),
                    ),
                    notes,
                )
            }
        }
        is ExportGeometryPlan.StructureOnly -> {
            val text =
                try {
                    Part21Writer.write(model.header, model.roots)
                } catch (e: Part21WriteException) {
                    return StepProduction.Failed("runtime_error", null, e.message.orEmpty(), e.toRuntimeError())
                } catch (e: Part21EncodingException) {
                    return StepProduction.Failed("runtime_error", null, e.message.orEmpty(), e.toRuntimeError())
                } catch (e: Part21LimitExceededException) {
                    return StepProduction.Failed("runtime_error", null, e.message.orEmpty(), e.toRuntimeError())
                }
            val notes = ArrayList<String>()
            revisionStatusNote(model)?.let { notes += it }
            revisionSequenceNote(model)?.let { notes += it }
            usageEffectivityNote(model)?.let { notes += it }
            configurationNote(model)?.let { notes += it }
            changeNote(model)?.let { notes += it }
            plan.ignoredPlacementsNote?.let { notes += "kstep export: $it." }
            var geometry: GeometryReport? = null
            if (plan.unmergedReason != null) {
                notes +=
                    "kstep export: geometry NOT written: OCCT unavailable (${plan.unmergedReason}); " +
                    "the file contains the product structure only."
                geometry = GeometryReport(false, shapeCount, occt, plan.unmergedReason, placementCount)
            }
            StepProduction.Ok(text, geometry, notes)
        }
    }
}

// ADR-0232: only the merged-geometry writer writes approvals; a status is never dropped silently.
private fun revisionStatusNote(model: KStepModel): String? {
    val statuses = model.revisionStatuses
    if (statuses.isEmpty()) return null
    // ADR-0234: assemblies and raw product definitions can carry a status, too.
    val onlyParts = statuses.all { model.declaredRevisionOf(it.productDefinition)?.fromPart == true }
    val what = if (onlyParts) "part(s)" else "part(s) or assembly(ies)"
    // ADR-0235: no names in the note
    val details =
        if (statuses.any { it.approver != null || it.approvalDate != null }) {
            " The approver and date were not written either."
        } else {
            ""
        }
    return "kstep export: the revision status of ${statuses.size} $what was NOT written: it needs merged geometry." +
        details
}

// ADR-0236: like the statuses, a sequence is only written with merged geometry.
private fun revisionSequenceNote(model: KStepModel): String? =
    model.revisionSequences.size.takeIf { it > 0 }?.let {
        "kstep export: the earlier revisions of $it part(s) were NOT written: they need merged geometry."
    }

// ADR-0237: like the sequences, an effectivity is only written with merged geometry. No id in the note.
private fun usageEffectivityNote(model: KStepModel): String? {
    val usages = java.util.IdentityHashMap<Any, Boolean>()
    model.usageEffectivities.forEach { usages[it.usage] = true }
    return usages.size.takeIf { it > 0 }?.let {
        "kstep export: the effectivity of $it assembly usage(s) was NOT written: it needs merged geometry."
    }
}

// ADR-0238: like the effectivities, only written with merged geometry. No id in the note.
private fun configurationNote(model: KStepModel): String? =
    model.configurations.size.takeIf { it > 0 }?.let {
        "kstep export: $it configuration item(s) were NOT written: they need merged geometry."
    }

// ADR-0239: only written with merged geometry. Counts only: no id and no name in the note.
private fun changeNote(model: KStepModel): String? {
    if (model.changeRequests.isEmpty() && model.changeOrders.isEmpty()) return null
    return "kstep export: ${model.changeRequests.size} change request(s) and ${model.changeOrders.size} change " +
        "order(s) were NOT written: they need merged geometry."
}

internal fun stepSuccessText(
    rootCount: Int,
    shapeCount: Int,
    geometry: GeometryReport?,
    outPath: String,
): String =
    if (geometry?.merged == true && geometry.sketchCount > 0) {
        val sketches = "${geometry.sketchCount} sketch(es) with ${geometry.curveCount} curve(s)"
        val roots = if (rootCount > 0) "$rootCount root(s) and " else ""
        if (geometry.unmergedReason != null || shapeCount == 0) {
            if (geometry.sketchCount == 1 && rootCount == 0 && shapeCount == 0) {
                // byte-identical to the single-sketch export of v0.8.0
                "Exported ${geometry.curveCount} sketch curve(s) as wireframe geometry to $outPath"
            } else {
                "Exported $roots$sketches as wireframe geometry to $outPath"
            }
        } else {
            val placed = if (geometry.usageCount > 0) " and ${geometry.usageCount} placed usage(s)" else ""
            "Exported $rootCount root(s) with $shapeCount geometric shape(s) and ${geometry.sketchCount} sketch(es) " +
                "(${geometry.curveCount} curve(s))$placed to $outPath"
        }
    } else if (geometry?.merged == true) {
        val placed = geometry.usageCount
        val placedText = if (placed > 0) " and $placed placed usage(s)" else ""
        "Exported $rootCount root(s) with $shapeCount geometric shape(s)$placedText to $outPath"
    } else {
        "Exported $rootCount root(s) to $outPath"
    }

internal class ProducedTarget(
    val target: ScriptExportTarget,
    val bytes: ByteArray,
    /** The `meshExport` object of an STL/3MF target, `null` otherwise. */
    val meshExport: JsonObject?,
)

internal sealed interface MeshProduction {
    class Ok(
        val produced: ProducedTarget,
        val warnings: List<String>,
    ) : MeshProduction

    data class Failed(
        val kind: ExportTargetsErrorKind,
        val message: String,
    ) : MeshProduction

    data class ScriptFailed(
        val outcome: KStepScriptOutcome,
    ) : MeshProduction
}

private fun renderFormatOf(format: ScriptExportFormat): RenderFormat =
    when (format) {
        ScriptExportFormat.GLB -> RenderFormat.GLB
        ScriptExportFormat.STL -> RenderFormat.STL
        ScriptExportFormat.THREE_MF -> RenderFormat.THREE_MF
        ScriptExportFormat.STEP -> error("STEP is produced by produceStepText, not by the preview renderer")
        ScriptExportFormat.DXF, ScriptExportFormat.SVG ->
            error("DXF and SVG are produced by produceSketchTarget, not by the preview renderer")
    }

/** A DXF/SVG target from the registered sketches (ADR-0136), without any printing or exiting. */
internal sealed interface SketchProduction {
    class Ok(
        val produced: ProducedTarget,
    ) : SketchProduction

    data class Failed(
        val kind: ExportTargetsErrorKind,
        val message: String,
    ) : SketchProduction
}

/**
 * The DXF or SVG file of [target], drawn from `model.sketches` (plain data: it needs neither OCCT nor an open shape).
 * No registered sketch is [ExportTargetsErrorKind.SKETCH_REQUIRED]; numbers the writers refuse are
 * [ExportTargetsErrorKind.SKETCH_EXPORT_FAILED]. Nothing is written either way.
 */
internal fun produceSketchTarget(
    model: KStepModel,
    target: ScriptExportTarget,
): SketchProduction {
    if (model.sketches.isEmpty()) {
        return SketchProduction.Failed(
            ExportTargetsErrorKind.SKETCH_REQUIRED,
            "${shownName(target.fileName)} needs at least one sketchShape(...) registration; nothing was written",
        )
    }
    val text =
        try {
            when (target.format) {
                ScriptExportFormat.DXF -> SketchDxfWriter.writeAssignments(model.sketches)
                ScriptExportFormat.SVG -> SketchSvgWriter.writeAssignments(model.sketches)
                else -> error("not a sketch format: ${target.format.id}")
            }
        } catch (e: SketchExportException) {
            return SketchProduction.Failed(
                ExportTargetsErrorKind.SKETCH_EXPORT_FAILED,
                "${shownName(target.fileName)}: ${model.display.clean(e.message.orEmpty())}",
            )
        }
    return SketchProduction.Ok(ProducedTarget(target, text.toByteArray(Charsets.UTF_8), null))
}

/**
 * A mesh target through [PreviewRenderer], like `kstep render -f <format>` (the renderer evaluates the script itself and
 * closes the shapes it registered, so the planning model cannot be handed in). Like the desktop worker it needs real
 * geometry, never a text card inside a `.glb`/`.stl`/`.3mf`. [planned] are the targets of the planning evaluation; if
 * this evaluation declares something else the script is not deterministic and nothing may be written.
 */
internal fun produceMeshTarget(
    command: CliCommand.ExportTargets,
    target: ScriptExportTarget,
    planned: List<ScriptExportTarget>,
    standardValues: StandardValueFiles = StandardValueFiles.NONE,
): MeshProduction {
    val format = renderFormatOf(target.format)
    val request =
        PreviewRequest(
            source = PreviewSource.ScriptFile(File(command.scriptPath)),
            format = format,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            withStep = false,
            outPathHint = null,
            meshToleranceMm = if (format.isMeshExport) command.toleranceMm else null,
            // The second evaluation must see the same overrides as the planning one (ADR-0192) and the same values
            // (ADR-0205).
            parameters = command.parameters,
            standardValues = standardValues,
        )
    val outcome =
        try {
            PreviewRenderer.render(request)
        } catch (e: PreviewEncodingException) {
            return MeshProduction.Failed(ExportTargetsErrorKind.WRITE_FAILED, e.message ?: "encoding error")
        } catch (e: IllegalArgumentException) {
            // A hostile/invalid mesh made the STL/3MF writer fail closed (ADR-0049 D8).
            return MeshProduction.Failed(ExportTargetsErrorKind.MESH_EXPORT_INVALID, e.message ?: "invalid mesh")
        }
    return when (outcome) {
        is PreviewOutcome.InvalidRequest ->
            MeshProduction.Failed(ExportTargetsErrorKind.INVALID_REQUEST, outcome.message.removePrefix("Error: "))
        is PreviewOutcome.ScriptFailed -> MeshProduction.ScriptFailed(outcome.outcome)
        // Unreachable: this request never sets validateModel (validation runs earlier, on the model).
        is PreviewOutcome.ModelValidationFailed ->
            MeshProduction.Failed(ExportTargetsErrorKind.INVALID_REQUEST, "model validation failed")
        // Unreachable: this request never sets a position (export has no --at, ADR-0218).
        is PreviewOutcome.PositionFailed ->
            MeshProduction.Failed(ExportTargetsErrorKind.INVALID_REQUEST, outcome.message)
        is PreviewOutcome.Rendered -> {
            val unavailable =
                outcome.contentKind != PreviewContentKind.GEOMETRY ||
                    (format.isMeshExport && outcome.meshExport == null)
            if (unavailable) {
                MeshProduction.Failed(
                    ExportTargetsErrorKind.GEOMETRY_UNAVAILABLE,
                    "no geometry for ${shownName(
                        target.fileName,
                    )} (${outcome.fallbackReason ?: "no_printable_geometry"}); " +
                        "nothing was written",
                )
            } else if (outcome.exportTargets.map { it.format to it.fileName } !=
                planned.map { it.format.id to it.fileName }
            ) {
                MeshProduction.Failed(
                    ExportTargetsErrorKind.TARGETS_CHANGED,
                    "the script declared different export targets on a second evaluation; nothing was written",
                )
            } else {
                MeshProduction.Ok(
                    ProducedTarget(
                        target,
                        outcome.bytes,
                        outcome.meshExport?.let { meshExportJson(it, command.toleranceMm) },
                    ),
                    outcome.warnings,
                )
            }
        }
    }
}

private const val DEFAULT_WIDTH = 1024
private const val DEFAULT_HEIGHT = 768
private const val TEMP_PREFIX = ".kstep-export-"

internal class WrittenTarget(
    val produced: ProducedTarget,
    val path: Path,
    val replaced: Boolean,
)

/** Pure: the `--output json` document of a successful run. */
internal fun exportTargetsReportJson(
    outDir: Path,
    rootCount: Int,
    shapeCount: Int,
    written: List<WrittenTarget>,
    validation: JsonElement?,
    geometry: JsonElement?,
    sketchGeometry: GeometryReport? = null,
    standards: JsonObject? = null,
): JsonObject =
    buildJsonObject {
        put("status", "success")
        put("command", "export")
        put("outDir", outDir.toString())
        put("rootCount", rootCount)
        put("shapeCount", shapeCount)
        putJsonArray("targets") {
            for (w in written) {
                add(
                    buildJsonObject {
                        put("format", w.produced.target.format.id)
                        put("fileName", w.produced.target.fileName)
                        put("outPath", w.path.toString())
                        put("byteLength", w.produced.bytes.size)
                        put("replaced", w.replaced)
                        w.produced.meshExport?.let { put("meshExport", it) }
                    },
                )
            }
        }
        if (validation != null) put("validation", validation)
        if (geometry != null) put("geometry", geometry)
        putSketchReport(sketchGeometry)
        if (standards != null) put("standards", standards)
    }

private fun report(
    json: Boolean,
    kind: ExportTargetsErrorKind,
    message: String,
    written: List<String> = emptyList(),
    code: String? = null,
): Nothing {
    if (json) {
        outLine(
            buildJsonObject {
                put("status", "error")
                put("command", "export")
                put("errorKind", kind.id)
                if (code != null) put("code", code)
                put("message", message)
                if (written.isNotEmpty()) putJsonArray("written") { written.forEach { add(it) } }
            }.toString(),
        )
    } else {
        errLine("kstep export: $message")
        if (written.isNotEmpty()) errLine("kstep export: already written: ${written.joinToString(", ")}")
    }
    exitProcess(1)
}

/**
 * The desktop export worker's DXF/SVG path (ADR-0137): one file of the registered sketches at `command.outPath`. Prints
 * exactly one JSON document and exits 1 on any error; nothing is written then.
 */
internal fun runExportSketch(command: CliCommand.ExportSketch) {
    val outcome = KStepScriptHost.eval(File(command.scriptPath))
    val model =
        when (outcome) {
            is KStepScriptOutcome.Success -> outcome.model
            else -> printExportError(true, outcome, "export")
        }
    // exitProcess skips `finally`: every path below closes the shapes first.
    val extension = command.format.extensions.first()
    val production = produceSketchTarget(model, ScriptExportTarget(command.format, "out$extension"))
    val sketchReport =
        GeometryReport(
            merged = true,
            shapeCount = 0,
            occt = OcctAvailability.Unavailable("not queried"),
            curveCount = model.sketches.sumOf { it.curves.size },
            sketchCount = model.sketches.size,
            sketches = sketchSummaries(model),
        )
    val rootCount = model.roots.size
    closeShapes(model)
    val produced =
        when (production) {
            is SketchProduction.Ok -> production.produced
            is SketchProduction.Failed -> report(true, production.kind, production.message)
        }
    val out =
        try {
            Paths.get(command.outPath).toAbsolutePath()
        } catch (_: InvalidPathException) {
            report(true, ExportTargetsErrorKind.WRITE_FAILED, "the output path is not valid")
        }
    val dir = out.parent ?: report(true, ExportTargetsErrorKind.WRITE_FAILED, "the output folder cannot be determined")
    val fileName =
        out.fileName?.toString()
            ?: report(true, ExportTargetsErrorKind.WRITE_FAILED, "the output path has no file name")
    when (val r = ConvertFiles.writeAtomic(dir, fileName, produced.bytes, true, TEMP_PREFIX)) {
        ConvertFiles.WriteResult.Written -> Unit
        ConvertFiles.WriteResult.AlreadyExists ->
            report(
                true,
                ExportTargetsErrorKind.TARGET_EXISTS,
                "the output file appeared meanwhile",
            )
        is ConvertFiles.WriteResult.Failed -> report(true, ExportTargetsErrorKind.WRITE_FAILED, r.message)
    }
    outLine(
        buildJsonObject {
            put("status", "success")
            put("outPath", out.toString())
            put("rootCount", rootCount)
            put("byteLength", produced.bytes.size)
            putSketchReport(sketchReport)
        }.toString(),
    )
}

/** Prints and exits 1 on any error; nothing is written before every selected target is checked and produced. */
internal fun runExportTargets(command: CliCommand.ExportTargets) {
    val json = command.jsonOutput
    // ADR-0205: read once; the planning evaluation and every mesh target see the same objects.
    val standardValues =
        try {
            loadStandardValues(command.standardValuePaths)
        } catch (e: StandardsException) {
            printExportError(json, e.toLoadFailure(), "export")
        }
    projectWarnings(standardValues, command.scriptPath).forEach { errLine("kstep export: $it") }
    val outcome = KStepScriptHost.eval(File(command.scriptPath), command.parameters, standardValues)
    val model =
        when (outcome) {
            is KStepScriptOutcome.Success -> outcome.model
            else -> printExportError(json, outcome, "export")
        }

    // Shapes are released on every path; exitProcess skips `finally`, so every failure closes explicitly first.
    fun fail(
        kind: ExportTargetsErrorKind,
        message: String,
        code: String? = null,
    ): Nothing {
        closeShapes(model)
        report(json, kind, message, code = code)
    }

    val targets =
        when (val selected = selectExportTargets(model.exportTargets, command.selection)) {
            is TargetSelectionResult.Ok -> selected.targets
            is TargetSelectionResult.Failed -> fail(selected.kind, selected.message)
        }

    command.toleranceMm?.let { tol ->
        if (!(tol.isFinite() && tol > 0.0)) {
            fail(ExportTargetsErrorKind.INVALID_REQUEST, "--tolerance must be a finite number greater than 0, got $tol")
        }
        if (targets.none { it.format == ScriptExportFormat.STL || it.format == ScriptExportFormat.THREE_MF }) {
            fail(ExportTargetsErrorKind.INVALID_REQUEST, "--tolerance applies only to stl and 3mf targets")
        }
    }

    if (command.kinematics && targets.none { it.format == ScriptExportFormat.STEP }) {
        fail(ExportTargetsErrorKind.INVALID_REQUEST, "--kinematics applies only to a step target")
    }
    if (command.validationProperties && targets.none { it.format == ScriptExportFormat.STEP }) {
        fail(ExportTargetsErrorKind.INVALID_REQUEST, "--validation-properties applies only to a step target")
    }

    val outDirPath =
        try {
            if (command.outDir !=
                null
            ) {
                Paths.get(command.outDir)
            } else {
                Paths.get(command.scriptPath).toAbsolutePath().parent
            }
        } catch (_: InvalidPathException) {
            fail(ExportTargetsErrorKind.OUT_DIR_INVALID, "the output folder is not a valid path")
        } ?: fail(ExportTargetsErrorKind.OUT_DIR_INVALID, "the output folder cannot be determined")
    val outReal =
        when (val dir = ConvertFiles.resolveOutDir(outDirPath)) {
            is ConvertFiles.DirResult.Ok -> dir.real
            is ConvertFiles.DirResult.Failed -> fail(ExportTargetsErrorKind.OUT_DIR_INVALID, dir.message)
        }
    val scriptReal =
        try {
            Paths.get(command.scriptPath).toRealPath()
        } catch (_: java.io.IOException) {
            Paths.get(command.scriptPath).toAbsolutePath()
        } catch (_: InvalidPathException) {
            Paths.get(command.scriptPath).toAbsolutePath()
        }

    val exists = HashSet<String>()
    for (target in targets) {
        when (val check = ConvertFiles.checkTarget(outReal, target.fileName, scriptReal)) {
            is ConvertFiles.TargetCheck.Invalid ->
                fail(ExportTargetsErrorKind.TARGET_INVALID, "${shownName(target.fileName)}: ${check.message}")
            is ConvertFiles.TargetCheck.Exists -> exists += target.fileName
            is ConvertFiles.TargetCheck.Free -> Unit
        }
    }
    if (exists.isNotEmpty() && !command.force) {
        fail(
            ExportTargetsErrorKind.TARGET_EXISTS,
            "${exists.joinToString(
                ", ",
            ) { shownName(it) }} already exists; use --force to replace it. Nothing was written.",
        )
    }

    val rootCount = model.roots.size
    val shapeCount = model.shapes.size
    val validation =
        if (command.validate) validateForExport(model, json) { closeShapes(model) } else null

    // ADR-0218: once per run; without --kinematics no target carries kinematics.
    if (!command.kinematics) kinematicsNote(model)?.let { errLine(it) }

    val stepTarget = targets.firstOrNull { it.format == ScriptExportFormat.STEP }
    var stepProduction: StepProduction.Ok? = null
    if (stepTarget != null) {
        val produced =
            produceStepText(model, command.requireGeometry, command.kinematics, command.validationProperties)
        when (val step = produced) {
            is StepProduction.Ok -> stepProduction = step
            is StepProduction.Failed -> {
                closeShapes(model)
                val runtime = step.runtime
                if (runtime != null) printExportError(json, runtime, "export")
                printGeometryExportError(json, step.errorKind, step.code.orEmpty(), step.message)
            }
        }
    }
    closeShapes(model)
    if (command.kinematics) {
        kinematicsNote(model, written = true, otherTargets = targets.size > 1)?.let { errLine(it) }
    }
    stepProduction?.geometry?.validationPropertyParts?.takeIf { it > 0 }?.let {
        errLine(validationPropertiesNote(it, otherTargets = targets.size > 1))
    }

    val produced = ArrayList<ProducedTarget>()
    for (target in targets) {
        if (target.format == ScriptExportFormat.STEP) {
            produced += ProducedTarget(target, StepFileWriter.encode(target.fileName, stepProduction!!.text), null)
            continue
        }
        if (target.format == ScriptExportFormat.DXF || target.format == ScriptExportFormat.SVG) {
            when (val sketch = produceSketchTarget(model, target)) {
                is SketchProduction.Ok -> produced += sketch.produced
                is SketchProduction.Failed -> report(json, sketch.kind, sketch.message)
            }
            continue
        }
        when (val mesh = produceMeshTarget(command, target, model.exportTargets, standardValues)) {
            is MeshProduction.Ok -> {
                mesh.warnings.forEach { errLine("kstep export: ${model.display.clean(it)}") }
                produced += mesh.produced
            }
            is MeshProduction.Failed -> report(json, mesh.kind, model.display.clean(mesh.message))
            is MeshProduction.ScriptFailed -> printExportError(json, mesh.outcome, "export")
        }
    }
    stepProduction?.stderrNotes?.forEach { errLine(it) }

    val written = ArrayList<WrittenTarget>()
    for (p in produced) {
        val name = p.target.fileName
        val replaced = name in exists
        when (val r = ConvertFiles.writeAtomic(outReal, name, p.bytes, command.force, TEMP_PREFIX)) {
            ConvertFiles.WriteResult.Written -> written += WrittenTarget(p, outReal.resolve(name), replaced)
            ConvertFiles.WriteResult.AlreadyExists ->
                report(
                    json,
                    ExportTargetsErrorKind.TARGET_EXISTS,
                    "${shownName(name)} appeared meanwhile; use --force to replace it",
                    written.map { shownName(it.produced.target.fileName) },
                )
            is ConvertFiles.WriteResult.Failed ->
                report(
                    json,
                    ExportTargetsErrorKind.WRITE_FAILED,
                    "${shownName(name)}: ${r.message}",
                    written.map { shownName(it.produced.target.fileName) },
                )
        }
    }

    // ADR-0203: the values and deviations of the planning evaluation.
    if (json) {
        val standards = standardsJson(model.standardValues, model.parameters)
        val document =
            exportTargetsReportJson(
                outReal,
                rootCount,
                shapeCount,
                written,
                validation?.let { validationSummaryJson(it) },
                stepProduction?.geometry?.let { geometryJson(it) },
                stepProduction?.geometry,
                standards,
            ).toString()
        outLine(if (standards != null) asciiJson(document) else document)
    } else {
        for (w in written) {
            if (w.produced.target.format == ScriptExportFormat.STEP) {
                outLine(stepSuccessText(rootCount, shapeCount, stepProduction?.geometry, w.path.toString()))
            } else {
                outLine("Wrote ${w.path}")
            }
        }
        if (validation != null) outLine(validation.passedText())
        standardLines(model.standardValues, model.parameters).forEach { outLine(it) }
    }
}
