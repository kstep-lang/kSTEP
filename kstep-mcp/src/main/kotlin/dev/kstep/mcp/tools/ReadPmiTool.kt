package dev.kstep.mcp.tools

import dev.kstep.geometry.StepContainer
import dev.kstep.mcp.PmiReadRequest
import dev.kstep.mcp.PmiReader
import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.limitExceededError
import dev.kstep.mcp.mcpToolCall
import dev.kstep.mcp.readPmiFailedError
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

private const val TOOL_NAME = "read_pmi"

/** Bound of the structured answer (the worker's JSON is hostile input). */
internal const val MAX_PMI_RESPONSE_BYTES = 256 * 1024

private val INPUT_SCHEMA =
    ToolSchema(
        properties =
            buildJsonObject {
                putJsonObject("path") {
                    put("type", "string")
                    put(
                        "description",
                        "STEP file (*.step, *.stp or compressed *.stpZ), relative to the server's working folder.",
                    )
                }
            },
        required = listOf("path"),
    )

/**
 * Registers `read_pmi` (ADR-0164 wave 6h). Only called when the server was started with `--allow-pmi-read`. The working
 * folder is fixed here once, as a real path; every argument is checked against it on each call.
 */
fun registerReadPmiTool(
    server: Server,
    reader: PmiReader,
    workDir: Path = Path.of("").toRealPath(),
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = TOOL_NAME,
        description =
            "Reads the semantic PMI (datums, dimensions, form tolerances, tolerances with datum reference frame) of " +
                "a STEP file in the working folder, in a separate, time-limited process. Only the AP242 layout kSTEP " +
                "writes is read, only in millimetres; other PMI is counted as unrecognised. stepFaces are STEP " +
                "entity numbers of ADVANCED_FACE instances, not face indices, and partIndex is always null. At most " +
                "500 items are returned (truncated says so). The result has the same form as the pmi object of " +
                "`kstep import --output json`.",
        inputSchema = INPUT_SCHEMA,
    ) { request ->
        mcpToolCall(TOOL_NAME) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val unknown = args.keys - setOf("path")
            if (unknown.isNotEmpty()) throw ToolInputException("unknown argument: ${unknown.first().take(40)}")
            val file =
                resolveExistingFile(
                    root,
                    strictString(args["path"], "path") ?: throw ToolInputException("path is required"),
                    "path",
                    StepContainer.STEP_SUFFIXES,
                    ignoreCase = true,
                )
            logger.info { "read_pmi started" }
            toResult(reader.read(PmiReadRequest(file)).json)
        }
    }
}

private fun toResult(json: JsonObject?): CallToolResult =
    when (val outcome = interpretPmi(json)) {
        is PmiOutcome.Failed ->
            when (outcome.errorKind) {
                "limit_exceeded", "file_too_large" -> limitExceededError(outcome.message)
                else -> readPmiFailedError(outcome.errorKind, outcome.message)
            }
        is PmiOutcome.Ok -> {
            val pmi = boundedPmi(outcome.pmi, MAX_PMI_RESPONSE_BYTES)
            CallToolResult(content = listOf(TextContent(text = pmiSummary(pmi))), structuredContent = pmi)
        }
    }
