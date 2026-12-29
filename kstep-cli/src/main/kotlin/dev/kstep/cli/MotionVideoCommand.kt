package dev.kstep.cli

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.preview.MotionPictureSink
import dev.kstep.preview.MotionPicturesOutcome
import dev.kstep.preview.MotionPicturesRequest
import dev.kstep.preview.PictureAnimation
import dev.kstep.preview.PreviewDefaults
import dev.kstep.preview.PreviewEncodingException
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.SectionAxis
import dev.kstep.preview.ShownAnimation
import dev.kstep.render.RenderLimits
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.TimeUnit

// `kstep motion-video <script.kstep.kts> --out <new folder>` (ADR-0228, ADR-0229, ADR-0230, experimental): the
// pictures of one joint's travel, of an explosion, of a turntable or of a moving section plane as PNG files, and with
// `--ffmpeg` an MP4 made from them. It checks no collisions and controls no device.

private const val COMMAND = "motion-video"
private const val OUT = "--out"
private const val FRAMES_OPTION = "--frames"
private const val WIDTH = "--width"
private const val HEIGHT = "--height"
private const val FFMPEG = "--ffmpeg"
private const val FPS = "--fps"
private const val ANIMATION = "--animation"
private const val AXIS = "--axis"

private const val DEFAULT_FRAMES = 150
private const val DEFAULT_FPS = 30
private const val MAX_FPS = 60

/** `width * height * frames` of one run. */
private const val MAX_SEQUENCE_PIXELS = 1_500_000_000L

private val NUMBER = Regex("""\d{1,5}""")

private const val VIDEO = "motion.mp4"
private const val WORK = "work"
private const val MAX_PICTURE_BYTES = 1L shl 30
private const val PICTURE_BUDGET_MINUTES = 30L
private const val FTYP_END = 8
private const val SHOWN_DIGITS = 10

/** The codes of `kstep motion-video` (ADR-0228). */
internal object MotionVideoCodes {
    const val FRAMES: String = "KSTEP-F-001"
    const val WITHHELD: String = "KSTEP-F-002"
    const val PROGRAM: String = "KSTEP-F-003"
    const val FFMPEG_RUN: String = "KSTEP-F-004"
    const val OUTPUT: String = "KSTEP-F-005"
}

internal class MotionVideoException(
    val code: String,
    message: String,
) : RuntimeException(message)

internal fun resolveMotionVideoCommand(rest: List<String>): CliCommand {
    var script: String? = null
    val values = LinkedHashMap<String, String>()
    var i = 0
    while (i < rest.size) {
        when (val arg = rest[i]) {
            OUT, ANIMATION, AXIS, JOINT, FRAMES_OPTION, WIDTH, HEIGHT, FFMPEG, FPS -> {
                if (arg in values) return givenTwice(COMMAND, arg)
                // The next argument is the value, also when it starts with '-'.
                values[arg] = rest.getOrNull(i + 1) ?: return missingValue(COMMAND, arg)
                i += 2
            }
            else -> {
                if (arg.startsWith("-")) return unknownOption(COMMAND, arg)
                if (script != null) return unexpectedArgument(COMMAND, arg)
                script = arg
                i += 1
            }
        }
    }
    val scriptPath = script ?: return missingArg(COMMAND, "<script.kstep.kts>")
    val out = values[OUT] ?: return missingArg(COMMAND, "$OUT <new folder>")
    return motionVideoOf(scriptPath, out, values)
}

private fun motionVideoOf(
    scriptPath: String,
    out: String,
    values: Map<String, String>,
): CliCommand {
    val animationText = values[ANIMATION]
    val animation =
        if (animationText == null) {
            PictureAnimation.MOTION
        } else {
            PictureAnimation.entries.firstOrNull { it.id == animationText }
                ?: return invalidValue(COMMAND, ANIMATION, animationText)
        }
    val axisText = values[AXIS]
    val axis =
        if (axisText == null) {
            SectionAxis.Z
        } else {
            SectionAxis.entries.firstOrNull { it.id == axisText } ?: return invalidValue(COMMAND, AXIS, axisText)
        }
    if (axisText != null && animation != PictureAnimation.SECTION) {
        return needs(COMMAND, AXIS, "$ANIMATION ${PictureAnimation.SECTION.id}")
    }
    val joint = values[JOINT]
    if (joint != null && !isJointId(joint)) return invalidValue(COMMAND, JOINT, joint)
    if (joint != null && animation != PictureAnimation.MOTION) {
        return needs(COMMAND, JOINT, "$ANIMATION ${PictureAnimation.MOTION.id}")
    }
    val ffmpeg = values[FFMPEG]
    for ((option, path) in listOf("<script.kstep.kts>" to scriptPath, OUT to out, FFMPEG to ffmpeg)) {
        if (path != null && !isUsablePath(path)) return invalidValue(COMMAND, option, path)
    }
    val frameRange = PreviewRenderer.MIN_MOTION_PICTURES..PreviewRenderer.MAX_MOTION_PICTURES
    val sizeRange = RenderLimits.MIN_DIMENSION_PX..RenderLimits.MAX_DIMENSION_PX

    fun number(
        option: String,
        default: Int,
        range: IntRange,
    ): Int? {
        val text = values[option] ?: return default
        return if (NUMBER.matches(text)) text.toInt().takeIf { it in range } else null
    }

    fun refused(option: String) = invalidValue(COMMAND, option, values.getValue(option))

    val frames = number(FRAMES_OPTION, DEFAULT_FRAMES, frameRange) ?: return refused(FRAMES_OPTION)
    val width = number(WIDTH, PreviewDefaults.WIDTH_PX, sizeRange) ?: return refused(WIDTH)
    val height = number(HEIGHT, PreviewDefaults.HEIGHT_PX, sizeRange) ?: return refused(HEIGHT)
    val fps = number(FPS, DEFAULT_FPS, 1..MAX_FPS) ?: return refused(FPS)
    if (ffmpeg == null && FPS in values) return needs(COMMAND, FPS, FFMPEG)
    // yuv420p needs even sides.
    if (ffmpeg != null && (width % 2 != 0 || height % 2 != 0)) {
        return usageError(COMMAND, "$WIDTH and $HEIGHT must be even with $FFMPEG, got ${width}x$height")
    }
    val pixels = width.toLong() * height
    if (pixels > RenderLimits.MAX_TOTAL_PIXELS) {
        return usageError(COMMAND, "$WIDTH * $HEIGHT must not exceed ${RenderLimits.MAX_TOTAL_PIXELS} pixels")
    }
    if (pixels * frames > MAX_SEQUENCE_PIXELS) {
        return usageError(COMMAND, "$WIDTH * $HEIGHT * $FRAMES_OPTION must not exceed $MAX_SEQUENCE_PIXELS")
    }
    return CliCommand.MotionVideo(scriptPath, out, joint, frames, width, height, ffmpeg, fps, animation, axis)
}

private fun isUsablePath(text: String): Boolean =
    try {
        Path.of(text)
        text.isNotEmpty()
    } catch (_: InvalidPathException) {
        false
    }

/**
 * The fixed command line of the video (ADR-0228). Only fixed, relative names: a `%` or a leading `-` in a path of the
 * user could be read as a pattern or an option. ffmpeg runs in an empty folder next to the pictures.
 */
internal fun ffmpegArguments(
    fps: Int,
    frames: Int,
): List<String> =
    listOf(
        "-hide_banner",
        "-nostdin",
        "-loglevel",
        "error",
        "-xerror",
        "-n",
        "-f",
        "image2",
        "-framerate",
        fps.toString(),
        "-start_number",
        "1",
        "-i",
        "../frame-%04d.png",
        "-frames:v",
        frames.toString(),
        "-an",
        "-c:v",
        "libx264",
        "-pix_fmt",
        "yuv420p",
        "-movflags",
        "+faststart",
        "-f",
        "mp4",
        VIDEO,
    )

/** Runs the user's ffmpeg, bounded like the slicer. [command] is a test seam for a stand-in program. */
internal class FfmpegRunner(
    private val timeoutMillis: Long = 10 * 60_000L,
    private val maxLogBytes: Int = 1 shl 20,
    private val maxFileBytes: Long = 1L shl 30,
    private val command: (Path) -> List<String> = { listOf(it.toString()) },
) {
    fun run(
        program: Path,
        work: Path,
        arguments: List<String>,
        onStarted: (Process) -> Unit,
    ) {
        val runner =
            BoundedProgramRunner(
                "ffmpeg",
                arguments,
                timeoutMillis,
                maxLogBytes,
                maxFileBytes,
                command,
                // FFREPORT would make ffmpeg write a log file of its own.
                removedEnvironment = setOf("FFREPORT"),
            ) { throw MotionVideoException(MotionVideoCodes.FFMPEG_RUN, it) }
        runner.run(program, work, onStarted)
    }
}

/** One run of `motion-video`; [abort] is for the shutdown hook, which may run while [export] is busy. */
@Suppress("LongParameterList")
internal class MotionVideoExporter(
    private val pictures: (MotionPicturesRequest, MotionPictureSink) -> MotionPicturesOutcome =
        PreviewRenderer::renderMotionPictures,
    private val ffmpeg: FfmpegRunner = FfmpegRunner(),
    private val maxPictureBytes: Long = MAX_PICTURE_BYTES,
    private val pictureBudgetNanos: Long = TimeUnit.MINUTES.toNanos(PICTURE_BUDGET_MINUTES),
    private val clock: () -> Long = System::nanoTime,
) {
    private val lock = Any()

    @Volatile
    private var aborted = false

    @Volatile
    private var process: Process? = null

    @Volatile
    private var staging: Path? = null

    /** 0 with the folder written, 1 with no folder. */
    fun export(command: CliCommand.MotionVideo): Int =
        try {
            run(command)
        } catch (e: MotionVideoException) {
            failed(e.code, e.message.orEmpty())
        } catch (e: OutputFileException) {
            failed(MotionVideoCodes.OUTPUT, e.message.orEmpty())
        } catch (e: FileAlreadyExistsException) {
            failed(MotionVideoCodes.OUTPUT, "the output folder or one of its files already exists")
        } catch (e: IOException) {
            failed(MotionVideoCodes.OUTPUT, "the output folder could not be written (${e::class.simpleName})")
        } catch (e: PreviewEncodingException) {
            failed(MotionVideoCodes.FRAMES, "a picture could not be encoded")
        } catch (e: IllegalArgumentException) {
            failed(MotionVideoCodes.FRAMES, "the pictures could not be drawn")
        } finally {
            cleanUp()
        }

    /** Ends a running ffmpeg and removes the staging folder; safe to call at any time. */
    fun abort() {
        aborted = true
        process?.let { ImportWorkerSupervisor.kill(it) }
        cleanUp()
    }

    // Under the lock, so that no picture is written while the folder is being removed.
    private fun cleanUp() {
        synchronized(lock) { staging?.let { deleteTreeQuietly(it) } }
    }

    private fun failed(
        code: String,
        problem: String,
    ): Int {
        var text = problem
        staging?.let { text = text.replace(it.toString(), "<out>") }
        // T and K codes of the travel and the solver pass through unchanged.
        errLine(printableReport("kstep $COMMAND: $code: ${withoutPaths(text)}"))
        return 1
    }

    private fun run(command: CliCommand.MotionVideo): Int {
        val started = clock()
        // Everything cheap comes before the script, which may run for long.
        val script = File(command.scriptPath)
        if (!script.isFile) {
            throw MotionVideoException(
                MotionVideoCodes.FRAMES,
                "'${shown(command.scriptPath)}' is not a readable script file",
            )
        }
        val program =
            command.ffmpegPath?.let { path ->
                externalProgram(path, "ffmpeg") { throw MotionVideoException(MotionVideoCodes.PROGRAM, it) }
            }
        val target = OutputFile.target(command.outPath, "output folder")
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw MotionVideoException(
                MotionVideoCodes.OUTPUT,
                "the output folder already exists; it is never replaced",
            )
        }
        val parent = target.parent
        if (parent == null || !Files.isDirectory(parent)) {
            throw MotionVideoException(MotionVideoCodes.OUTPUT, "the parent folder of the output folder does not exist")
        }
        val folder = Files.createTempDirectory(parent, ".${target.fileName}.motion-video-")
        staging = folder

        // Also called by the drawing before every pose, so that the time budget covers passes that write nothing.
        fun checkRun() {
            if (aborted) throw MotionVideoException(MotionVideoCodes.OUTPUT, "the run was ended")
            if (clock() - started > pictureBudgetNanos) {
                throw MotionVideoException(MotionVideoCodes.OUTPUT, "the pictures took longer than the time budget")
            }
        }

        var written = 0
        var bytes = 0L
        val sink =
            MotionPictureSink { index, png ->
                checkRun()
                bytes += png.size
                if (bytes > maxPictureBytes) {
                    throw MotionVideoException(
                        MotionVideoCodes.OUTPUT,
                        "the pictures are larger than $maxPictureBytes bytes",
                    )
                }
                synchronized(lock) {
                    // again under the lock: abort() may have removed the folder meanwhile
                    if (aborted) throw MotionVideoException(MotionVideoCodes.OUTPUT, "the run was ended")
                    AtomicFileWriter.write(
                        folder.resolve(pictureName(index)),
                        png,
                        replaceExisting = false,
                        createParentDirectories = false,
                    )
                }
                written++
            }
        val request =
            MotionPicturesRequest(
                PreviewSource.ScriptFile(script),
                command.joint,
                command.frames,
                command.width,
                command.height,
                command.animation,
                command.sectionAxis,
                ::checkRun,
            )
        val done = doneOf(pictures(request, sink))
        if (done.frames != command.frames || written != command.frames) {
            throw MotionVideoException(MotionVideoCodes.OUTPUT, "not every picture was written")
        }
        val names = (0 until command.frames).mapTo(HashSet()) { pictureName(it) }
        requireExactly(folder, names)
        if (program != null) {
            video(program, folder, command)
            names += VIDEO
        }
        requireExactly(folder, names)
        // Never REPLACE_EXISTING: a folder that appeared meanwhile stays.
        Files.move(folder, target)
        staging = null
        report(command, target, done)
        return 0
    }

    private fun doneOf(outcome: MotionPicturesOutcome): MotionPicturesOutcome.Done =
        when (outcome) {
            is MotionPicturesOutcome.Done -> outcome
            is MotionPicturesOutcome.ScriptFailed ->
                throw MotionVideoException(MotionVideoCodes.FRAMES, scriptFailureText(outcome.outcome))
            MotionPicturesOutcome.Withheld ->
                throw MotionVideoException(
                    MotionVideoCodes.WITHHELD,
                    "the script read withheld values; no pictures are made with them",
                )
            is MotionPicturesOutcome.Refused ->
                throw MotionVideoException(outcome.code ?: MotionVideoCodes.FRAMES, outcome.message)
        }

    private fun scriptFailureText(outcome: KStepScriptOutcome): String {
        val noKernel =
            outcome is KStepScriptOutcome.RuntimeError &&
                (
                    outcome.exceptionClass == "dev.kstep.geometry.OcctUnavailableException" ||
                        outcome.code == KStepScriptOutcomeCodes.SKETCH_SOLVER_UNAVAILABLE
                )
        return if (noKernel) {
            "the native geometry kernel (OCCT or PlaneGCS) is not available, so there is nothing to draw"
        } else {
            bomScriptFailure(outcome).cliText
        }
    }

    private fun video(
        program: Path,
        folder: Path,
        command: CliCommand.MotionVideo,
    ) {
        val work = Files.createDirectory(folder.resolve(WORK))
        ffmpeg.run(program, work, ffmpegArguments(command.fps, command.frames)) {
            process = it
            if (aborted) ImportWorkerSupervisor.kill(it)
        }
        process = null
        val video = work.resolve(VIDEO)
        // The exit code alone proves nothing: ffmpeg can leave a playable part of a file behind.
        val alone = entries(work) == setOf(VIDEO)
        if (!alone || !Files.isRegularFile(video, LinkOption.NOFOLLOW_LINKS) || !isMp4(video)) {
            throw MotionVideoException(MotionVideoCodes.FFMPEG_RUN, "ffmpeg ended without a proper $VIDEO")
        }
        Files.move(video, folder.resolve(VIDEO))
        Files.delete(work)
    }

    /** A non-empty file that starts with an `ftyp` box. */
    private fun isMp4(file: Path): Boolean {
        val head = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(FTYP_END) }
        return head.size == FTYP_END && String(head, FTYP_END / 2, FTYP_END / 2, Charsets.US_ASCII) == "ftyp"
    }

    private fun entries(folder: Path): Set<String> =
        Files.list(folder).use { stream -> stream.map { it.fileName.toString() }.toList().toSet() }

    private fun requireExactly(
        folder: Path,
        names: Set<String>,
    ) {
        val regular = names.all { Files.isRegularFile(folder.resolve(it), LinkOption.NOFOLLOW_LINKS) }
        if (entries(folder) != names || !regular) {
            throw MotionVideoException(MotionVideoCodes.OUTPUT, "unexpected files appeared in the output folder")
        }
    }

    private fun report(
        command: CliCommand.MotionVideo,
        target: Path,
        done: MotionPicturesOutcome.Done,
    ) {
        for (warning in done.warnings) {
            val text = warning.replace("kstep render:", "kstep $COMMAND:")
            errLine(printableReport(withoutPaths(text)))
        }
        val name = printableReport(target.fileName.toString(), keepBreaks = false)
        val video = if (command.ffmpegPath == null) "" else " and $VIDEO at ${command.fps} fps"
        outLine("Motion pictures written: $name (${done.frames} pictures$video)")
        when (val shown = done.shown) {
            is ShownAnimation.Travel -> {
                outLine("Joint ${shown.joint}: ${number(shown.from)} to ${number(shown.to)} ${shown.unit}")
                if (shown.held.isNotEmpty()) outLine("Held at 0: ${shown.held.joinToString(", ")}")
                outLine("Collisions are not checked here; use 'kstep motion'.")
            }
            is ShownAnimation.Explosion ->
                outLine("Explosion: ${shown.moving} of ${shown.parts} parts move, from assembled to 100 %")
            ShownAnimation.Turntable -> outLine("Turntable: one turn around the model")
            is ShownAnimation.Section ->
                outLine(
                    "Section: plane across ${shown.axis.id.uppercase()} from ${number(shown.from)} to " +
                        "${number(shown.to)} mm; the model is not changed",
                )
        }
    }

    private fun number(value: Double): String =
        BigDecimal
            .valueOf(value)
            .round(MathContext(SHOWN_DIGITS))
            .stripTrailingZeros()
            .toPlainString()

    private fun pictureName(index: Int): String = "frame-" + (index + 1).toString().padStart(4, '0') + ".png"
}

/** [MotionVideoExporter.export], guarded against a script that ends the process and against Ctrl-C. */
internal fun runMotionVideoGuarded(command: CliCommand.MotionVideo): Int {
    val exporter = MotionVideoExporter()
    return guardAgainstScriptExit({
        // ffmpeg must end here: this hook halts and could overtake the supervisor's own hook.
        exporter.abort()
        errLine("kstep $COMMAND: the process was ended before it was finished; no output folder was written")
    }) { exporter.export(command) }
}
