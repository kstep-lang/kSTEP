package dev.kstep.mcp.tools

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.mcp.RenderImageFormat
import dev.kstep.mcp.RenderRunRequest
import dev.kstep.mcp.RenderRunResponse
import dev.kstep.mcp.RenderRunner
import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.limitExceededError
import dev.kstep.mcp.mcpToolCall
import dev.kstep.mcp.renderFailedError
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import java.util.Base64

private val logger = KotlinLogging.logger {}

private const val TOOL_NAME = "render"
private const val DEFAULT_WIDTH = 800
private const val DEFAULT_HEIGHT = 600
internal const val RENDER_MIN_SIDE = 64
internal const val RENDER_MAX_SIDE = 2048
internal const val RENDER_MAX_PIXELS = 4_000_000

/** An inline PNG answer is capped here; a larger image needs `out`. */
internal const val MAX_INLINE_PNG_BYTES = 1024 * 1024

private val ERROR_KINDS =
    setOf(
        "geometry_unavailable",
        "script_failed",
        "expectation_failed",
        "timeout",
        "too_large",
        "io_error",
        "invalid_result",
    )

private val INPUT_SCHEMA =
    ToolSchema(
        properties =
            buildJsonObject {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "Script file (*.kstep.kts), relative to the server's working folder.")
                }
                putJsonObject("format") {
                    put("type", "string")
                    putJsonArray("enum") {
                        add(JsonPrimitive("png"))
                        add(JsonPrimitive("svg"))
                    }
                    put("description", "png (default) or svg.")
                }
                putJsonObject("width") {
                    put("type", "integer")
                    put(
                        "description",
                        "Image width in pixels, $RENDER_MIN_SIDE..$RENDER_MAX_SIDE (default $DEFAULT_WIDTH).",
                    )
                }
                putJsonObject("height") {
                    put("type", "integer")
                    put(
                        "description",
                        "Image height in pixels, $RENDER_MIN_SIDE..$RENDER_MAX_SIDE (default $DEFAULT_HEIGHT).",
                    )
                }
                putJsonObject("out") {
                    put("type", "string")
                    put(
                        "description",
                        "Optional new .png/.svg file inside the working folder, matching format; it is never " +
                            "replaced. Without it the image is returned inline.",
                    )
                }
            },
        required = listOf("path"),
    )

/**
 * Registers `render` (ADR-0188). Only called when the server was started with `--allow-render`. The working folder is
 * fixed here once, as a real path; every argument is checked against it on each call.
 */
fun registerRenderTool(
    server: Server,
    runner: RenderRunner,
    workDir: Path = Path.of("").toRealPath(),
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = TOOL_NAME,
        description =
            "Executes the script as local code with your user rights. " +
                "Renders the geometry of a *.kstep.kts script from the working folder to a PNG or SVG image, in a " +
                "separate, time-limited process, so that you can look at the result. Width and height are " +
                "$RENDER_MIN_SIDE..$RENDER_MAX_SIDE pixels (at most 4 million pixels). The script needs at least one " +
                "shape(...) and the OCCT geometry bridge; otherwise the answer is geometry_unavailable (a text card " +
                "is never drawn). Without out a PNG up to 1 MiB (or an SVG up to 48 KiB) is returned inline; " +
                "with out " +
                "a new .png/.svg file is written and never replaces a file. Failed expectShape { } checks end " +
                "the run " +
                "as expectation_failed. Use only scripts you trust.",
        inputSchema = INPUT_SCHEMA,
    ) { request ->
        mcpToolCall(TOOL_NAME) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val unknown = args.keys - setOf("path", "format", "width", "height", "out")
            if (unknown.isNotEmpty()) throw ToolInputException("unknown argument: ${unknown.first().take(40)}")
            val script =
                resolveScript(
                    root,
                    strictString(args["path"], "path") ?: throw ToolInputException("path is required"),
                )
            val format =
                when (val id = strictString(args["format"], "format")) {
                    null, "png" -> RenderImageFormat.PNG
                    "svg" -> RenderImageFormat.SVG
                    else -> throw ToolInputException(
                        "format must be png or svg, not ${id.filter { !it.isISOControl() }.take(20)}",
                    )
                }
            val width = strictInt(args["width"], "width", RENDER_MIN_SIDE, RENDER_MAX_SIDE) ?: DEFAULT_WIDTH
            val height = strictInt(args["height"], "height", RENDER_MIN_SIDE, RENDER_MAX_SIDE) ?: DEFAULT_HEIGHT
            if (width.toLong() * height > RENDER_MAX_PIXELS) {
                throw ToolInputException("width * height must not exceed $RENDER_MAX_PIXELS pixels")
            }
            val out =
                strictString(args["out"], "out")?.let {
                    resolveNewFile(root, it, "out", listOf(".png", ".svg"))
                }
            if (out != null &&
                !out.fileName
                    .toString()
                    .lowercase()
                    .endsWith("." + format.id)
            ) {
                throw ToolInputException("out must end with .${format.id} to match format")
            }
            logger.info { "render started: format=${format.id} keepOutput=${out != null}" }
            val response = runner.render(RenderRunRequest(script, format, width, height))
            toResult(response, format, width, height, out, root)
        }
    }
}

private fun toResult(
    response: RenderRunResponse,
    format: RenderImageFormat,
    width: Int,
    height: Int,
    out: Path?,
    root: Path,
): CallToolResult {
    val json = response.json ?: return renderFailedError("invalid_result", "the worker produced no readable result")
    return when (cleanText(json["status"], 20)) {
        "error" -> failure(json)
        "success" -> {
            val document =
                response.document?.takeIf { it.isNotEmpty() }
                    ?: return renderFailedError("invalid_result", "the worker reported success without an image")
            if (out !=
                null
            ) {
                writeOut(document, format, width, height, out, root)
            } else {
                inline(document, format, width, height)
            }
        }
        else -> renderFailedError("invalid_result", "the worker result has no status")
    }
}

private fun failure(json: JsonObject): CallToolResult {
    val kind = cleanText(json["errorKind"], 40).orEmpty()
    val message = cleanText(json["message"], 300) ?: kind.ifBlank { "the render failed" }
    val lines =
        (json["lines"] as? JsonArray)
            ?.mapNotNull { cleanText(it, 300) }
            ?.take(5)
            .orEmpty()
    return when {
        kind == "limit_exceeded" -> limitExceededError(message)
        kind == "expectation_failed" ->
            renderFailedError(kind, message, lines, expectations = cleanExpectations(json["expectations"]))
        kind in ERROR_KINDS -> renderFailedError(kind, message, lines)
        else -> renderFailedError("script_failed", message, lines)
    }
}

private fun summary(
    prefix: String,
    format: RenderImageFormat,
    width: Int,
    height: Int,
    bytes: Int,
) = "$prefix ${format.id.uppercase()} image, ${width}x$height px, $bytes bytes."

private fun statistics(
    format: RenderImageFormat,
    width: Int,
    height: Int,
    bytes: Int,
    written: String?,
): JsonObject =
    buildJsonObject {
        put("status", "ok")
        put("format", format.id)
        put("width", width)
        put("height", height)
        put("bytes", bytes)
        put("written", written?.let { JsonPrimitive(it) } ?: JsonNull)
    }

private fun inline(
    document: ByteArray,
    format: RenderImageFormat,
    width: Int,
    height: Int,
): CallToolResult {
    val limit = if (format == RenderImageFormat.PNG) MAX_INLINE_PNG_BYTES else MAX_INLINE_SVG_BYTES
    if (document.size > limit) {
        return renderFailedError(
            "too_large_inline",
            "the ${format.id.uppercase()} is ${document.size} bytes, more than $limit for an inline answer; pass out to write it to a file",
        )
    }
    val structured = statistics(format, width, height, document.size, null)
    val head = TextContent(text = summary("Rendered", format, width, height, document.size))
    val content =
        when (format) {
            RenderImageFormat.PNG ->
                listOf(head, ImageContent(Base64.getEncoder().encodeToString(document), format.mime))
            RenderImageFormat.SVG -> listOf(head, TextContent(text = String(document, Charsets.UTF_8)))
        }
    return CallToolResult(content = content, structuredContent = structured)
}

private fun writeOut(
    document: ByteArray,
    format: RenderImageFormat,
    width: Int,
    height: Int,
    out: Path,
    root: Path,
): CallToolResult {
    try {
        // No-clobber and atomic: an existing file or link at the target is never touched, and a failure leaves neither
        // a partial output nor a stray temporary file behind.
        AtomicFileWriter.write(out, document, replaceExisting = false, createParentDirectories = false)
    } catch (_: FileAlreadyExistsException) {
        return renderFailedError("io_error", "the output file appeared meanwhile and is never replaced")
    } catch (_: IOException) {
        return renderFailedError("io_error", "the image could not be written")
    }
    val relative = root.relativize(out).toString().replace('\\', '/')
    return CallToolResult(
        content = listOf(TextContent(text = summary("Wrote $relative:", format, width, height, document.size))),
        structuredContent = statistics(format, width, height, document.size, relative),
    )
}
