package dev.kstep.cli

import dev.kstep.core.io.PrivateFiles
import dev.kstep.mcp.DrawingDocumentFormat
import dev.kstep.mcp.DrawingRunRequest
import dev.kstep.mcp.DrawingRunResponse
import dev.kstep.mcp.DrawingRunner
import dev.kstep.render.drawing.DrawingFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Draws for the MCP tool `drawing` (ADR-0168), always in a supervised child JVM with the bounds of `kstep import` (heap
 * 2g, `ExitOnOutOfMemoryError`, wall-clock kill, orphan bound, own temp directory):
 *  - a STEP file runs in [DrawingWorker] (60 s, the SVG comes back base64 in the one JSON line),
 *  - a script runs in [DesktopExportWorker] with `--format drawing` (120 s, the SVG is written to a private temp folder
 *    and read back with a size check), so a script is never evaluated in the MCP server process.
 *
 * Both paths return the same normalised answer. Only paths and enum ids go on the command line, never content. The
 * child's stderr is dropped here and never reaches the MCP client.
 */
class McpDrawingRunner(
    private val stepTimeoutMillis: Long = ImportWatchdog.resolveTimeoutMillis(),
    private val scriptTimeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
    private val stepCommand: (args: List<String>, tmp: Path, timeoutMillis: Long) -> List<String> =
        { args, tmp, timeout ->
            ImportWorkerLaunch.command(
                args,
                timeout,
                mainClass = DrawingWorker.MAIN_CLASS,
                tmpDir = tmp,
                extraJvmOptions = listOf("-Djava.awt.headless=true"),
            )
        },
    private val scriptCommand: (args: List<String>, tmp: Path, timeoutMillis: Long) -> List<String> =
        { args, tmp, timeout ->
            ImportWorkerLaunch.command(
                args,
                timeout,
                mainClass = DesktopExportWorker.MAIN_CLASS,
                tmpDir = tmp,
                extraJvmOptions = listOf("-Djava.awt.headless=true"),
            )
        },
) : DrawingRunner {
    override suspend fun draw(request: DrawingRunRequest): DrawingRunResponse =
        withContext(Dispatchers.IO) {
            if (request.stepInput) drawStep(request) else drawScript(request)
        }

    private fun drawStep(request: DrawingRunRequest): DrawingRunResponse {
        if (request.partsList) {
            return error("invalid_request", "parts list needs a script; a STEP input is not supported")
        }
        val args = mcpDrawingWorkerArgs(request)
        val outcome =
            try {
                supervisorFactory(stepTimeoutMillis, DrawingWorker.MAX_STDOUT_BYTES).runWith { tmp ->
                    stepCommand(args, tmp, stepTimeoutMillis)
                }
            } catch (e: IllegalStateException) {
                WorkerOutcome.StartFailed(e.message.orEmpty())
            }
        if (outcome is WorkerOutcome.TimedOut) return error("timeout", "the drawing ran longer than the limit")
        return when (val verdict = judgeWorkerOutcome(true, stepTimeoutMillis, outcome, "drawing")) {
            is WorkerVerdict.Failure -> error(verdict.kind.jsonKind, verdict.message)
            is WorkerVerdict.PassThrough ->
                when (val result = decodeDrawingWorkerResult(verdict.stdout, request.format.toRender())) {
                    is DrawingWorkerResult.Error -> error(result.kind, result.message)
                    is DrawingWorkerResult.Success ->
                        DrawingRunResponse(
                            buildJsonObject {
                                put("status", "success")
                                put("projection", result.projection.id)
                                put("isoMethod", result.projection.isoMethodNumber)
                                put("instances", result.instances)
                                put("scale", result.scale)
                                result.sheet?.let { put("sheet", it) }
                                if (result.sections.isNotEmpty()) put("sections", sectionLinesJson(result.sections))
                                putJsonArray("views") {
                                    result.stats.forEach {
                                        add(
                                            buildJsonObject {
                                                put("view", it.view)
                                                put("direction", it.direction)
                                                put("visible", it.visible)
                                                put("hidden", it.hidden)
                                            },
                                        )
                                    }
                                }
                                put("warnings", buildJsonArray { result.warnings.forEach { add(JsonPrimitive(it)) } })
                            },
                            result.document,
                        )
                }
        }
    }

    private fun drawScript(request: DrawingRunRequest): DrawingRunResponse {
        val dir =
            try {
                PrivateFiles.createTempDirectory("kstep-mcp-drawing")
            } catch (_: IOException) {
                return error("io_error", "cannot create a temporary folder")
            }
        try {
            val out =
                dir.resolve(
                    when (request.format) {
                        DrawingDocumentFormat.PDF -> "drawing.pdf"
                        DrawingDocumentFormat.DXF -> "drawing.dxf"
                        DrawingDocumentFormat.PNG -> "drawing.png"
                        DrawingDocumentFormat.SVG -> "drawing.svg"
                    },
                )
            val args = mcpScriptDrawingArgs(request, out)
            val outcome =
                try {
                    supervisorFactory(scriptTimeoutMillis, MAX_SCRIPT_STDOUT_BYTES).runWith { tmp ->
                        scriptCommand(args, tmp, scriptTimeoutMillis)
                    }
                } catch (e: IllegalStateException) {
                    WorkerOutcome.StartFailed(e.message.orEmpty())
                }
            if (outcome is WorkerOutcome.TimedOut) return error("timeout", "the drawing ran longer than the limit")
            return when (val verdict = judgeWorkerOutcome(true, scriptTimeoutMillis, outcome, "export")) {
                is WorkerVerdict.Failure -> error(verdict.kind.jsonKind, verdict.message)
                is WorkerVerdict.PassThrough -> scriptResult(verdict.stdout, out, request.format.toRender())
            }
        } finally {
            deleteRecursively(dir)
        }
    }

    private fun scriptResult(
        stdout: ByteArray,
        out: Path,
        format: DrawingFormat,
    ): DrawingRunResponse {
        val json =
            try {
                Json.parseToJsonElement(String(stdout, ImportWorkerLaunch.stdoutCharset())) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return DrawingRunResponse(null, null)
        val status = (json["status"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (status == "error") return DrawingRunResponse(errorJson(json), null)
        if (status != "success") return DrawingRunResponse(null, null)
        val document = readBounded(out, format) ?: return DrawingRunResponse(null, null)
        if (!validateDrawingDocument(document, format)) return DrawingRunResponse(null, null)
        val normalised =
            buildJsonObject {
                put("status", "success")
                for (key in listOf(
                    "projection",
                    "isoMethod",
                    "instances",
                    "scale",
                    "sheet",
                    "views",
                    "warnings",
                    "sections",
                )) {
                    json[key]?.let { put(key, it) }
                }
            }
        return DrawingRunResponse(normalised, document)
    }

    /** The document the child wrote: a regular file (no link), measured before it is read, at most the format's limit. */
    private fun readBounded(
        out: Path,
        format: DrawingFormat,
    ): ByteArray? =
        try {
            val max = maxDrawingBytes(format)
            val attrs = Files.readAttributes(out, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attrs.isRegularFile || attrs.size() > max || attrs.size() == 0L) {
                null
            } else {
                Files.newInputStream(out, LinkOption.NOFOLLOW_LINKS).use {
                    it.readNBytes(max + 1)
                }
            }
        } catch (_: IOException) {
            null
        }

    private fun errorJson(json: JsonObject): JsonObject {
        val kind = (json["errorKind"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: "script_failed"
        val message =
            (json["message"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: (json["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: kind
        val lines =
            (json["diagnostics"] as? JsonArray)
                ?.mapNotNull { ((it as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull }
                ?.take(MAX_LINES)
                .orEmpty()
        return buildJsonObject {
            put("status", "error")
            put("errorKind", kind)
            put("message", message)
            if (lines.isNotEmpty()) putJsonArray("lines") { lines.forEach { add(JsonPrimitive(it)) } }
        }
    }

    private fun error(
        kind: String,
        message: String,
    ) = DrawingRunResponse(
        buildJsonObject {
            put("status", "error")
            put("errorKind", kind)
            put("message", message)
        },
        null,
    )

    private fun deleteRecursively(dir: Path) {
        try {
            Files.walkFileTree(
                dir,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(
                        file: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        Files.deleteIfExists(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(
                        dir: Path,
                        exc: IOException?,
                    ): FileVisitResult {
                        Files.deleteIfExists(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        } catch (_: IOException) {
            // best effort: the folder is private and under the system temp folder
        }
    }

    companion object {
        /** What the script child may print: one JSON line of a few KiB; 1 MiB is generous. */
        const val MAX_SCRIPT_STDOUT_BYTES: Int = 1024 * 1024
        private const val MAX_LINES = 5
    }
}

/** The argv of the STEP worker: the real path, then only enum ids (never content). */
internal fun mcpDrawingWorkerArgs(request: DrawingRunRequest): List<String> =
    buildList {
        add(request.sourcePath.toString())
        addAll(drawingOptionArgs(request))
        when (request.format) {
            DrawingDocumentFormat.PDF -> add("--pdf")
            DrawingDocumentFormat.DXF -> add("--dxf")
            DrawingDocumentFormat.PNG -> {
                add("--png")
                request.pngWidth?.let {
                    add(PNG_WIDTH_FLAG)
                    add(it.toString())
                }
            }
            DrawingDocumentFormat.SVG -> Unit
        }
    }

/** The argv of `DesktopExportWorker --format drawing`: the real script path, the private out file, then enum ids. */
internal fun mcpScriptDrawingArgs(
    request: DrawingRunRequest,
    out: Path,
): List<String> =
    buildList {
        add(request.sourcePath.toString())
        addAll(
            listOf(
                "--format",
                when (request.format) {
                    DrawingDocumentFormat.PDF -> "drawing-pdf"
                    DrawingDocumentFormat.DXF -> "drawing-dxf"
                    DrawingDocumentFormat.PNG -> "drawing-png"
                    DrawingDocumentFormat.SVG -> "drawing"
                },
                "--out",
                out.toString(),
                "--output",
                "json",
            ),
        )
        addAll(drawingOptionArgs(request))
        // Scripts only (ADR-0215): a STEP input with a parts list is refused before any worker starts.
        if (request.partsList) add("--parts-list")
        if (request.format == DrawingDocumentFormat.PNG) {
            request.pngWidth?.let {
                add(PNG_WIDTH_FLAG)
                add(it.toString())
            }
        }
    }

private fun drawingOptionArgs(request: DrawingRunRequest): List<String> =
    buildList {
        request.projection?.let {
            add("--projection")
            add(if (it == "third_angle") "third" else "first")
        }
        request.views?.let {
            add("--views")
            add(it.joinToString(","))
        }
        if (request.addIsometric) add("--isometric")
        request.sheet?.let {
            add("--sheet")
            add(it)
        }
        request.orientation?.let {
            add("--orientation")
            add(it)
        }
        request.scale?.let {
            add("--scale")
            add(it)
        }
        request.dimensions?.let {
            add("--dimensions")
            add(it)
        }
        if (request.centerlines) add("--centerlines")
        request.sections.forEach {
            add("--section")
            add("${it.name}:${it.plane}=${it.offset}")
        }
        request.titleBlock?.let {
            add(TitleBlockCodec.FLAG)
            add(
                TitleBlockCodec.encode(
                    dev.kstep.geometry.drawing.TitleBlock
                        .fromMap(it.toMap()),
                ),
            )
        }
    }

internal fun DrawingDocumentFormat.toRender(): DrawingFormat =
    when (this) {
        DrawingDocumentFormat.SVG -> DrawingFormat.SVG
        DrawingDocumentFormat.PDF -> DrawingFormat.PDF
        DrawingDocumentFormat.DXF -> DrawingFormat.DXF
        DrawingDocumentFormat.PNG -> DrawingFormat.PNG
    }
