package dev.kstep.cli

import dev.kstep.mcp.MotionVideoAnimation
import dev.kstep.mcp.MotionVideoFailureKind
import dev.kstep.mcp.MotionVideoRunRequest
import dev.kstep.mcp.MotionVideoRunResponse
import dev.kstep.mcp.MotionVideoShown
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

private const val TRAVEL = """{"kind":"motion","joint":"slide","unit":"mm","from":0.0,"to":250.0,"held":["turn"]}"""

private fun success(
    shown: String = TRAVEL,
    frames: String = "3",
    warnings: String = """["one shape is not drawn"]""",
) = """{"command":"motion_video","status":"success","frames":$frames,"shown":$shown,"warnings":$warnings}"""

private fun errorLine(
    code: String?,
    reason: String = "general",
    message: String = "m",
): String {
    val coded = code?.let { "\"$it\"" } ?: "null"
    return """{"command":"motion_video","status":"error","code":$coded,"reason":"$reason","message":"$message"}"""
}

/** The parent side of the MCP tool `motion_video` (ADR-0231), with stand-ins for the worker and for ffmpeg. */
class McpMotionVideoRunnerTest :
    StringSpec({
        val limit = 180.seconds
        val dir = Files.createTempDirectory("kstep-mcp-motion-video").toRealPath()
        val script = Files.writeString(dir.resolve("m.kstep.kts"), "// invented\n")
        val posix = "posix" in dir.fileSystem.supportedFileAttributeViews()

        afterSpec { dir.toFile().deleteRecursively() }

        var number = 0

        fun parent(): Path = Files.createDirectories(dir.resolve("p${number++}"))

        fun ffmpegFile(): Path =
            Files
                .writeString(dir.resolve("ffmpeg${number++}"), "not run\n")
                .also { it.toFile().setExecutable(true) }

        fun request(
            out: Path,
            animation: MotionVideoAnimation = MotionVideoAnimation.MOTION,
            joint: String? = null,
            axis: String? = null,
        ) = MotionVideoRunRequest(script, out, animation, joint, axis, 3, 64, 48, 30)

        fun names(folder: Path): List<String> =
            Files.list(folder).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }

        val java =
            listOf(
                ImportWorkerLaunch.javaExecutable(),
                "-XX:TieredStopAtLevel=1",
                "-Xmx64m",
                "-cp",
                System.getProperty("java.class.path"),
            )

        fun ffmpeg(
            mode: String,
            record: String = "-",
            timeoutMillis: Long = 90_000L,
            maxLogBytes: Int = 1 shl 20,
            maxFileBytes: Long = 1L shl 30,
        ) = FfmpegRunner(timeoutMillis, maxLogBytes, maxFileBytes) {
            java + listOf(FakeFfmpeg::class.java.name, mode, record)
        }

        class Setup(
            val mode: String = "ok",
            val status: String? = success(),
            val exit: Int = 0,
            val extra: Path? = null,
            val program: Path? = null,
            val encoder: FfmpegRunner = ffmpeg("ok"),
            val timeoutMillis: Long = 90_000L,
            val maxPictureBytes: Long = 1L shl 20,
            val commands: MutableList<List<String>> = mutableListOf(),
        ) {
            val runner =
                McpMotionVideoRunner(
                    program,
                    encoder,
                    timeoutMillis,
                    maxPictureBytes,
                    { timeout, stdout, onStarted ->
                        ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout, onStarted = onStarted)
                    },
                    { args, _, _ ->
                        val line = status?.let { Base64.getEncoder().encodeToString(it.toByteArray()) } ?: "-"
                        val built =
                            java +
                                listOf(
                                    FakeVideoWorker::class.java.name,
                                    mode,
                                    "$exit",
                                    line,
                                    extra?.toString() ?: "-",
                                ) +
                                args
                        commands += built
                        built
                    },
                )
        }

        /** No target folder and no staging folder, no absolute path in the message. */
        suspend fun refused(
            setup: Setup,
            kind: MotionVideoFailureKind,
            make: (Path) -> MotionVideoRunRequest = { request(it) },
        ): MotionVideoRunResponse.Failed {
            val folder = parent()
            val response = setup.runner.export(make(folder.resolve("out")))
            val failed = response.shouldBeInstanceOf<MotionVideoRunResponse.Failed>()
            withClue(failed.message) {
                failed.kind shouldBe kind
                failed.message shouldNotContain dir.toString()
                names(folder) shouldBe emptyList()
            }
            return failed
        }

        "without ffmpeg the folder holds exactly the pictures".config(timeout = limit) {
            val out = parent().resolve("frames")
            val setup = Setup()
            val response = setup.runner.export(request(out)).shouldBeInstanceOf<MotionVideoRunResponse.Written>()
            setup.runner.makesVideo shouldBe false
            names(out) shouldBe listOf("frame-0001.png", "frame-0002.png", "frame-0003.png")
            names(out.parent) shouldBe listOf("frames")
            response.videoBytes shouldBe null
            response.pictureBytes shouldBe 3L * 40
            response.warnings shouldBe listOf("one shape is not drawn")
            val travel = response.shown.shouldBeInstanceOf<MotionVideoShown.Travel>()
            travel.joint shouldBe "slide"
            travel.held shouldBe listOf("turn")
        }

        "with ffmpeg the video is added with the fixed arguments; the worker never sees ffmpeg"
            .config(timeout = limit) {
                val out = parent().resolve("video")
                val program = ffmpegFile()
                val record = dir.resolve("record${number++}.txt")
                val setup = Setup(program = program, encoder = ffmpeg("record", record.toString()))
                val response = setup.runner.export(request(out)).shouldBeInstanceOf<MotionVideoRunResponse.Written>()
                setup.runner.makesVideo shouldBe true
                names(out) shouldBe listOf("frame-0001.png", "frame-0002.png", "frame-0003.png", "motion.mp4")
                response.videoBytes shouldBe FakeFfmpeg.MP4.size.toLong()
                Files.readAllLines(record).drop(5) shouldBe ffmpegArguments(30, 3)
                val command = setup.commands.single()
                command shouldNotContain program.toString()
                command shouldNotContain "--ffmpeg"
                command shouldNotContain "--fps"
                command.joinToString(" ") shouldNotContain program.fileName.toString()
            }

        "every animation is accepted with its own shown block".config(timeout = limit) {
            val cases =
                listOf(
                    MotionVideoAnimation.EXPLOSION to """{"kind":"explosion","parts":3,"moving":2}""",
                    MotionVideoAnimation.TURNTABLE to """{"kind":"turntable"}""",
                    MotionVideoAnimation.SECTION to """{"kind":"section","axis":"z","from":9.0,"to":-9.0}""",
                )
            for ((animation, shown) in cases) {
                val out = parent().resolve("o")
                Setup(status = success(shown))
                    .runner
                    .export(request(out, animation))
                    .shouldBeInstanceOf<MotionVideoRunResponse.Written>()
            }
        }

        "files that are not exactly the pictures leave nothing".config(timeout = limit) {
            val modes = mutableListOf("nothing", "missing", "extra", "folder", "not-png", "short", "wrong-size")
            if (posix) modes += "link"
            for (mode in modes) {
                withClue(mode) { refused(Setup(mode = mode), MotionVideoFailureKind.INVALID_RESULT) }
            }
            if (posix) {
                val elsewhere = dir.resolve("elsewhere${number++}")
                refused(Setup(mode = "linked-folder", extra = elsewhere), MotionVideoFailureKind.INVALID_RESULT)
                // the link is removed, what it points to is not
                names(elsewhere).size shouldBe 3
            }
            refused(Setup(maxPictureBytes = 100), MotionVideoFailureKind.LIMIT_EXCEEDED)
        }

        "a status that contradicts the request, the exit code or itself is refused".config(timeout = limit) {
            val bad =
                listOf(
                    success(frames = "4"),
                    success(frames = "\"3\""),
                    success("""{"kind":"turntable"}"""),
                    success(TRAVEL.replace("slide", "not a joint")),
                    success(TRAVEL.replace("\"mm\"", "\"inch\"")),
                    success(TRAVEL.replace("0.0", "NaN")),
                    success(TRAVEL.replace("250.0", "\"250\"")),
                    success(TRAVEL.replace("\"turn\"", "1")),
                    success(warnings = "7"),
                )
            for (status in bad) {
                withClue(status) { refused(Setup(status = status), MotionVideoFailureKind.INVALID_RESULT) }
            }
            refused(Setup(), MotionVideoFailureKind.INVALID_RESULT) { request(it, joint = "other") }
            refused(Setup(exit = 1), MotionVideoFailureKind.INVALID_RESULT)
            refused(Setup(status = errorLine("KSTEP-F-001")), MotionVideoFailureKind.INVALID_RESULT)
            refused(
                Setup(status = success("""{"kind":"explosion","parts":1,"moving":2}""")),
                MotionVideoFailureKind.INVALID_RESULT,
            ) { request(it, MotionVideoAnimation.EXPLOSION) }
            refused(
                Setup(status = success("""{"kind":"section","axis":"x","from":1,"to":0}""")),
                MotionVideoFailureKind.INVALID_RESULT,
            ) { request(it, MotionVideoAnimation.SECTION, axis = "y") }
        }

        "no status line and a flood of output are refused".config(timeout = limit) {
            refused(Setup(mode = "nothing", status = null), MotionVideoFailureKind.WORKER_FAILED)
            refused(Setup(status = """{"command":"other"}"""), MotionVideoFailureKind.WORKER_FAILED)
            refused(Setup(mode = "flood"), MotionVideoFailureKind.LIMIT_EXCEEDED)
        }

        "every code of the worker has its error kind".config(timeout = limit) {
            val cases =
                listOf(
                    Triple("KSTEP-F-001", "script", MotionVideoFailureKind.SCRIPT_FAILED),
                    Triple("KSTEP-F-001", "no_geometry", MotionVideoFailureKind.GEOMETRY_UNAVAILABLE),
                    Triple("KSTEP-F-001", "general", MotionVideoFailureKind.VIDEO_ERROR),
                    Triple("KSTEP-F-002", "general", MotionVideoFailureKind.WITHHELD),
                    Triple("KSTEP-F-003", "general", MotionVideoFailureKind.FFMPEG_FAILED),
                    Triple("KSTEP-F-004", "general", MotionVideoFailureKind.FFMPEG_FAILED),
                    Triple("KSTEP-F-005", "general", MotionVideoFailureKind.IO_ERROR),
                    Triple("KSTEP-T-002", "general", MotionVideoFailureKind.VIDEO_ERROR),
                    Triple("KSTEP-K-006", "general", MotionVideoFailureKind.VIDEO_ERROR),
                )
            for ((code, reason, kind) in cases) {
                val failed = refused(Setup(mode = "nothing", status = errorLine(code, reason), exit = 1), kind)
                failed.code shouldBe code
            }
            val none = Setup(mode = "nothing", status = errorLine(null), exit = 1)
            refused(none, MotionVideoFailureKind.WORKER_FAILED).code shouldBe null
        }

        "ffmpeg that fails or leaves no proper video leaves nothing".config(timeout = limit) {
            val program = ffmpegFile()
            val runners =
                listOf(
                    ffmpeg("fail-partial"),
                    ffmpeg("silent-zero"),
                    ffmpeg("empty"),
                    ffmpeg("not-mp4"),
                    ffmpeg("extra"),
                    ffmpeg("sleep", timeoutMillis = 3_000),
                    ffmpeg("flood", maxLogBytes = 4096),
                    ffmpeg("huge-file", maxFileBytes = 1000),
                    FfmpegRunner { listOf(dir.resolve("no-such-program").toString()) },
                )
            for (encoder in runners) {
                val failed =
                    refused(Setup(program = program, encoder = encoder), MotionVideoFailureKind.FFMPEG_FAILED)
                failed.message shouldNotContain program.toString()
                failed.message shouldNotContain "/nowhere"
            }
        }

        "a program that was removed or redirected after the start is refused".config(timeout = limit) {
            val removed = ffmpegFile()
            Files.delete(removed)
            refused(Setup(program = removed), MotionVideoFailureKind.FFMPEG_FAILED)
                .message shouldContain "restart the server"
            if (posix) {
                val replaced = ffmpegFile()
                val other = ffmpegFile()
                Files.delete(replaced)
                Files.createSymbolicLink(replaced, other)
                val setup = Setup(program = replaced)
                refused(setup, MotionVideoFailureKind.FFMPEG_FAILED).message shouldNotContain other.toString()
                setup.commands shouldBe emptyList()
            }
        }

        "a target that appears during the run stays untouched".config(timeout = limit) {
            val folder = parent()
            val out = folder.resolve("out")
            val response = Setup(mode = "target-appears", extra = out).runner.export(request(out))
            response.shouldBeInstanceOf<MotionVideoRunResponse.Failed>().kind shouldBe MotionVideoFailureKind.IO_ERROR
            names(folder) shouldBe listOf("out")
            names(out) shouldBe listOf("keep")
        }

        "a parent replaced by a link during the run is refused".config(enabled = posix, timeout = limit) {
            val folder = parent()
            val moved = dir.resolve("moved${number++}")
            val response = Setup(mode = "relink-parent", extra = moved).runner.export(request(folder.resolve("out")))
            response.shouldBeInstanceOf<MotionVideoRunResponse.Failed>()
            Files.exists(moved.resolve("out")) shouldBe false
            names(moved) shouldBe emptyList()
        }

        "an existing target and a missing parent start no process" {
            val folder = parent()
            val taken = Files.createDirectory(folder.resolve("taken"))
            val setup = Setup()
            for (out in listOf(taken, folder.resolve("no").resolve("out"))) {
                setup.runner
                    .export(request(out))
                    .shouldBeInstanceOf<MotionVideoRunResponse.Failed>()
                    .kind shouldBe MotionVideoFailureKind.IO_ERROR
            }
            setup.commands shouldBe emptyList()
            names(folder) shouldBe listOf("taken")
        }

        suspend fun awaitPid(file: Path): Long {
            val deadline = System.nanoTime() + 90_000_000_000L
            while (System.nanoTime() < deadline) {
                val text = if (Files.exists(file)) Files.readString(file) else ""
                if (text.isNotEmpty()) return text.toLong()
                delay(50)
            }
            error("the stand-in never started")
        }

        fun alive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

        "a run over the limit is a timeout: the worker is gone and nothing stays".config(timeout = limit) {
            val pidFile = dir.resolve("pid${number++}")
            refused(
                Setup(mode = "sleep", extra = pidFile, timeoutMillis = 20_000),
                MotionVideoFailureKind.TIMEOUT,
            )
            alive(Files.readString(pidFile).toLong()) shouldBe false
        }

        "a cancel while the pictures are made ends the worker and leaves nothing".config(timeout = limit) {
            val folder = parent()
            val pidFile = dir.resolve("pid${number++}")
            val setup = Setup(mode = "sleep", extra = pidFile)
            coroutineScope {
                val call = async(Dispatchers.Default) { setup.runner.export(request(folder.resolve("out"))) }
                val pid = awaitPid(pidFile)
                call.cancelAndJoin()
                call.isCancelled shouldBe true
                alive(pid) shouldBe false
            }
            names(folder) shouldBe emptyList()
        }

        "a cancel while ffmpeg runs ends it and leaves nothing".config(timeout = limit) {
            val folder = parent()
            val pidFile = dir.resolve("pid${number++}")
            val setup = Setup(program = ffmpegFile(), encoder = ffmpeg("sleep-pid", pidFile.toString()))
            coroutineScope {
                val call = async(Dispatchers.Default) { setup.runner.export(request(folder.resolve("out"))) }
                val pid = awaitPid(pidFile)
                call.cancelAndJoin()
                alive(pid) shouldBe false
            }
            names(folder) shouldBe emptyList()
        }
    })
