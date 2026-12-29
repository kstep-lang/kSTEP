package dev.kstep.cli

import dev.kstep.preview.MotionPictureSink
import dev.kstep.preview.MotionPicturesOutcome
import dev.kstep.preview.MotionPicturesRequest
import dev.kstep.preview.PictureAnimation
import dev.kstep.preview.SectionAxis
import dev.kstep.preview.ShownAnimation
import dev.kstep.script.KStepScriptOutcome
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

private fun done(
    frames: Int,
    held: List<String> = emptyList(),
    warnings: List<String> = emptyList(),
    shown: ShownAnimation = ShownAnimation.Travel("slide", "mm", 0.0, 250.0, held),
) = MotionPicturesOutcome.Done(shown, frames, warnings)

private fun picture(index: Int) = "picture $index".toByteArray()

private typealias Pictures = (MotionPicturesRequest, MotionPictureSink) -> MotionPicturesOutcome

private fun drawing(then: MotionPicturesRequest.() -> MotionPicturesOutcome = { done(frames) }): Pictures =
    { request, sink ->
        repeat(request.frames) { sink.accept(it, picture(it)) }
        request.then()
    }

/** The folder, the ffmpeg run and the failures of `kstep motion-video` (ADR-0228), with stand-ins for both. */
class MotionVideoExportTest :
    StringSpec({
        val limit = 180.seconds
        val dir = Files.createTempDirectory("kstep-motion-video").toRealPath()
        val script = Files.writeString(dir.resolve("m.kstep.kts"), "// invented\n")
        val program =
            Files.writeString(dir.resolve("ffmpeg-program"), "not run\n").also { it.toFile().setExecutable(true) }

        afterSpec { dir.toFile().deleteRecursively() }

        var number = 0

        fun parent(name: String = "p"): Path = Files.createDirectories(dir.resolve("$name${number++}"))

        fun command(
            out: Path,
            video: Boolean = false,
            frames: Int = 3,
            ffmpeg: String? = if (video) program.toString() else null,
            animation: PictureAnimation = PictureAnimation.MOTION,
        ) = CliCommand.MotionVideo(script.toString(), out.toString(), null, frames, 64, 48, ffmpeg, 30, animation)

        fun names(folder: Path): List<String> =
            Files.list(folder).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }

        fun fake(
            mode: String,
            record: String = "-",
            timeoutMillis: Long = 90_000L,
            maxLogBytes: Int = 1 shl 20,
            maxFileBytes: Long = 1L shl 30,
        ) = FfmpegRunner(timeoutMillis, maxLogBytes, maxFileBytes) {
            listOf(
                ImportWorkerLaunch.javaExecutable(),
                "-XX:TieredStopAtLevel=1",
                "-Xmx64m",
                "-cp",
                System.getProperty("java.class.path"),
                FakeFfmpeg::class.java.name,
                mode,
                record,
            )
        }

        fun export(
            exporter: MotionVideoExporter,
            command: CliCommand.MotionVideo,
        ) = PrintJobTestSupport.captured { exporter.export(command) }

        /** Exit 1 with [code], no output folder, no staging folder and no absolute path. */
        fun refused(
            exporter: MotionVideoExporter,
            code: String,
            command: CliCommand.MotionVideo? = null,
            video: Boolean = false,
        ): String {
            val folder = parent()
            val used = command ?: command(folder.resolve("out"), video)
            val result = export(exporter, used)
            withClue(result.err) {
                result.exit shouldBe 1
                result.out shouldBe ""
                result.err shouldContain "kstep motion-video: $code: "
                result.err shouldNotContain dir.toString()
            }
            names(folder) shouldBe emptyList()
            return result.err
        }

        "without ffmpeg the folder holds exactly the numbered pictures".config(timeout = limit) {
            val out = parent().resolve("frames")
            var seen: MotionPicturesRequest? = null
            val pictures =
                drawing {
                    seen = this
                    done(frames, held = listOf("turn"), warnings = listOf("kstep render: one shape is not drawn"))
                }
            val result = export(MotionVideoExporter(pictures), command(out))
            withClue(result.err) { result.exit shouldBe 0 }
            names(out) shouldBe listOf("frame-0001.png", "frame-0002.png", "frame-0003.png")
            Files.readAllBytes(out.resolve("frame-0002.png")).toList() shouldBe picture(1).toList()
            names(out.parent) shouldBe listOf("frames")
            seen!!.frames shouldBe 3
            seen!!.width shouldBe 64
            seen!!.height shouldBe 48
            seen!!.joint shouldBe null
            result.out shouldContain "Motion pictures written: frames (3 pictures)"
            result.out shouldContain "Joint slide: 0 to 250 mm"
            result.out shouldContain "Held at 0: turn"
            result.out shouldContain "kstep motion"
            result.err shouldContain "kstep motion-video: one shape is not drawn"
        }

        "with ffmpeg the video is added, run with the fixed arguments in an empty folder".config(timeout = limit) {
            val out = parent().resolve("video")
            val record = dir.resolve("record.txt")
            val exporter = MotionVideoExporter(drawing(), fake("record", record.toString()))
            val result = export(exporter, command(out, video = true))
            withClue(result.err) { result.exit shouldBe 0 }
            names(out) shouldBe listOf("frame-0001.png", "frame-0002.png", "frame-0003.png", "motion.mp4")
            Files.readAllBytes(out.resolve("motion.mp4")).toList() shouldBe FakeFfmpeg.MP4.toList()
            result.out shouldContain "3 pictures and motion.mp4 at 30 fps"
            val lines = Files.readAllLines(record)
            lines[0] shouldBe "cwd=work"
            lines[1].startsWith("parent=.video.motion-video-") shouldBe true
            lines[2] shouldBe "siblings=frame-0001.png,frame-0002.png,frame-0003.png,work"
            // Standard input is closed and FFREPORT, set for the test JVM, does not reach ffmpeg.
            lines[3] shouldBe "stdin=-1"
            (System.getenv("FFREPORT") != null) shouldBe true
            lines[4] shouldBe "ffreport=null"
            lines.drop(5) shouldBe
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
                    "30",
                    "-start_number",
                    "1",
                    "-i",
                    "../frame-%04d.png",
                    "-frames:v",
                    "3",
                    "-an",
                    "-c:v",
                    "libx264",
                    "-pix_fmt",
                    "yuv420p",
                    "-movflags",
                    "+faststart",
                    "-f",
                    "mp4",
                    "motion.mp4",
                )
        }

        "blanks, percent signs and umlauts in the output name stay off the command line".config(timeout = limit) {
            for (name in listOf("a b", "take %d %04d", "Bewegung ä ö", "-leading")) {
                val out = parent("dir %d ").resolve(name)
                val exporter = MotionVideoExporter(drawing(), fake("ok"))
                val result = export(exporter, command(out, video = true))
                withClue(name + "\n" + result.err) { result.exit shouldBe 0 }
                names(out).size shouldBe 4
            }
        }

        "a failing ffmpeg leaves nothing, also with a partial file".config(timeout = limit) {
            val message =
                refused(
                    MotionVideoExporter(drawing(), fake("fail-partial")),
                    "KSTEP-F-004",
                    video = true,
                )
            message shouldContain "exit code 254"
            message shouldContain "decoding"
            message shouldNotContain "/nowhere"
        }

        "exit code 0 without a proper video is a failure".config(timeout = limit) {
            for (mode in listOf("silent-zero", "empty", "not-mp4", "extra")) {
                refused(MotionVideoExporter(drawing(), fake(mode)), "KSTEP-F-004", video = true) shouldContain
                    "without a proper motion.mp4"
            }
        }

        "time, output and file size of ffmpeg are bounded".config(timeout = limit) {
            refused(MotionVideoExporter(drawing(), fake("sleep", timeoutMillis = 2_000)), "KSTEP-F-004", video = true)
                .shouldContain("did not finish")
            for (mode in listOf("flood", "flood-stderr")) {
                refused(MotionVideoExporter(drawing(), fake(mode, maxLogBytes = 4096)), "KSTEP-F-004", video = true)
                    .shouldContain("printed more than")
            }
            refused(MotionVideoExporter(drawing(), fake("huge-file", maxFileBytes = 1000)), "KSTEP-F-004", video = true)
                .shouldContain("wrote more than")
        }

        "a program that cannot be started is an ffmpeg failure".config(timeout = limit) {
            val runner = FfmpegRunner { listOf(dir.resolve("no-such-program").toString()) }
            refused(MotionVideoExporter(drawing(), runner), "KSTEP-F-004", video = true) shouldContain
                "could not be started"
        }

        "a missing program and a batch file are refused before the script runs" {
            var ran = false
            val pictures =
                drawing {
                    ran = true
                    done(frames)
                }
            val batch = Files.writeString(dir.resolve("f.cmd"), "x").also { it.toFile().setExecutable(true) }
            for (path in listOf(dir.resolve("missing").toString(), batch.toString())) {
                val out = parent().resolve("out")
                refused(MotionVideoExporter(pictures), "KSTEP-F-003", command(out, ffmpeg = path))
            }
            ran shouldBe false
        }

        "an existing target is never touched and the parent must exist" {
            val exporter = MotionVideoExporter(drawing())
            val taken = parent().resolve("taken")
            Files.createDirectories(taken)
            Files.writeString(taken.resolve("keep"), "mine")
            val result = export(exporter, command(taken))
            result.exit shouldBe 1
            result.err shouldContain "KSTEP-F-005: the output folder already exists"
            names(taken) shouldBe listOf("keep")
            names(taken.parent) shouldBe listOf("taken")

            val orphan = parent().resolve("no/such/out")
            val missing = export(exporter, command(orphan))
            missing.exit shouldBe 1
            missing.err shouldContain "KSTEP-F-005"
            names(orphan.parent.parent.parent) shouldBe emptyList()
        }

        "a target that appears while the script runs stays" {
            val folder = parent()
            val out = folder.resolve("out")
            val exporter =
                MotionVideoExporter(
                    drawing {
                        Files.createDirectories(out)
                        Files.writeString(out.resolve("keep"), "mine")
                        done(frames)
                    },
                )
            val result = export(exporter, command(out))
            result.exit shouldBe 1
            result.err shouldContain "KSTEP-F-005"
            names(out) shouldBe listOf("keep")
            names(folder) shouldBe listOf("out")
        }

        "the script must be a file" {
            val out = parent().resolve("out")
            refused(
                MotionVideoExporter(drawing()),
                "KSTEP-F-001",
                CliCommand.MotionVideo(dir.resolve("none").toString(), out.toString(), null, 3, 64, 48, null, 30),
            )
        }

        "the size and the time budget of the pictures are bounded" {
            refused(MotionVideoExporter(drawing(), maxPictureBytes = 20), "KSTEP-F-005") shouldContain "larger than"
            var now = 0L
            val exporter =
                MotionVideoExporter(drawing(), pictureBudgetNanos = 100, clock = { now.also { now += 60 } })
            refused(exporter, "KSTEP-F-005") shouldContain "time budget"
        }

        "withheld values, a failed script and refusals give their codes" {
            fun exporter(outcome: MotionPicturesOutcome) = MotionVideoExporter({ _, _ -> outcome })
            refused(exporter(MotionPicturesOutcome.Withheld), "KSTEP-F-002")
            refused(
                exporter(MotionPicturesOutcome.ScriptFailed(KStepScriptOutcome.NoModelProduced("nothing"))),
                "KSTEP-F-001",
            )
            refused(
                exporter(
                    MotionPicturesOutcome.ScriptFailed(
                        KStepScriptOutcome.RuntimeError("x", "dev.kstep.geometry.OcctUnavailableException"),
                    ),
                ),
                "KSTEP-F-001",
            ) shouldContain "OCCT"
            refused(exporter(MotionPicturesOutcome.Refused("KSTEP-T-002", "choose one with --joint")), "KSTEP-T-002")
            refused(exporter(MotionPicturesOutcome.Refused(null, "no drawn part moves")), "KSTEP-F-001")
        }

        "missing pictures and surplus files are refused" {
            val short: Pictures = { request, sink ->
                sink.accept(0, picture(0))
                done(request.frames)
            }
            refused(MotionVideoExporter(short), "KSTEP-F-005") shouldContain "not every picture"

            val folder = parent()
            val surplus =
                MotionVideoExporter(
                    drawing {
                        val staging = folder.resolve(names(folder).single())
                        Files.writeString(staging.resolve("other.log"), "x")
                        done(frames)
                    },
                )
            val result = export(surplus, command(folder.resolve("out")))
            result.exit shouldBe 1
            result.err shouldContain "unexpected files"
            names(folder) shouldBe emptyList()
        }

        val still =
            listOf(
                Triple(
                    PictureAnimation.EXPLOSION,
                    ShownAnimation.Explosion(parts = 4, moving = 3),
                    "Explosion: 3 of 4 parts move, from assembled to 100 %",
                ),
                Triple(PictureAnimation.TURNTABLE, ShownAnimation.Turntable, "Turntable: one turn around the model"),
                Triple(
                    PictureAnimation.SECTION,
                    ShownAnimation.Section(SectionAxis.Y, 29.7, -29.7),
                    "Section: plane across Y from 29.7 to -29.7 mm; the model is not changed",
                ),
            )

        "an explosion, a turntable and a section carry their animation and report it, without a collision note"
            .config(timeout = limit) {
                for ((animation, shown, line) in still) {
                    val out = parent().resolve("out")
                    var seen: PictureAnimation? = null
                    val pictures =
                        drawing {
                            seen = this.animation
                            done(frames, shown = shown)
                        }
                    val result = export(MotionVideoExporter(pictures), command(out, animation = animation))
                    withClue(result.err) { result.exit shouldBe 0 }
                    seen shouldBe animation
                    result.out shouldContain "Motion pictures written: out (3 pictures)"
                    result.out shouldContain line
                    result.out shouldNotContain "Joint"
                    result.out shouldNotContain "Collisions"
                }
            }

        "ffmpeg gets the same arguments for every animation".config(timeout = limit) {
            val arguments =
                PictureAnimation.entries.map { animation ->
                    val record = dir.resolve("record-${animation.id}.txt")
                    val exporter = MotionVideoExporter(drawing(), fake("record", record.toString()))
                    val result = export(exporter, command(parent().resolve("out"), video = true, animation = animation))
                    withClue(result.err) { result.exit shouldBe 0 }
                    Files.readAllLines(record).drop(5)
                }
            arguments.toSet() shouldBe setOf(ffmpegArguments(30, 3))
        }

        "a failure of an explosion, a turntable or a section leaves nothing".config(timeout = limit) {
            for ((animation, shown, _) in still) {
                fun out() = parent().resolve("out")

                val draw = drawing { done(frames, shown = shown) }
                val failing = MotionVideoExporter(draw, fake("fail-partial"))
                refused(failing, "KSTEP-F-004", command(out(), video = true, animation = animation))
                for ((outcome, code) in listOf(
                    MotionPicturesOutcome.Withheld to "KSTEP-F-002",
                    MotionPicturesOutcome.Refused(null, "nothing to draw") to "KSTEP-F-001",
                )) {
                    val exporter = MotionVideoExporter({ _, _ -> outcome })
                    refused(exporter, code, command(out(), animation = animation))
                }
                val taken = parent().resolve("taken")
                Files.createDirectories(taken)
                val result = export(MotionVideoExporter(draw), command(taken, animation = animation))
                result.exit shouldBe 1
                result.err shouldContain "KSTEP-F-005"
                names(taken) shouldBe emptyList()
                names(taken.parent) shouldBe listOf("taken")
            }
        }

        "the drawing is checked against the time budget also before the first picture" {
            var now = 0L
            var reached = false
            val exporter =
                MotionVideoExporter(
                    { request, _ ->
                        now = 101
                        request.checkCancelled()
                        reached = true
                        done(request.frames)
                    },
                    pictureBudgetNanos = 100,
                    clock = { now },
                )
            val folder = parent()
            val result = export(exporter, command(folder.resolve("out"), animation = PictureAnimation.SECTION))
            result.exit shouldBe 1
            result.err shouldContain "KSTEP-F-005"
            result.err shouldContain "time budget"
            reached shouldBe false
            names(folder) shouldBe emptyList()
        }

        "the drawing is checked against abort" {
            val folder = parent()
            var reached = false
            lateinit var exporter: MotionVideoExporter
            exporter =
                MotionVideoExporter({ request, _ ->
                    exporter.abort()
                    request.checkCancelled()
                    reached = true
                    done(request.frames)
                })
            val result = export(exporter, command(folder.resolve("out"), animation = PictureAnimation.SECTION))
            result.exit shouldBe 1
            result.err shouldContain "the run was ended"
            reached shouldBe false
            names(folder) shouldBe emptyList()
        }

        "a section passes on its axis and can become a video".config(timeout = limit) {
            val out = parent().resolve("cut")
            var seen: SectionAxis? = null
            val pictures =
                drawing {
                    seen = sectionAxis
                    done(frames, shown = ShownAnimation.Section(sectionAxis, 9.9, -9.9))
                }
            val used =
                command(
                    out,
                    video = true,
                    animation = PictureAnimation.SECTION,
                ).copy(sectionAxis = SectionAxis.X)
            val result = export(MotionVideoExporter(pictures, fake("ok")), used)
            withClue(result.err) { result.exit shouldBe 0 }
            seen shouldBe SectionAxis.X
            names(out) shouldBe listOf("frame-0001.png", "frame-0002.png", "frame-0003.png", "motion.mp4")
            result.out shouldContain "plane across X from 9.9 to -9.9 mm"
        }

        "after abort nothing is written and nothing stays" {
            val folder = parent()
            lateinit var exporter: MotionVideoExporter
            exporter =
                MotionVideoExporter({ request, sink ->
                    sink.accept(0, picture(0))
                    exporter.abort()
                    sink.accept(1, picture(1))
                    done(request.frames)
                })
            val result = export(exporter, command(folder.resolve("out")))
            result.exit shouldBe 1
            names(folder) shouldBe emptyList()
        }
    })
