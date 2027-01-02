package dev.kstep.cli

import dev.kstep.preview.MotionPicturesOutcome
import dev.kstep.preview.ShownAnimation
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.PrintStream
import java.nio.file.Path
import kotlin.system.exitProcess

private const val MAX_MESSAGE_CHARS = 2_000
private const val MAX_WARNINGS = 20
private const val MAX_WARNING_CHARS = 300

/** The `command` of the worker's status line. */
internal const val MOTION_VIDEO_STATUS_COMMAND: String = "motion_video"

/**
 * Entry point of the subprocess behind the MCP tool `motion_video` (ADR-0231). Not a user command: only
 * [McpMotionVideoRunner] starts it. It runs the same [runMotionVideoGuarded] as `kstep motion-video` without ffmpeg,
 * so it only writes PNG files, and prints one short status line instead of the text output.
 */
object McpMotionVideoWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.McpMotionVideoWorker"

    /** Wall clock of the pictures of one run; the parent kills the worker after it. */
    const val PICTURES_TIMEOUT_MILLIS: Long = 600_000L

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val command = parse(args.toList())
        if (command == null) {
            errLine("kstep mcp motion video worker: invalid arguments")
            exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        }
        ImportWatchdog(PICTURES_TIMEOUT_MILLIS + ImportWorkerLaunch.ORPHAN_GRACE_MILLIS) {
            Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE)
        }.start()
        // Taken before the script runs: a script may replace System.out.
        val out = System.out
        exitProcess(runMotionVideoGuarded(command, WorkerMotionVideoOutput(out)))
    }

    /**
     * The arguments of `kstep motion-video` without `--ffmpeg`, with all its bounds; `null` for everything else. So the
     * worker can never start a program.
     */
    internal fun parse(args: List<String>): CliCommand.MotionVideo? {
        val command = resolveMotionVideoCommand(args) as? CliCommand.MotionVideo ?: return null
        return command.takeIf { it.ffmpegPath == null }
    }
}

/** One ASCII-escaped JSON line on [out], after a line break so that what a script printed before cannot join it. */
internal class WorkerMotionVideoOutput(
    private val out: PrintStream,
) : MotionVideoOutput {
    override fun failed(
        code: String,
        problem: String,
        reason: MotionVideoReason,
    ) = writeError(code, reason, problem)

    override fun aborted() =
        writeError(null, MotionVideoReason.GENERAL, "the process was ended before the pictures were finished")

    override fun written(
        command: CliCommand.MotionVideo,
        target: Path,
        done: MotionPicturesOutcome.Done,
    ) = writeStatus(
        out,
        buildJsonObject {
            put("command", MOTION_VIDEO_STATUS_COMMAND)
            put("status", "success")
            put("frames", done.frames)
            put("shown", shownJson(done.shown))
            put(
                "warnings",
                JsonArray(
                    done.warnings.take(MAX_WARNINGS).map {
                        val text = it.replace("kstep render:", "kstep motion-video:")
                        JsonPrimitive(withoutPaths(text).take(MAX_WARNING_CHARS))
                    },
                ),
            )
        },
    )

    private fun writeError(
        code: String?,
        reason: MotionVideoReason,
        message: String,
    ) = writeStatus(
        out,
        buildJsonObject {
            put("command", MOTION_VIDEO_STATUS_COMMAND)
            put("status", "error")
            put("code", code)
            put("reason", reason.name.lowercase())
            put("message", message.take(MAX_MESSAGE_CHARS))
        },
    )

    private fun shownJson(shown: ShownAnimation): JsonObject =
        buildJsonObject {
            when (shown) {
                is ShownAnimation.Travel -> {
                    put("kind", "motion")
                    put("joint", shown.joint)
                    put("unit", shown.unit)
                    put("from", shown.from)
                    put("to", shown.to)
                    put("held", JsonArray(shown.held.map { JsonPrimitive(it) }))
                }
                is ShownAnimation.Explosion -> {
                    put("kind", "explosion")
                    put("parts", shown.parts)
                    put("moving", shown.moving)
                }
                ShownAnimation.Turntable -> put("kind", "turntable")
                is ShownAnimation.Section -> {
                    put("kind", "section")
                    put("axis", shown.axis.id)
                    put("from", shown.from)
                    put("to", shown.to)
                }
            }
        }
}
