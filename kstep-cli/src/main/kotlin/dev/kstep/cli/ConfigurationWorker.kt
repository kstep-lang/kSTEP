package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.shape.importer.ImportedComponent
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.StepImportErrorKind
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import dev.kstep.shape.importer.StepInputException
import dev.kstep.shape.importer.StepInputValidation
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.system.exitProcess

/**
 * Entry point of the configuration worker of the MCP tool `read_configuration` (ADR-0240). Not a user command: only
 * [McpConfigurationDataReader] starts this class, as a separate JVM supervised like the `kstep import` worker. The STEP
 * file can be hostile, so it is never read in the MCP server process, and no script is run.
 *
 * The one argument is the STEP file; the worker prints exactly one ASCII JSON line (`command` is `configuration`) and
 * exits with 0 or 1. The blocks are the ones of `kstep import --output json`.
 */
object ConfigurationWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.ConfigurationWorker"

    /** Exit code of a worker started with arguments that are not one file path (never happens via the MCP server). */
    const val USAGE_EXIT_CODE: Int = 2

    private const val COMMAND = "configuration"

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val path = parse(args.toList())
        if (path == null) {
            errLine("kstep configuration worker: invalid arguments")
            exitProcess(USAGE_EXIT_CODE)
        }
        startOrphanBound()
        // OCCT first: without it there is nothing to read, whatever the file says.
        val availability = OcctKernel.availability()
        if (availability is OcctAvailability.Unavailable) {
            fail(StepImportErrorKind.GEOMETRY_UNAVAILABLE, cleanText(availability.reason))
        }
        val bytes =
            try {
                StepInputValidation.readValidated(path)
            } catch (e: StepInputException) {
                fail(e.kind, e.message.orEmpty())
            }
        val model =
            when (val result = StepImporter.read(bytes)) {
                is StepImportResult.Failure -> fail(result.kind, result.message)
                is StepImportResult.Success -> result.model
            }
        // closed before the worker ends on every path (exitProcess skips `finally`)
        val report =
            try {
                configurationReport(model)
            } finally {
                model.close()
            }
        emit(report.toString())
    }

    // The report must not depend on the console code page (names with umlauts), so it is written as ASCII.
    private fun emit(json: String) = outLine(asciiJson(json))

    private fun fail(
        kind: StepImportErrorKind,
        message: String,
    ): Nothing {
        emit(importErrorReport(true, kind, message, COMMAND))
        exitProcess(1)
    }

    /** The document of one import: what the file states, with the blocks of `kstep import`. */
    internal fun configurationReport(model: ImportedStepModel): JsonObject =
        buildJsonObject {
            put("status", "success")
            put("command", COMMAND)
            put(
                "items",
                buildJsonArray {
                    for (part in model.parts) {
                        val revision = part.revision ?: continue
                        add(item("part", part.index, part.productId, part.name, jsonRevision(revision)))
                    }
                    for (assembly in model.assemblies) {
                        val revision = assembly.revision ?: continue
                        add(
                            item(
                                "assembly",
                                assembly.index,
                                assembly.productId,
                                assembly.name,
                                jsonRevision(revision),
                            ),
                        )
                    }
                },
            )
            put(
                "itemsWithoutRevision",
                model.parts.count { it.revision == null } + model.assemblies.count { it.revision == null },
            )
            put(
                "usages",
                buildJsonArray {
                    for (assembly in model.assemblies) {
                        for (component in assembly.components) {
                            usage(model, assembly.index, assembly.productId, component)?.let { add(it) }
                        }
                    }
                },
            )
            put(
                "productIds",
                buildJsonArray {
                    (model.parts.map { it.productId } + model.assemblies.map { it.productId })
                        .filterNotNull()
                        .distinct()
                        .forEach { add(JsonPrimitive(it)) }
                },
            )
            put("revisions", jsonRevisions(model.revisions))
            put("effectivities", block(model.effectivities, jsonEffectivities(model.effectivities)))
            put("configurations", block(model.configurations, jsonConfigurations(model.configurations)))
            put("changes", block(model.changes, jsonChanges(model.changes)))
        }

    // A block `kstep import` leaves out: the file states nothing, or it was not examined at all.
    private fun block(
        field: Any?,
        stated: JsonObject?,
    ): JsonObject =
        stated ?: buildJsonObject {
            if (field == null) {
                put("status", "not_read")
                put("reason", "not examined")
            } else {
                put("status", "none")
            }
        }

    private fun item(
        kind: String,
        index: Int,
        productId: String?,
        name: String,
        revision: kotlinx.serialization.json.JsonElement,
    ): JsonObject =
        buildJsonObject {
            put("kind", kind)
            put("index", index)
            put("productId", productId?.let { JsonPrimitive(it) } ?: JsonNull)
            put("name", name)
            put("revision", revision)
        }

    private fun usage(
        model: ImportedStepModel,
        assemblyIndex: Int,
        assemblyProductId: String?,
        component: ImportedComponent,
    ): JsonObject? {
        val effectivity = component.effectivity ?: return null
        val isPart = component.childKind == XcafNodeKind.PART
        val childId =
            if (isPart) {
                model.parts.getOrNull(component.childIndex)?.productId
            } else {
                model.assemblies.getOrNull(component.childIndex)?.productId
            }
        return buildJsonObject {
            put("assemblyIndex", assemblyIndex)
            put("assemblyProductId", assemblyProductId?.let { JsonPrimitive(it) } ?: JsonNull)
            put("name", component.name)
            put("usageId", component.usageId?.let { JsonPrimitive(it) } ?: JsonNull)
            put(
                "child",
                buildJsonObject {
                    put("kind", if (isPart) "part" else "assembly")
                    put("index", component.childIndex)
                    put("productId", childId?.let { JsonPrimitive(it) } ?: JsonNull)
                },
            )
            put("effectivity", jsonEffectivity(effectivity))
        }
    }

    /** The file path, or `null` unless the arguments are exactly one plain path (as for the measure worker). */
    internal fun parse(args: List<String>): String? = MeasureWorker.parse(args)
}
