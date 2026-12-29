package dev.kstep.cli

import dev.kstep.mcp.MotionVideoAnimation
import dev.kstep.mcp.MotionVideoRunRequest
import dev.kstep.preview.MotionPicturesOutcome
import dev.kstep.preview.SectionAxis
import dev.kstep.preview.ShownAnimation
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path

/** The argument check and the status line of [McpMotionVideoWorker], and the ffmpeg of the server start (ADR-0231). */
class McpMotionVideoWorkerTest :
    StringSpec({
        val dir = Files.createTempDirectory("kstep-mcp-motion-video-worker").toRealPath()
        val posix = "posix" in dir.fileSystem.supportedFileAttributeViews()

        afterSpec { dir.toFile().deleteRecursively() }

        fun args(
            animation: MotionVideoAnimation,
            joint: String? = null,
            axis: String? = null,
        ) = mcpMotionVideoWorkerArgs(
            MotionVideoRunRequest(Path.of("/w/m.kstep.kts"), Path.of("/w/out"), animation, joint, axis, 3, 64, 48, 30),
            Path.of("/w/staging/pictures"),
        )

        "the arguments of the parent are accepted" {
            val motion = McpMotionVideoWorker.parse(args(MotionVideoAnimation.MOTION, joint = "slide"))!!
            motion.joint shouldBe "slide"
            motion.ffmpegPath shouldBe null
            motion.outPath shouldBe Path.of("/w/staging/pictures").toString()
            motion.frames shouldBe 3
            McpMotionVideoWorker.parse(args(MotionVideoAnimation.SECTION, axis = "x"))!!.sectionAxis shouldBe
                SectionAxis.X
            for (animation in MotionVideoAnimation.entries) {
                McpMotionVideoWorker.parse(args(animation))!!.animation.id shouldBe animation.id
            }
        }

        "ffmpeg, fps and everything beyond the bounds are refused" {
            val good = args(MotionVideoAnimation.MOTION)
            McpMotionVideoWorker.parse(good + listOf("--ffmpeg", "/usr/bin/ffmpeg")) shouldBe null
            McpMotionVideoWorker.parse(good + listOf("--fps", "30")) shouldBe null
            McpMotionVideoWorker.parse(good + "--help") shouldBe null
            McpMotionVideoWorker.parse(emptyList()) shouldBe null
            for ((option, value) in listOf(
                "--frames" to "1",
                "--frames" to "601",
                "--width" to "15",
                "--height" to "4097",
                "--animation" to "fly",
            )) {
                val changed = good.toMutableList()
                changed[changed.indexOf(option) + 1] = value
                McpMotionVideoWorker.parse(changed) shouldBe null
            }
        }

        fun written(block: WorkerMotionVideoOutput.() -> Unit): String {
            val bytes = ByteArrayOutputStream()
            val out = PrintStream(bytes, true, Charsets.UTF_8)
            out.print("noise of the script")
            WorkerMotionVideoOutput(out).block()
            return bytes.toString(Charsets.UTF_8)
        }

        "success, failure and abort are one status line of their own" {
            val command = McpMotionVideoWorker.parse(args(MotionVideoAnimation.MOTION))!!
            val done =
                MotionPicturesOutcome.Done(
                    ShownAnimation.Travel("slide", "mm", 0.0, 250.0, listOf("turn")),
                    3,
                    listOf("kstep render: not drawn: /Users/someone/secret/a.step"),
                )
            val success = written { written(command, Path.of("/w/staging/pictures"), done) }
            val line = lastJsonLine(success.toByteArray())!!
            line.text("command") shouldBe "motion_video"
            line.text("status") shouldBe "success"
            (line["frames"] as JsonPrimitive).content shouldBe "3"
            success shouldContain "kstep motion-video: not drawn: <path>"
            success shouldNotContain "secret"

            val failure = written { failed("KSTEP-F-001", "bad \u0007 text", MotionVideoReason.NO_GEOMETRY) }
            val failed = lastJsonLine(failure.toByteArray())!!
            failed.text("code") shouldBe "KSTEP-F-001"
            failed.text("reason") shouldBe "no_geometry"
            failed.text("status") shouldBe "error"
            failure shouldNotContain "\u0007"

            val aborted = lastJsonLine(written { aborted() }.toByteArray())!!
            aborted.text("status") shouldBe "error"
            aborted.text("code") shouldBe null
        }

        fun refusedProgram(
            path: Path,
            workDir: Path,
        ): String {
            val failure = shouldThrow<MotionVideoException> { mcpFfmpegProgram(path.toString(), workDir) }
            failure.code shouldBe MotionVideoCodes.PROGRAM
            val message = failure.message!!
            message shouldContain "--ffmpeg"
            message shouldNotContain dir.toString()
            return message
        }

        fun program(
            folder: Path,
            name: String,
        ): Path = Files.writeString(folder.resolve(name), "x").also { it.toFile().setExecutable(true) }

        "the ffmpeg of the server start must be a program outside the working folder" {
            val work = Files.createDirectory(dir.resolve("work"))
            val outside = Files.createDirectory(dir.resolve("bin"))
            val good = program(outside, "ffmpeg")
            mcpFfmpegProgram(good.toString(), work) shouldBe good.toRealPath()
            refusedProgram(outside.resolve("missing"), work)
            refusedProgram(outside, work)
            refusedProgram(program(outside, "ffmpeg.cmd"), work) shouldContain "batch file"
            val inside = program(work, "ffmpeg")
            refusedProgram(inside, work) shouldContain "inside the working folder"
            refusedProgram(program(Files.createDirectory(work.resolve("sub")), "f"), work)
            if (posix) {
                val plain = Files.writeString(outside.resolve("plain"), "x")
                refusedProgram(plain, work) shouldContain "not executable"
                val link = Files.createSymbolicLink(outside.resolve("link"), inside)
                refusedProgram(link, work) shouldContain "inside the working folder"
                val linkedWork = Files.createSymbolicLink(dir.resolve("linked-work"), work)
                refusedProgram(inside, linkedWork) shouldContain "inside the working folder"
            }
        }
    })
