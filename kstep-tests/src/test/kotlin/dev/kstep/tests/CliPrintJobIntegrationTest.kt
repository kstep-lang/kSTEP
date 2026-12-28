package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/** `kstep print-job` in real processes: no terminal, no approval (ADR-0222). No slicer and no geometry. */
class CliPrintJobIntegrationTest :
    StringSpec({
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-print-job-cli").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val job = File(workDir, "job").apply { mkdirs() }

        afterSpec { workDir.deleteRecursively() }

        // The CLI with [input] on standard input, as a script or an agent would call it.
        fun piped(
            input: String,
            vararg args: String,
        ): Pair<Int, String> {
            val java = File(File(System.getProperty("java.home"), "bin"), "java").absolutePath
            val output = File(workDir, "piped.txt")
            val command =
                listOf(java) + SHORT_LIVED_JVM_ARGS +
                    listOf("-cp", System.getProperty("java.class.path"), "dev.kstep.cli.MainKt") + args
            val process =
                ProcessBuilder(command)
                    .directory(workDir)
                    .redirectErrorStream(true)
                    .redirectOutput(output)
                    .start()
            process.outputStream.use { it.write(input.toByteArray()) }
            if (!process.waitFor(150, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("kstep did not finish")
            }
            return process.exitValue() to output.readText()
        }

        "approve with text piped into it is refused".config(timeout = limit) {
            val (exit, output) = piped("Ada\nABC234\nyes\n", "print-job", "approve", "job")
            exit shouldBe 1
            output shouldContain "needs a person at a terminal"
            File(job, "approval.json").exists() shouldBe false
        }

        "help, usage errors and a folder without approval".config(timeout = limit) {
            val help = runner.run("print-job", "--help")
            help.exitCode shouldBe 0
            help.stdout shouldContain "kstep print-job approve <folder>"
            runner.run("print-job").exitCode shouldBe 2
            runner.run("print-job", "approve", "job", "--yes").exitCode shouldBe 2
            runner.run("print-job", "prepare", "s.kstep.kts").exitCode shouldBe 2
            val check = runner.run("print-job", "check", "job")
            check.exitCode shouldBe 4
            check.stderr shouldContain "KSTEP-J-008"
            runner.run("print-job", "check", "nothing").exitCode shouldBe 1
        }
    })
