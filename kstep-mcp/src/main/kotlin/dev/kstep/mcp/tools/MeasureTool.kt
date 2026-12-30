package dev.kstep.mcp.tools

import dev.kstep.geometry.StepContainer
import dev.kstep.mcp.MeasureReader
import dev.kstep.mcp.MeasureRequest
import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.limitExceededError
import dev.kstep.mcp.mcpToolCall
import dev.kstep.mcp.measureFailedError
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

private const val TOOL_NAME = "measure"
private const val MAX_PARTS = 100
private const val MAX_MEASURE_RESPONSE_BYTES = 64 * 1024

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

/** The error kinds a worker that reads a STEP file may report; shared with `read_configuration` (ADR-0240). */
internal val STEP_READ_ERROR_KINDS =
    setOf(
        "geometry_unavailable",
        "not_step",
        "read_failed",
        "external_reference",
        "invalid_path",
        "file_not_found",
        "symlink_rejected",
        "not_a_regular_file",
        "empty_file",
        "no_content",
        "unit_unresolved",
        "io_error",
        "archive_rejected",
    )

/**
 * Registers `measure` (ADR-0188). Only called when the server was started with `--allow-measure`. The tool reads a STEP
 * file in a separate, time-limited process and never runs a script. The working folder is fixed here once, as a real
 * path; every argument is checked against it on each call.
 */
fun registerMeasureTool(
    server: Server,
    reader: MeasureReader,
    workDir: Path = Path.of("").toRealPath(),
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = TOOL_NAME,
        description =
            "Measures the parts of a STEP file in the working folder, in a separate, time-limited " +
                "process; it runs no " +
                "code. Per part definition (in part coordinates, not placed): volume (mm3), surface area (mm2), " +
                "bounding box, centroid (volume centroid, or surface centroid for a part without volume), validity " +
                "(OCCT shape check) and solid count. validationProperties (if present) says whether the volume, " +
                "area and centroid stated in the file fit the geometry (passed, partial, deviation, unchecked). " +
                "totals come from the import: placed occurrences, summed volume " +
                "and the bounding box of the assembly. At most 100 parts are returned (partsTruncated says so). " +
                "Needs the OCCT geometry bridge; without it the tool answers geometry_unavailable.",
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
            logger.info { "measure started" }
            toResult(reader.measure(MeasureRequest(file)).json)
        }
    }
}

private fun toResult(json: JsonObject?): CallToolResult {
    if (json == null) return measureFailedError("invalid_result", "the worker produced no readable result")
    return when ((json["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
        "success" -> successResult(json)
        "error" -> errorResult(json)
        else -> measureFailedError("invalid_result", "the worker result has no status")
    }
}

private fun errorResult(json: JsonObject): CallToolResult {
    val kind = cleanText(json["errorKind"], 40).orEmpty()
    val message = cleanText(json["message"], 300) ?: kind.ifBlank { "the measurement failed" }
    return when {
        kind == "limit_exceeded" || kind == "file_too_large" -> limitExceededError(message)
        kind == "geometry_unavailable" ->
            measureFailedError(
                "geometry_unavailable",
                "measure needs the OCCT geometry bridge, which is not available: $message",
            )
        kind in STEP_READ_ERROR_KINDS -> measureFailedError(kind, message)
        else -> measureFailedError("invalid_result", "the worker reported an unknown error")
    }
}

private val VALIDATION_STATUSES = setOf("passed", "partial", "deviation", "unchecked")

private val VALIDATION_COUNTS =
    listOf("partsChecked", "partsDeviating", "notEvaluated", "unassigned", "unrecognised")

// Only the four status words and non-negative integers reach the answer; anything else drops the whole summary.
private fun cleanValidationProperties(element: JsonElement?): JsonObject? {
    val source = element as? JsonObject ?: return null
    val status =
        (source["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in VALIDATION_STATUSES }
            ?: return null
    val counts =
        VALIDATION_COUNTS.associateWith { key ->
            (source[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it >= 0 } ?: return null
        }
    return buildJsonObject {
        put("status", status)
        counts.forEach { (key, value) -> put(key, value) }
    }
}

private fun successResult(json: JsonObject): CallToolResult {
    val all =
        (json["parts"] as? JsonArray) ?: return measureFailedError("invalid_result", "the worker result has no parts")
    val rawParts = all.mapNotNull { it as? JsonObject }
    val workerTruncated = (json["partsTruncated"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
    val totals = json["totals"] as? JsonObject

    fun build(maxParts: Int): JsonObject =
        buildJsonObject {
            put("status", "ok")
            put("unit", "mm")
            val parts =
                rawParts.take(maxParts).map { part ->
                    val index = (part["index"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                    JsonObject(
                        buildMap {
                            put("index", index?.let { JsonPrimitive(it) } ?: JsonNull)
                            putAll(cleanMeasuredEntry(part, "productId"))
                        },
                    )
                }
            put("parts", JsonArray(parts))
            put("partsTruncated", workerTruncated || rawParts.size > parts.size)
            cleanValidationProperties(json["validationProperties"])?.let { put("validationProperties", it) }
            put(
                "totals",
                buildJsonObject {
                    put(
                        "occurrenceCount",
                        (totals?.get("occurrenceCount") as? JsonPrimitive)
                            ?.takeIf { !it.isString }
                            ?.intOrNull
                            ?.let { JsonPrimitive(it) } ?: JsonNull,
                    )
                    put("volume", finiteNumber(totals?.get("volume")) ?: JsonNull)
                    put("boundingBox", cleanBox(totals?.get("boundingBox")) ?: JsonNull)
                },
            )
        }
    var limit = MAX_PARTS
    var structured = build(limit)
    while (structured.toString().toByteArray(Charsets.UTF_8).size > MAX_MEASURE_RESPONSE_BYTES && limit > 0) {
        limit /= 2
        structured = build(limit)
    }
    val parts = (structured["parts"] as JsonArray)
    val total =
        ((structured["totals"] as JsonObject)["volume"] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.doubleOrNull
    val text =
        "Measured ${parts.size} part(s)" + (if (total != null) ", total volume $total mm3" else "") +
            (if ((structured["partsTruncated"] as JsonPrimitive).booleanOrNull == true) " (list truncated)" else "") +
            "."
    return CallToolResult(content = listOf(TextContent(text = text)), structuredContent = structured)
}
