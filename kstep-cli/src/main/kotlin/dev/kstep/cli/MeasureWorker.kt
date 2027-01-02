package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.ImportedValidationProperties
import dev.kstep.shape.importer.StepImportErrorKind
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import dev.kstep.shape.importer.StepInputException
import dev.kstep.shape.importer.StepInputValidation
import dev.kstep.shape.importer.ValidationStatus
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import kotlin.system.exitProcess

/**
 * Entry point of the measure worker of the MCP tool `measure` (ADR-0188). Not a user command: only [McpMeasureReader]
 * starts this class, as a separate JVM supervised like the `kstep import` worker (heap bound, wall-clock kill, orphan
 * bound, private temp directory). The STEP file can be hostile, so it is never read in the MCP server process, and no
 * script is run.
 *
 * The one argument is the STEP file; the worker prints exactly one JSON line (`command` is `measure`) and exits with 0
 * or 1. Values are per part definition, in part coordinates, in millimetres; the totals come from the import.
 */
object MeasureWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.MeasureWorker"

    /** Exit code of a worker started with arguments that are not one file path (never happens via the MCP server). */
    const val USAGE_EXIT_CODE: Int = 2

    /** The part cap of the tool: the answer has to fit into a model's context. */
    const val MAX_PARTS: Int = 100

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val path = parse(args.toList())
        if (path == null) {
            errLine("kstep measure worker: invalid arguments")
            exitProcess(USAGE_EXIT_CODE)
        }
        startOrphanBound()
        // OCCT first: without it there is nothing to measure, whatever the file says.
        val availability = OcctKernel.availability()
        if (availability is OcctAvailability.Unavailable) {
            outLine(
                importErrorReport(
                    true,
                    StepImportErrorKind.GEOMETRY_UNAVAILABLE,
                    cleanText(availability.reason),
                    "measure",
                ),
            )
            exitProcess(1)
        }
        val bytes =
            try {
                StepInputValidation.readValidated(path)
            } catch (e: StepInputException) {
                outLine(importErrorReport(true, e.kind, e.message.orEmpty(), "measure"))
                exitProcess(1)
            }
        val model =
            when (val result = StepImporter.read(bytes)) {
                is StepImportResult.Failure -> {
                    outLine(importErrorReport(true, result.kind, result.message, "measure"))
                    exitProcess(1)
                }
                is StepImportResult.Success -> result.model
            }
        // closed before exitProcess on every path (exitProcess skips `finally`)
        val report =
            try {
                measureImported(model)
            } finally {
                model.close()
            }
        outLine(report)
    }

    /** The document of one import: one entry per part (at most [MAX_PARTS]), measured in part coordinates. */
    internal fun measureImported(model: ImportedStepModel): JsonObject =
        buildJsonObject {
            put("status", "success")
            put("command", "measure")
            put("unit", "mm")
            put(
                "parts",
                buildJsonArray {
                    model.parts.take(MAX_PARTS).forEach { part ->
                        add(
                            buildJsonObject {
                                put("index", part.index)
                                put("name", cleanText(part.name))
                                put("productId", part.productId?.let { JsonPrimitive(cleanText(it)) } ?: JsonNull)
                                val shape = part.shape
                                if (shape == null) {
                                    put("error", "the file carries no geometry for this part")
                                } else {
                                    try {
                                        val m = shape.measurement
                                        put("volume", jsonNum(m.volume))
                                        put("area", jsonNum(m.area))
                                        put("boundingBox", boxJson(m.boundingBox))
                                        put(
                                            "centroid",
                                            m.centroid?.let {
                                                buildJsonObject {
                                                    put("x", jsonNum(it.x))
                                                    put("y", jsonNum(it.y))
                                                    put("z", jsonNum(it.z))
                                                }
                                            } ?: JsonNull,
                                        )
                                        put("centroidKind", m.centroidKind?.id?.let { JsonPrimitive(it) } ?: JsonNull)
                                        put("valid", m.valid)
                                        put("solidCount", m.solidCount)
                                    } catch (e: RuntimeException) {
                                        put("error", "measurement failed (${e::class.simpleName})")
                                    }
                                }
                            },
                        )
                    }
                },
            )
            put("partsTruncated", model.parts.size > MAX_PARTS)
            model.validationProperties?.let { put("validationProperties", validationSummary(it)) }
            put(
                "totals",
                buildJsonObject {
                    put("occurrenceCount", model.totals.occurrenceCount)
                    put("volume", jsonNum(model.totals.volume))
                    put("boundingBox", boxJson(model.totals.boundingBox))
                },
            )
        }

    /** Status and counts of the comparison (ADR-0223); no text of the file. */
    private fun validationSummary(checked: ImportedValidationProperties): JsonObject =
        buildJsonObject {
            put("status", checked.status.name.lowercase(Locale.ROOT))
            put("partsChecked", checked.parts.count { it.status != ValidationStatus.UNCHECKED })
            put("partsDeviating", checked.parts.count { it.status == ValidationStatus.DEVIATION })
            put("notEvaluated", checked.notEvaluated)
            put("unassigned", checked.unassigned)
            put("unrecognised", checked.unrecognised)
        }

    /** The file path, or `null` unless the arguments are exactly one non-empty path that is no option and has no control character. */
    internal fun parse(args: List<String>): String? {
        if (args.size != 1) return null
        val path = args[0]
        if (path.isEmpty() || path.startsWith("-") || path.any { it.isISOControl() }) return null
        return path
    }
}
