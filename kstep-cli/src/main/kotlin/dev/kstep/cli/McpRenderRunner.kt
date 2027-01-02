package dev.kstep.cli

import dev.kstep.core.io.PrivateFiles
import dev.kstep.mcp.RenderImageFormat
import dev.kstep.mcp.RenderRunRequest
import dev.kstep.mcp.RenderRunResponse
import dev.kstep.mcp.RenderRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
 * Renders for the MCP tool `render` (ADR-0188): the script runs in [DesktopRenderWorker] (`kstep render --format png|svg
 * --require-geometry --output json`) in a supervised child JVM with the bounds of `kstep import` (heap 2g,
 * `ExitOnOutOfMemoryError`, wall-clock kill at [timeoutMillis], orphan bound, own temp directory), so a script is never
 * evaluated in the MCP server process. The image is written to a private temp folder and read back with a size and a
 * magic check; the folder is removed on every path. `--require-geometry` is mandatory: without it `kstep render` quietly
 * draws a text card instead of the model. Only paths and numbers go on the command line, never content. The child's
 * stderr is dropped here and never reaches the MCP client.
 */
class McpRenderRunner(
    private val timeoutMillis: Long = ImportWatchdog.resolveTimeoutMillis(),
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
    private val workerCommand: (args: List<String>, tmp: Path, timeoutMillis: Long) -> List<String> =
        { args, tmp, timeout ->
            ImportWorkerLaunch.command(
                args,
                timeout,
                mainClass = DesktopRenderWorker.MAIN_CLASS,
                tmpDir = tmp,
                extraJvmOptions = listOf("-Djava.awt.headless=true"),
            )
        },
) : RenderRunner {
    override suspend fun render(request: RenderRunRequest): RenderRunResponse =
        withContext(Dispatchers.IO) { renderBlocking(request) }

    private fun renderBlocking(request: RenderRunRequest): RenderRunResponse {
        val dir =
            try {
                PrivateFiles.createTempDirectory("kstep-mcp-render")
            } catch (_: IOException) {
                return error("io_error", "cannot create a temporary folder")
            }
        try {
            val out = dir.resolve("render." + request.format.id)
            val args = mcpRenderWorkerArgs(request, out)
            val outcome =
                try {
                    supervisorFactory(timeoutMillis, MAX_STDOUT_BYTES).runWith { tmp ->
                        workerCommand(args, tmp, timeoutMillis)
                    }
                } catch (e: IllegalStateException) {
                    WorkerOutcome.StartFailed(e.message.orEmpty())
                }
            if (outcome is WorkerOutcome.TimedOut) {
                return error(
                    "timeout",
                    "the render ran longer than the limit and was stopped",
                )
            }
            return when (val verdict = judgeWorkerOutcome(true, timeoutMillis, outcome, "render")) {
                is WorkerVerdict.Failure ->
                    error(
                        if (verdict.kind.jsonKind ==
                            "limit_exceeded"
                        ) {
                            "too_large"
                        } else {
                            verdict.kind.jsonKind
                        },
                        verdict.message,
                    )
                is WorkerVerdict.PassThrough -> result(verdict.stdout, out, request.format)
            }
        } finally {
            deleteTreeQuietly(dir)
        }
    }

    private fun result(
        stdout: ByteArray,
        out: Path,
        format: RenderImageFormat,
    ): RenderRunResponse {
        val json =
            try {
                val line =
                    String(stdout, ImportWorkerLaunch.stdoutCharset())
                        .lineSequence()
                        .filter { it.isNotBlank() }
                        .lastOrNull() ?: return RenderRunResponse(null, null)
                Json.parseToJsonElement(line) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return RenderRunResponse(null, null)
        val status = (json["status"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (status == "error") return RenderRunResponse(errorJson(json), null)
        if (status != "success") return RenderRunResponse(null, null)
        // A script without any shape renders a text summary and succeeds even with --require-geometry; the agent asked
        // for a picture of the geometry, so that is a failure, not an image (ADR-0188).
        if ((json["content"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull != "geometry") {
            return RenderRunResponse(
                buildJsonObject {
                    put("status", "error")
                    put("errorKind", "geometry_unavailable")
                    put("message", NO_GEOMETRY_MESSAGE)
                },
                null,
            )
        }
        val document =
            when (val read = readBoundedRegularFile(out, MAX_IMAGE_BYTES)) {
                is BoundedRead.Ok -> read.bytes
                BoundedRead.TooLarge -> return error("too_large", "the image is larger than $MAX_IMAGE_BYTES bytes")
                BoundedRead.Missing -> return RenderRunResponse(null, null)
            }
        if (!looksLike(document, format)) return RenderRunResponse(null, null)
        return RenderRunResponse(buildJsonObject { put("status", "success") }, document)
    }

    private fun errorJson(json: JsonObject): JsonObject {
        val kind = (json["errorKind"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
        val code = (json["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val message =
            (json["message"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: (json["fallbackReason"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: kind.ifBlank { "the render failed" }
        val lines =
            (json["diagnostics"] as? JsonArray)
                ?.mapNotNull { d ->
                    (d as? JsonObject)?.takeIf { (it["severity"] as? JsonPrimitive)?.contentOrNull == "ERROR" }?.let {
                        ((it["message"] as? JsonPrimitive)?.contentOrNull)
                    }
                }?.take(MAX_LINES)
                .orEmpty()
        return when {
            kind == "geometry_unavailable" ->
                buildJsonObject {
                    put("status", "error")
                    put("errorKind", "geometry_unavailable")
                    put("message", NO_GEOMETRY_MESSAGE)
                }
            kind == "runtime_error" && code == "KSTEP-S-020" ->
                buildJsonObject {
                    put("status", "error")
                    put("errorKind", "expectation_failed")
                    put("message", message)
                    json["expectations"]?.let { put("expectations", it) }
                }
            kind == "io_error" -> error("io_error", message).json!!
            else ->
                buildJsonObject {
                    put("status", "error")
                    put("errorKind", "script_failed")
                    put("message", message)
                    if (lines.isNotEmpty()) putJsonArray("lines") { lines.forEach { add(JsonPrimitive(it)) } }
                }
        }
    }

    private fun error(
        kind: String,
        message: String,
    ) = RenderRunResponse(
        buildJsonObject {
            put("status", "error")
            put("errorKind", kind)
            put("message", message)
        },
        null,
    )

    companion object {
        /** What the render child may print: one JSON line of a few KiB; 1 MiB is generous. */
        const val MAX_STDOUT_BYTES: Int = 1024 * 1024

        /** The largest image read back; 4 million pixels fit well below this. */
        const val MAX_IMAGE_BYTES: Int = 16 * 1024 * 1024
        private const val MAX_LINES = 5
        private const val NO_GEOMETRY_MESSAGE =
            "render needs a script with at least one shape(...) and the OCCT geometry bridge; no image was drawn"
        private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        private const val SVG_TAG = "<svg"

        /** The image starts like the format says: the PNG signature, or `<svg` (after an optional XML declaration). */
        internal fun looksLike(
            bytes: ByteArray,
            format: RenderImageFormat,
        ): Boolean =
            when (format) {
                RenderImageFormat.PNG ->
                    bytes.size > PNG_MAGIC.size &&
                        bytes.copyOfRange(0, PNG_MAGIC.size).contentEquals(PNG_MAGIC)
                RenderImageFormat.SVG -> {
                    val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8)
                    head.startsWith(SVG_TAG) || (head.startsWith("<?xml") && head.contains(SVG_TAG))
                }
            }
    }
}

/** The argv of [DesktopRenderWorker]: the real script path, the private out file, then format and numbers only. */
internal fun mcpRenderWorkerArgs(
    request: RenderRunRequest,
    out: Path,
): List<String> =
    listOf(
        request.scriptPath.toString(),
        "--format",
        request.format.id,
        "--out",
        out.toString(),
        "--width",
        request.width.toString(),
        "--height",
        request.height.toString(),
        "--require-geometry",
        "--output",
        "json",
    )

internal sealed interface BoundedRead {
    class Ok(
        val bytes: ByteArray,
    ) : BoundedRead

    data object TooLarge : BoundedRead

    data object Missing : BoundedRead
}

/** A regular file (no link), measured before it is read, at most [max] bytes, and not empty. */
internal fun readBoundedRegularFile(
    path: Path,
    max: Int,
): BoundedRead =
    try {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        when {
            !attrs.isRegularFile || attrs.size() == 0L -> BoundedRead.Missing
            attrs.size() > max -> BoundedRead.TooLarge
            else ->
                Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use {
                    val bytes = it.readNBytes(max + 1)
                    if (bytes.size > max) BoundedRead.TooLarge else BoundedRead.Ok(bytes)
                }
        }
    } catch (_: IOException) {
        BoundedRead.Missing
    }

/** Removes [dir] and everything below it without following links; best effort, the folder is private under the temp folder. */
internal fun deleteTreeQuietly(dir: Path) {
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
        // best effort
    }
}
