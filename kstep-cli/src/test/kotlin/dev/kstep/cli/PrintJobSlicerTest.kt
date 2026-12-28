package dev.kstep.cli

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** The slicer call and the profile rules of `kstep print-job` (ADR-0222), against a stand-in program. */
class PrintJobSlicerTest :
    StringSpec({
        val support = PrintJobTestSupport
        val limit = 180.seconds
        val dir = Files.createTempDirectory("kstep-slicer").toRealPath()
        var folders = 0

        afterSpec { dir.toFile().deleteRecursively() }

        fun work(name: String = "work"): Path {
            val folder = Files.createDirectories(dir.resolve("${folders++}").resolve(name))
            Files.writeString(folder.resolve("model.stl"), "stl")
            Files.writeString(folder.resolve("profile.ini"), support.PROFILE)
            return folder
        }

        fun failure(
            runner: SlicerRunner,
            folder: Path = work(),
        ): PrintJobException =
            shouldThrow<PrintJobException> { runner.run(dir.resolve("program"), folder) {} }
                .also { it.code shouldBe PrintJobCodes.SLICER_RUN }

        "the arguments are fixed, relative and independent of the folder name".config(timeout = limit) {
            for (name in listOf("a b", "a;b", "[x]", "-leading", "Ordner ä")) {
                val folder = work(name)
                val result = support.fakeSlicer("echo-args").run(dir.resolve("program"), folder) {}
                result.exitCode shouldBe 0
                result.log.lines().take(7) shouldBe
                    listOf(
                        "--export-gcode",
                        "--config-compatibility=disable",
                        "--load",
                        "profile.ini",
                        "--output",
                        "job.gcode",
                        "model.stl",
                    )
                result.log shouldContain "cwd-files=job.gcode,model.stl,profile.ini"
                // Standard input is closed: a slicer that asks a question gets no answer.
                result.log shouldContain "stdin=-1"
            }
        }

        "a failing slicer gives a short diagnosis without paths".config(timeout = limit) {
            val message = failure(support.fakeSlicer("fail")).message.orEmpty()
            message shouldContain "exit code 1"
            message shouldContain "invalid configuration"
            withoutPaths(message) shouldNotContain "/nowhere"
        }

        "a slicer that never ends is stopped".config(timeout = limit) {
            failure(support.fakeSlicer("sleep", timeoutMillis = 2_000)).message shouldContain "did not finish"
        }

        "a flood on stdout or stderr is stopped".config(timeout = limit) {
            for (mode in listOf("flood", "flood-stderr")) {
                failure(support.fakeSlicer(mode, maxLogBytes = 4096)).message shouldContain "printed more than"
            }
        }

        "a huge file is stopped".config(timeout = limit) {
            failure(support.fakeSlicer("huge-file", maxFileBytes = 1000)).message shouldContain "wrote more than"
        }

        "a child of the slicer ends with it".config(timeout = limit) {
            val pidFile = dir.resolve("child.pid")
            failure(support.fakeSlicer("spawn-and-sleep", pidFile = pidFile.toString(), timeoutMillis = 20_000))
            val pid = Files.readString(pidFile).toLong()
            var alive = true
            repeat(100) {
                alive = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
                if (alive) Thread.sleep(100)
            }
            alive shouldBe false
        }

        "a program that cannot be started is a slicer failure".config(timeout = limit) {
            failure(SlicerRunner()).message shouldContain "could not be started"
        }

        "the program must be an executable file, never a batch file" {
            fun refused(path: Path): String =
                shouldThrow<PrintJobException> { slicerProgram(path.toString()) }
                    .also { it.code shouldBe PrintJobCodes.SLICER_PROGRAM }
                    .message
                    .orEmpty()

            fun executable(name: String): Path =
                Files.writeString(dir.resolve(name), "x").also { it.toFile().setExecutable(true) }
            refused(dir.resolve("missing")) shouldContain "PATH is not searched"
            refused(dir) shouldContain "not a program file"
            for (name in listOf("s.bat", "s.CMD", "t.bat.")) {
                refused(executable(name)) shouldContain "batch file"
            }
            val program = executable("s with space")
            slicerProgram(program.toString()) shouldBe program
            if (TestPlatform.posixPermissions) {
                refused(Files.writeString(dir.resolve("plain"), "x")) shouldContain "not executable"
            }
        }

        "a profile is flat, complete and without programs or secrets; no value is shown" {
            var number = 0

            fun profile(text: String): Path = Files.writeString(dir.resolve("p${number++}.ini"), text)

            fun refused(text: String): String =
                shouldThrow<PrintJobException> { readSlicerProfile(profile(text).toString()) }
                    .also { it.code shouldBe PrintJobCodes.PROFILE }
                    .message
                    .orEmpty()
            val good = support.PROFILE
            readSlicerProfile(profile(good).toString()).sha256 shouldBe sha256Of(good.toByteArray())
            readSlicerProfile(profile("\uFEFF" + good.replace("\n", "\r\n")).toString())
            for (key in listOf("post_process", "printhost_apikey", "printhost_password", "octoprint_apikey")) {
                val without = good.replace("post_process = \n", "")
                val message = refused("$without$key = geheim-4711\n")
                message shouldContain key
                message shouldNotContain "geheim"
            }
            refused("$good[printer:x]\n") shouldContain "section"
            refused("${good}layer_height = geheim\n").also {
                it shouldContain "twice"
                it shouldNotContain "geheim"
            }
            refused("${good}geheim\n") shouldNotContain "geheim"
            refused("$good; a\rpost_process = geheim\n") shouldContain "carriage return"
            refused("$good\u0000") shouldContain "NUL"
            refused(good.replace("bed_shape = 0x0,200x0,200x200,0x200\n", "")) shouldContain "bed_shape"
            refused(good.replace("gcode_flavor = marlin", "gcode_flavor =")) shouldContain "gcode_flavor"
            refused("x".repeat((1 shl 20) + 1)) shouldContain "larger"
            shouldThrow<PrintJobException> { readSlicerProfile(dir.resolve("a.txt").toString()) }
            shouldThrow<PrintJobException> { readSlicerProfile(dir.resolve("missing.ini").toString()) }
        }
    })
