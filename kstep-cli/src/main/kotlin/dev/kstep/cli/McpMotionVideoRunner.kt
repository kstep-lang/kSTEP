package dev.kstep.cli

import dev.kstep.mcp.MotionRunRequest
import dev.kstep.mcp.MotionVideoFailureKind
import dev.kstep.mcp.MotionVideoRunRequest
import dev.kstep.mcp.MotionVideoRunResponse
import dev.kstep.mcp.MotionVideoRunner
import dev.kstep.mcp.MotionVideoShown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

private const val PICTURES = "pictures"
private const val STAGING_MARK = ".motion-video-mcp-"
private const val SUCCESS_EXIT = 0
private const val ERROR_EXIT = 1
private const val REMOVE_ATTEMPTS = 5
private const val REMOVE_PAUSE_MILLIS = 200L
private const val MAX_HELD = 64
private const val MAX_WARNINGS = 20

/** Signature, chunk length, chunk type, width and height. */
private const val PNG_HEAD_BYTES = 24
private const val IHDR_LENGTH = 13
private const val IHDR_TYPE = 0x49484452
private val PNG_SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
private val UNITS = setOf("mm", "deg")
private val TRAVEL_CODE = Regex("""KSTEP-[TK]-\d{3}""")
private val INTEGER = Regex("""\d{1,9}""")
private const val UNUSABLE_PROGRAM =
    "the ffmpeg of the server start is not usable any more (moved, replaced or not executable); restart the server"

/**
 * Runs the MCP tool `motion_video` (ADR-0231). The script runs in a supervised child JVM ([McpMotionVideoWorker]) that
 * only writes PNG files into a private staging folder next to the requested one. This process checks them, runs ffmpeg
 * itself if it was configured at the server start, and only then moves the folder into place. [program] is the real path
 * of ffmpeg, checked by [mcpFfmpegProgram]; it never comes from a request.
 */
class McpMotionVideoRunner internal constructor(
    private val program: Path?,
    private val ffmpeg: FfmpegRunner,
    private val timeoutMillis: Long,
    private val maxPictureBytes: Long,
    private val supervisorFactory: (Long, Int, (Process) -> Unit) -> ImportWorkerSupervisor,
    private val workerCommand: (args: List<String>, tmp: Path, timeoutMillis: Long) -> List<String>,
) : MotionVideoRunner {
    constructor(program: Path?) : this(
        program,
        FfmpegRunner(),
        McpMotionVideoWorker.PICTURES_TIMEOUT_MILLIS,
        MAX_PICTURE_BYTES,
        { timeout, stdout, onStarted ->
            ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout, onStarted = onStarted)
        },
        { args, tmp, timeout ->
            ImportWorkerLaunch.command(
                args,
                timeout,
                mainClass = McpMotionVideoWorker.MAIN_CLASS,
                tmpDir = tmp,
                extraJvmOptions = listOf("-Djava.awt.headless=true"),
            )
        },
    )

    override val makesVideo: Boolean get() = program != null

    // Interruptible: a cancelled call ends the running process (the supervisor answers an interrupt with a kill).
    override suspend fun export(request: MotionVideoRunRequest): MotionVideoRunResponse =
        runInterruptible(Dispatchers.IO) { Run(request).execute() }

    /** One call. The lock orders the shutdown hook against process starts and the final move. */
    private inner class Run(
        private val request: MotionVideoRunRequest,
    ) {
        private val lock = Any()

        @Volatile
        private var aborted = false

        @Volatile
        private var active: Process? = null

        @Volatile
        private var staging: Path? = null

        private val hook = Thread({ abort() }, "kstep-motion-video-reaper")

        fun execute(): MotionVideoRunResponse =
            try {
                make()
            } catch (e: MotionVideoException) {
                // An interrupted ffmpeg looks like a timeout: it is a cancel.
                checkNotEnded()
                failed(e)
            } catch (e: PictureRefused) {
                checkNotEnded()
                MotionVideoRunResponse.Failed(e.kind, e.message.orEmpty())
            } catch (e: IOException) {
                checkNotEnded()
                ioError(e)
            } catch (e: SecurityException) {
                checkNotEnded()
                ioError(e)
            } finally {
                finish()
            }

        private fun make(): MotionVideoRunResponse {
            checkProgram()
            val out = request.outFolder
            checkTarget(out)
            checkNotEnded()
            val folder = Files.createTempDirectory(out.parent, ".${out.fileName}$STAGING_MARK")
            staging = folder
            try {
                Runtime.getRuntime().addShutdownHook(hook)
            } catch (_: IllegalStateException) {
                aborted = true
            }
            checkNotEnded()
            val pictures = folder.resolve(PICTURES)
            val outcome =
                supervisorFactory(timeoutMillis, McpScriptRunner.MAX_STDOUT_BYTES, ::started).runWith { tmp ->
                    workerCommand(mcpMotionVideoWorkerArgs(request, pictures), tmp, timeoutMillis)
                }
            active = null
            checkNotEnded()
            val accepted =
                when (val judged = judgeMotionVideoWorker(outcome, request)) {
                    is MotionVideoJudged.Refused -> return judged.response
                    is MotionVideoJudged.Accepted -> judged
                }
            val pictureBytes = checkPictures(pictures, request, maxPictureBytes)
            val videoBytes = program?.let { video(it, pictures) }
            checkTarget(out)
            synchronized(lock) {
                checkNotEnded()
                // Never REPLACE_EXISTING: a folder that appeared meanwhile stays.
                Files.move(pictures, out)
            }
            return MotionVideoRunResponse.Written(accepted.shown, pictureBytes, videoBytes, accepted.warnings)
        }

        private fun video(
            program: Path,
            pictures: Path,
        ): Long {
            checkProgram()
            checkNotEnded()
            encodeVideo(ffmpeg, program, pictures, request.fps, request.frames, ::started)
            active = null
            checkNotEnded()
            val names = pictureNames(request.frames) + VIDEO
            requireExactly(pictures, names)
            return Files.size(pictures.resolve(VIDEO))
        }

        private fun started(process: Process) {
            synchronized(lock) {
                active = process
                if (aborted) ImportWorkerSupervisor.kill(process)
            }
        }

        /** Also run by the shutdown hook: first the process, then the folder. */
        private fun abort() {
            val running =
                synchronized(lock) {
                    aborted = true
                    active
                }
            running?.let { ImportWorkerSupervisor.kill(it) }
            removeStaging()
        }

        private fun checkNotEnded() {
            if (aborted || Thread.currentThread().isInterrupted) throw InterruptedException("the run was ended")
        }

        private fun finish() {
            removeStaging()
            try {
                Runtime.getRuntime().removeShutdownHook(hook)
            } catch (_: IllegalStateException) {
                // already shutting down: the hook runs and finds nothing left
            }
        }

        private fun removeStaging() {
            val folder = staging ?: return
            // The pause between two attempts must also work after a cancel.
            var interrupted = Thread.interrupted()
            for (attempt in 1..REMOVE_ATTEMPTS) {
                WorkerTempDir.deleteRecursively(folder)
                if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) break
                try {
                    Thread.sleep(REMOVE_PAUSE_MILLIS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }

        private fun checkProgram() {
            val configured = program ?: return
            val now =
                externalProgram(configured.toString(), "ffmpeg") {
                    throw MotionVideoException(MotionVideoCodes.PROGRAM, UNUSABLE_PROGRAM)
                }
            if (now != configured) throw MotionVideoException(MotionVideoCodes.PROGRAM, UNUSABLE_PROGRAM)
        }

        private fun failed(e: MotionVideoException): MotionVideoRunResponse {
            var text = e.message.orEmpty()
            program?.let { text = text.replace(it.toString(), "<program>") }
            staging?.let { text = text.replace(it.toString(), "<out>") }
            val kind = videoKindOf(e.code, e.reason) ?: MotionVideoFailureKind.WORKER_FAILED
            return MotionVideoRunResponse.Failed(kind, withoutPaths(text), e.code)
        }

        private fun ioError(e: Exception): MotionVideoRunResponse =
            MotionVideoRunResponse.Failed(
                MotionVideoFailureKind.IO_ERROR,
                "the output folder could not be written (${e::class.simpleName})",
                MotionVideoCodes.OUTPUT,
            )
    }
}

// The tool checked both before; a run takes long, so they are checked again.
private fun checkTarget(out: Path) {
    val parent = out.parent
    if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS) || parent.toRealPath() != parent) {
        throw MotionVideoException(
            MotionVideoCodes.OUTPUT,
            "the parent folder of the output folder is not an existing folder without links",
        )
    }
    if (Files.exists(out, LinkOption.NOFOLLOW_LINKS)) {
        throw MotionVideoException(MotionVideoCodes.OUTPUT, "the output folder already exists; it is never replaced")
    }
}

/** The command line of the worker. It never holds ffmpeg or `--fps`. */
internal fun mcpMotionVideoWorkerArgs(
    request: MotionVideoRunRequest,
    pictures: Path,
): List<String> =
    buildList {
        add(request.scriptPath.toString())
        addAll(listOf("--out", pictures.toString()))
        addAll(listOf("--animation", request.animation.id))
        request.joint?.let { addAll(listOf("--joint", it)) }
        request.axis?.let { addAll(listOf("--axis", it)) }
        addAll(listOf("--frames", request.frames.toString()))
        addAll(listOf("--width", request.width.toString()))
        addAll(listOf("--height", request.height.toString()))
    }

/** What the end of the worker is worth. */
internal sealed interface MotionVideoJudged {
    class Accepted(
        val shown: MotionVideoShown,
        val warnings: List<String>,
    ) : MotionVideoJudged

    class Refused(
        val response: MotionVideoRunResponse.Failed,
    ) : MotionVideoJudged
}

private fun refused(
    kind: MotionVideoFailureKind,
    message: String,
    code: String? = null,
): MotionVideoJudged = MotionVideoJudged.Refused(MotionVideoRunResponse.Failed(kind, message, code))

/** Fail closed: pictures need the exit code 0 and a status line `success` that matches the [request]. */
internal fun judgeMotionVideoWorker(
    outcome: WorkerOutcome,
    request: MotionVideoRunRequest,
): MotionVideoJudged =
    when (outcome) {
        is WorkerOutcome.TimedOut ->
            refused(MotionVideoFailureKind.TIMEOUT, "the pictures took longer than the limit and were stopped")
        is WorkerOutcome.OutputOverflow ->
            refused(MotionVideoFailureKind.LIMIT_EXCEEDED, "the script printed more than the limit and was stopped")
        is WorkerOutcome.StartFailed ->
            refused(MotionVideoFailureKind.WORKER_FAILED, "the picture worker could not be started")
        is WorkerOutcome.IncompleteOutput ->
            refused(MotionVideoFailureKind.WORKER_FAILED, "the picture worker did not end cleanly")
        is WorkerOutcome.Exited -> judgeExitedVideo(outcome, request)
    }

private fun judgeExitedVideo(
    outcome: WorkerOutcome.Exited,
    request: MotionVideoRunRequest,
): MotionVideoJudged {
    val line = lastJsonLine(outcome.stdout)
    if (line == null || line.text("command") != MOTION_VIDEO_STATUS_COMMAND) {
        return refused(
            MotionVideoFailureKind.WORKER_FAILED,
            "the picture worker ended without a result (exit code ${outcome.exitCode})",
        )
    }
    val contradiction =
        refused(MotionVideoFailureKind.INVALID_RESULT, "the picture worker returned a contradictory result")
    val status = line.text("status")
    return when {
        status == "error" && outcome.exitCode == ERROR_EXIT -> videoWorkerError(line)
        status == "success" && outcome.exitCode == SUCCESS_EXIT -> {
            val shown = shownOf(line["shown"] as? JsonObject, request)
            val warnings = strings(line["warnings"], MAX_WARNINGS)
            if (shown == null || warnings == null || integer(line["frames"]) != request.frames) {
                contradiction
            } else {
                MotionVideoJudged.Accepted(shown, warnings)
            }
        }
        else -> contradiction
    }
}

private fun videoWorkerError(line: JsonObject): MotionVideoJudged {
    val code = line.text("code")
    val reason = MotionVideoReason.entries.firstOrNull { it.name.lowercase() == line.text("reason") }
    val kind = code?.let { videoKindOf(it, reason ?: MotionVideoReason.GENERAL) }
    return if (kind == null) {
        refused(MotionVideoFailureKind.WORKER_FAILED, line.text("message") ?: "the picture worker failed")
    } else {
        refused(kind, line.text("message") ?: "the pictures could not be made", code)
    }
}

/** `null` for a code this tool does not know. */
private fun videoKindOf(
    code: String,
    reason: MotionVideoReason,
): MotionVideoFailureKind? =
    when (code) {
        MotionVideoCodes.FRAMES ->
            when (reason) {
                MotionVideoReason.SCRIPT -> MotionVideoFailureKind.SCRIPT_FAILED
                MotionVideoReason.NO_GEOMETRY -> MotionVideoFailureKind.GEOMETRY_UNAVAILABLE
                MotionVideoReason.GENERAL -> MotionVideoFailureKind.VIDEO_ERROR
            }
        MotionVideoCodes.WITHHELD -> MotionVideoFailureKind.WITHHELD
        MotionVideoCodes.PROGRAM, MotionVideoCodes.FFMPEG_RUN -> MotionVideoFailureKind.FFMPEG_FAILED
        MotionVideoCodes.OUTPUT -> MotionVideoFailureKind.IO_ERROR
        else -> MotionVideoFailureKind.VIDEO_ERROR.takeIf { TRAVEL_CODE.matches(code) }
    }

private fun integer(element: JsonElement?): Int? =
    (element as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.content
        ?.takeIf { INTEGER.matches(it) }
        ?.toIntOrNull()

private fun finite(element: JsonElement?): Double? =
    (element as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.content
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() }

private fun strings(
    element: JsonElement?,
    max: Int,
): List<String>? {
    val array = element as? JsonArray ?: return null
    if (array.size > max) return null
    return array.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
}

private fun shownOf(
    shown: JsonObject?,
    request: MotionVideoRunRequest,
): MotionVideoShown? {
    if (shown == null || shown.text("kind") != request.animation.id) return null
    return when (request.animation.id) {
        "motion" -> travelOf(shown, request.joint)
        "explosion" -> explosionOf(shown)
        "turntable" -> MotionVideoShown.Turntable
        "section" -> sectionOf(shown, request.axis ?: "z")
        else -> null
    }
}

private fun travelOf(
    shown: JsonObject,
    requested: String?,
): MotionVideoShown? {
    val joint = shown.text("joint")?.takeIf { MotionRunRequest.isJointId(it) }
    val unit = shown.text("unit")?.takeIf { it in UNITS }
    val from = finite(shown["from"])
    val to = finite(shown["to"])
    val held = strings(shown["held"], MAX_HELD)?.takeIf { it.all(MotionRunRequest::isJointId) }
    if (joint == null || (requested != null && joint != requested)) return null
    if (unit == null || from == null || to == null || held == null) return null
    return MotionVideoShown.Travel(joint, unit, from, to, held)
}

private fun explosionOf(shown: JsonObject): MotionVideoShown? {
    val parts = integer(shown["parts"]) ?: return null
    val moving = integer(shown["moving"]) ?: return null
    return if (moving in 1..parts) MotionVideoShown.Explosion(parts, moving) else null
}

private fun sectionOf(
    shown: JsonObject,
    requested: String,
): MotionVideoShown? {
    val axis = shown.text("axis")?.takeIf { it == requested } ?: return null
    val from = finite(shown["from"]) ?: return null
    val to = finite(shown["to"]) ?: return null
    return MotionVideoShown.Section(axis, from, to)
}

/** The files of the worker are not what was asked for. */
internal class PictureRefused(
    val kind: MotionVideoFailureKind,
    message: String,
) : RuntimeException(message)

private fun pictureNames(frames: Int): Set<String> = (0 until frames).mapTo(HashSet()) { pictureName(it) }

/**
 * [folder] is a real folder that holds exactly the expected pictures: regular files without links, each a PNG of the
 * requested size, together at most [maxBytes]. Returns their size. Only the head of each file is read.
 */
internal fun checkPictures(
    folder: Path,
    request: MotionVideoRunRequest,
    maxBytes: Long,
): Long {
    fun invalid(problem: String): Nothing = throw PictureRefused(MotionVideoFailureKind.INVALID_RESULT, problem)

    if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || folder.toRealPath() != folder) {
        invalid("the picture worker left no folder of its own")
    }
    val names = pictureNames(request.frames)
    try {
        requireExactly(folder, names)
    } catch (_: MotionVideoException) {
        invalid("the picture worker did not leave exactly the expected pictures")
    }
    var total = 0L
    for (name in names) {
        val file = folder.resolve(name)
        total += Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).size()
        if (total > maxBytes) {
            throw PictureRefused(MotionVideoFailureKind.LIMIT_EXCEEDED, "the pictures are larger than $maxBytes bytes")
        }
    }
    for (name in names) {
        if (!isPictureOf(folder.resolve(name), request.width, request.height)) {
            invalid("a picture is not a PNG of the requested size")
        }
    }
    return total
}

private fun isPictureOf(
    file: Path,
    width: Int,
    height: Int,
): Boolean {
    val head = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(PNG_HEAD_BYTES) }
    if (head.size != PNG_HEAD_BYTES || !head.copyOf(PNG_SIGNATURE.size).contentEquals(PNG_SIGNATURE)) return false
    val chunk = ByteBuffer.wrap(head, PNG_SIGNATURE.size, PNG_HEAD_BYTES - PNG_SIGNATURE.size)
    return chunk.getInt() == IHDR_LENGTH &&
        chunk.getInt() == IHDR_TYPE &&
        chunk.getInt() == width &&
        chunk.getInt() == height
}

/**
 * The ffmpeg of `kstep mcp --ffmpeg` (ADR-0231), resolved to its real path once at the server start. Refused inside
 * [workDir], where an agent with file rights could replace it. The message holds no path.
 */
internal fun mcpFfmpegProgram(
    path: String,
    workDir: Path,
): Path {
    fun refused(problem: String): Nothing = throw MotionVideoException(MotionVideoCodes.PROGRAM, "--ffmpeg $problem")

    // The text of externalProgram starts with the quoted path; only the problem behind it is kept.
    val real = externalProgram(path, "ffmpeg") { refused(it.substringAfterLast("' ")) }
    val inside =
        try {
            val root = workDir.toRealPath()
            generateSequence(real) { it.parent }.any { Files.isSameFile(it, root) }
        } catch (_: IOException) {
            refused("could not be compared with the working folder")
        }
    if (inside) refused("lies inside the working folder; choose a program outside of it")
    return real
}
