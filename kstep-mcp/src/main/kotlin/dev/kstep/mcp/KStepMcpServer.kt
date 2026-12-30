package dev.kstep.mcp

import dev.kstep.mcp.tools.registerApprovalTool
import dev.kstep.mcp.tools.registerBillOfMaterialsTool
import dev.kstep.mcp.tools.registerBuildApplicationContextTool
import dev.kstep.mcp.tools.registerBuildApprovalStatusTool
import dev.kstep.mcp.tools.registerBuildDescriptionAttributeTool
import dev.kstep.mcp.tools.registerBuildIdAttributeTool
import dev.kstep.mcp.tools.registerBuildNameAttributeTool
import dev.kstep.mcp.tools.registerBuildNextAssemblyUsageOccurrenceTool
import dev.kstep.mcp.tools.registerBuildOrganizationTool
import dev.kstep.mcp.tools.registerBuildPersonAndOrganizationTool
import dev.kstep.mcp.tools.registerBuildPersonTool
import dev.kstep.mcp.tools.registerBuildProductContextTool
import dev.kstep.mcp.tools.registerBuildProductDefinitionContextTool
import dev.kstep.mcp.tools.registerBuildProductDefinitionFormationTool
import dev.kstep.mcp.tools.registerBuildProductDefinitionOccurrenceTool
import dev.kstep.mcp.tools.registerBuildProductDefinitionTool
import dev.kstep.mcp.tools.registerBuildProductTool
import dev.kstep.mcp.tools.registerDrawingTool
import dev.kstep.mcp.tools.registerExportPart21Tool
import dev.kstep.mcp.tools.registerGetEntityTool
import dev.kstep.mcp.tools.registerInterferenceTool
import dev.kstep.mcp.tools.registerJointListTool
import dev.kstep.mcp.tools.registerListEntitiesTool
import dev.kstep.mcp.tools.registerMeasureTool
import dev.kstep.mcp.tools.registerMotionTool
import dev.kstep.mcp.tools.registerMotionVideoTool
import dev.kstep.mcp.tools.registerParameterTools
import dev.kstep.mcp.tools.registerReadConfigurationTool
import dev.kstep.mcp.tools.registerReadPmiTool
import dev.kstep.mcp.tools.registerRenderTool
import dev.kstep.mcp.tools.registerRunScriptTool
import dev.kstep.mcp.tools.registerStandardsListTool
import dev.kstep.mcp.tools.registerValidateModelTool
import dev.kstep.mcp.tools.registerVerifyTool
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered

private val logger = KotlinLogging.logger {}

/**
 * The version this server reports to MCP clients: the jar manifest's `Implementation-Version` (set from the
 * project version in `kstep-mcp/build.gradle.kts`), or `"unknown"` when running from a class directory such as
 * a test classpath.
 */
internal fun serverVersion(): String = KStepMcpServerMarker::class.java.`package`?.implementationVersion ?: "unknown"

private object KStepMcpServerMarker

private const val BASE_TOOL_COUNT = 20

/**
 * Assembles the kSTEP MCP server: all sixteen AP242 entity builders (kSTEP M2 Welle 10 — six V1
 * entities plus six support entities the codegen-generated shapes now require — plus, since ADR-0023,
 * `product_definition_occurrence` and the three `*_attribute` entities) as `build_*`
 * tools, `export_part21` (wrapping `kstep-step21`'s `Part21Writer` unmodified), and the
 * `list_entities`/`get_entity` introspection tools (plus `run_script`, `list_parameters` and `set_parameters` when a
 * [ScriptRunner] is given, ADR-0133 and ADR-0193, and
 * `read_pmi` plus the `include_pmi` argument of `run_script` when a [PmiReader] is given, ADR-0164 wave 6h) —
 * `drawing` when a [DrawingRunner] is given, ADR-0168) —
 * and `verify` when a [VerifyRunner] is given (ADR-0199) —
 * and `standards_list` when [McpCapabilities.standardsList] is set (ADR-0211) —
 * and `bill_of_materials` when a [BomRunner] is given (ADR-0212) —
 * and `interference` when an [InterferenceCheckRunner] is given (ADR-0216) —
 * and `motion` and `list_joints` when a [MotionCheckRunner] is given (ADR-0226) —
 * and `motion_video` when a [MotionVideoRunner] is given (ADR-0231) —
 * and `read_configuration` when a [ConfigurationDataReader] is given (ADR-0240) —
 * all sharing one [EntityStore], scoped to
 * this [Server] instance for its process lifetime (one store per server, reset only on restart;
 * see [EntityStore]'s own KDoc for why that's the right session boundary given what the
 * `kotlin-sdk` actually exposes here).
 */
fun buildServer(
    store: EntityStore = EntityStore(),
    scriptRunner: ScriptRunner? = null,
    pmiReader: PmiReader? = null,
): Server = buildServer(store, scriptRunner, pmiReader, null)

/** As above, with `drawing` only when a [drawingRunner] is given (ADR-0168). */
fun buildServer(
    store: EntityStore,
    scriptRunner: ScriptRunner?,
    pmiReader: PmiReader?,
    drawingRunner: DrawingRunner?,
): Server = buildServer(store, McpCapabilities(scriptRunner, pmiReader, drawingRunner))

/**
 * The optional tool families of the server (ADR-0186 D2, ADR-0188); each one exists only when its capability is given,
 * which the `kstep mcp --allow-*` flags decide. A parameter object, so that a new family does not need another
 * positional overload of [buildServer].
 */
data class McpCapabilities(
    /** `run_script` (ADR-0133), `list_parameters` and `set_parameters` (ADR-0193), all with `--allow-scripts`. */
    val scriptRunner: ScriptRunner? = null,
    /** `read_pmi` and `run_script`'s `include_pmi` (`--allow-pmi-read`), ADR-0164 wave 6h. */
    val pmiReader: PmiReader? = null,
    /** `drawing` (`--allow-drawing`), ADR-0168. */
    val drawingRunner: DrawingRunner? = null,
    /** `measure` (`--allow-measure`), ADR-0188: reads a STEP file, runs no script. */
    val measureReader: MeasureReader? = null,
    /** `render` (`--allow-render`), ADR-0188: runs scripts as local code. */
    val renderRunner: RenderRunner? = null,
    /** `verify` (ADR-0199), with `--allow-scripts`: runs scripts as local code. */
    val verifyRunner: VerifyRunner? = null,
    /** `standards_list` (`--allow-standards-list`), ADR-0211: lists rule files, runs no script, shows no value. */
    val standardsList: Boolean = false,
    /** `bill_of_materials` (ADR-0212), with `--allow-scripts`: runs scripts as local code. */
    val bomRunner: BomRunner? = null,
    /** `interference` (ADR-0216), with `--allow-scripts`: runs scripts as local code. */
    val interferenceRunner: InterferenceCheckRunner? = null,
    /** `motion` and `list_joints` (ADR-0226), with `--allow-scripts`: runs scripts as local code. */
    val motionRunner: MotionCheckRunner? = null,
    /**
     * `motion_video` (`--allow-motion-video`), ADR-0231: runs scripts as local code and writes a new folder; an own
     * flag, `--allow-scripts` does not include it.
     */
    val motionVideoRunner: MotionVideoRunner? = null,
    /** `read_configuration` (`--allow-configuration-read`), ADR-0240: reads a STEP file, runs no script. */
    val configurationReader: ConfigurationDataReader? = null,
)

/** The server with exactly the tool families of [capabilities] (ADR-0188). */
fun buildServer(
    store: EntityStore,
    capabilities: McpCapabilities,
): Server {
    val scriptRunner = capabilities.scriptRunner
    val pmiReader = capabilities.pmiReader
    val drawingRunner = capabilities.drawingRunner
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = serverVersion()),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerBuildApplicationContextTool(server, store)
    registerBuildProductContextTool(server, store)
    registerBuildProductDefinitionContextTool(server, store)
    registerBuildApprovalStatusTool(server, store)
    registerBuildPersonTool(server, store)
    registerBuildOrganizationTool(server, store)
    registerBuildProductTool(server, store)
    registerBuildPersonAndOrganizationTool(server, store)
    registerBuildProductDefinitionFormationTool(server, store)
    registerBuildProductDefinitionTool(server, store)
    registerBuildProductDefinitionOccurrenceTool(server, store)
    registerBuildNextAssemblyUsageOccurrenceTool(server, store)
    registerBuildNameAttributeTool(server, store)
    registerBuildDescriptionAttributeTool(server, store)
    registerBuildIdAttributeTool(server, store)
    registerApprovalTool(server, store)
    registerExportPart21Tool(server, store)
    registerListEntitiesTool(server, store)
    registerGetEntityTool(server, store)
    registerValidateModelTool(server, store)
    var toolCount = BASE_TOOL_COUNT
    // One reader for both tools, so that at most one PMI worker runs at a time.
    val serialReader = pmiReader?.let { SerializingPmiReader(it) }
    if (scriptRunner != null) {
        registerRunScriptTool(server, scriptRunner, pmiReader = serialReader)
        // ADR-0193: the two parameter tools share one lock, so at most one of their workers runs at a time.
        registerParameterTools(server, SerializingScriptRunner(scriptRunner))
        toolCount += 3
    } else {
        logger.info {
            "run_script, list_parameters and set_parameters disabled; start with 'kstep mcp --allow-scripts' to enable"
        }
    }
    if (serialReader != null) {
        registerReadPmiTool(server, serialReader)
        toolCount++
    } else {
        logger.info { "read_pmi disabled; start with 'kstep mcp --allow-pmi-read' to enable" }
    }
    if (drawingRunner != null) {
        registerDrawingTool(server, SerializingDrawingRunner(drawingRunner))
        toolCount++
    } else {
        logger.info { "drawing disabled; start with 'kstep mcp --allow-drawing' to enable" }
    }
    val measureReader = capabilities.measureReader
    if (measureReader != null) {
        registerMeasureTool(server, SerializingMeasureReader(measureReader))
        toolCount++
    } else {
        logger.info { "measure disabled; start with 'kstep mcp --allow-measure' to enable" }
    }
    val renderRunner = capabilities.renderRunner
    if (renderRunner != null) {
        registerRenderTool(server, SerializingRenderRunner(renderRunner))
        toolCount++
    } else {
        logger.info { "render disabled; start with 'kstep mcp --allow-render' to enable" }
    }
    val verifyRunner = capabilities.verifyRunner
    if (verifyRunner != null) {
        registerVerifyTool(server, SerializingVerifyRunner(verifyRunner))
        toolCount++
    } else {
        logger.info { "verify disabled; start with 'kstep mcp --allow-scripts' to enable" }
    }
    if (capabilities.standardsList) {
        registerStandardsListTool(server)
        toolCount++
    } else {
        logger.info { "standards_list disabled; start with 'kstep mcp --allow-standards-list' to enable" }
    }
    val bomRunner = capabilities.bomRunner
    if (bomRunner != null) {
        registerBillOfMaterialsTool(server, SerializingBomRunner(bomRunner))
        toolCount++
    } else {
        logger.info { "bill_of_materials disabled; start with 'kstep mcp --allow-scripts' to enable" }
    }
    val interferenceRunner = capabilities.interferenceRunner
    if (interferenceRunner != null) {
        registerInterferenceTool(server, SerializingInterferenceCheckRunner(interferenceRunner))
        toolCount++
    } else {
        logger.info { "interference disabled; start with 'kstep mcp --allow-scripts' to enable" }
    }
    val motionRunner = capabilities.motionRunner
    if (motionRunner != null) {
        // ADR-0226: both tools share one lock.
        val serialMotion = SerializingMotionCheckRunner(motionRunner)
        registerMotionTool(server, serialMotion)
        registerJointListTool(server, serialMotion)
        toolCount += 2
    } else {
        logger.info { "motion and list_joints disabled; start with 'kstep mcp --allow-scripts' to enable" }
    }
    val motionVideoRunner = capabilities.motionVideoRunner
    if (motionVideoRunner != null) {
        registerMotionVideoTool(server, SerializingMotionVideoRunner(motionVideoRunner))
        toolCount++
    } else {
        logger.info { "motion_video disabled; start with 'kstep mcp --allow-motion-video' to enable" }
    }
    val configurationReader = capabilities.configurationReader
    if (configurationReader != null) {
        registerReadConfigurationTool(server, SerializingConfigurationDataReader(configurationReader))
        toolCount++
    } else {
        logger.info { "read_configuration disabled; start with 'kstep mcp --allow-configuration-read' to enable" }
    }
    logger.info { "kSTEP MCP server assembled: $toolCount tools registered" }
    return server
}

/** Kept for binary compatibility with callers compiled before the PMI reader existed (ADR-0164 wave 6h). */
fun buildServer(
    store: EntityStore,
    scriptRunner: ScriptRunner?,
): Server = buildServer(store, scriptRunner, null, null)

/**
 * Runs [server] over stdio until the session closes. `Server.createSession` returns as soon as
 * the transport is connected — its reader/processor/writer coroutines already run in the
 * background — so without the `Job()`/`onClose`/`join()` idiom below, this function (and the
 * process, if called from `main`) would return before a single message is ever read.
 */
suspend fun runStdioServer(server: Server = buildServer()) {
    val transport =
        StdioServerTransport(
            input = System.`in`.asSource().buffered(),
            output = System.out.asSink().buffered(),
        )
    logger.info { "kSTEP MCP server starting stdio session" }
    val session = server.createSession(transport)
    val done = Job()
    session.onClose {
        logger.info { "kSTEP MCP server stdio session closed" }
        done.complete()
    }
    done.join()
}

/**
 * `kstep mcp [--allow-scripts]`: runs the server over stdio, with `run_script` only when a [scriptRunner] is given
 * (ADR-0133). Takes no SDK type, so that `kstep-cli` needs no compile dependency on the MCP SDK.
 */
suspend fun runStdioServerWith(scriptRunner: ScriptRunner?) = runStdioServerWith(scriptRunner, null)

/**
 * As above, with `read_pmi` (and `run_script`'s `include_pmi`) only when a [pmiReader] is given (ADR-0164 wave 6h).
 */
suspend fun runStdioServerWith(
    scriptRunner: ScriptRunner?,
    pmiReader: PmiReader?,
) = runStdioServerWith(scriptRunner, pmiReader, null)

/** As above, with `drawing` only when a [drawingRunner] is given (ADR-0168). */
suspend fun runStdioServerWith(
    scriptRunner: ScriptRunner?,
    pmiReader: PmiReader?,
    drawingRunner: DrawingRunner?,
) = runStdioServer(buildServer(EntityStore(), scriptRunner, pmiReader, drawingRunner))

/** As above, for every tool family of [capabilities] (ADR-0188). */
suspend fun runStdioServerWith(capabilities: McpCapabilities) = runStdioServer(buildServer(EntityStore(), capabilities))

// Manual dev-time entry point for running this module standalone (e.g. `./gradlew
// :kstep-mcp:run`) without going through the `kstep mcp` subcommand kstep-cli wires up
// (M2 Welle 3) — that subcommand calls runStdioServer() directly, it doesn't invoke this main.
fun main() =
    runBlocking {
        runStdioServer()
    }
