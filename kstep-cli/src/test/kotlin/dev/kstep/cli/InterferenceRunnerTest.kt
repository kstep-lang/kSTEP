package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

private fun success(verdict: String) = """{"command":"interference","status":"success","verdict":"$verdict"}"""

private fun document(verdict: String) = """{"schema":"interference-report/0","verdict":"$verdict"}""".toByteArray()

/**
 * The judge behind `kstep interference` (ADR-0216), with stand-in child processes; the report is written by the
 * injected start hook, which reads the `--out` path from the command line.
 */
class InterferenceRunnerTest :
    StringSpec({
        class Run(
            val end: InterferenceEnd,
            val command: List<String>,
            val folder: Path,
        )

        fun run(
            lines: List<String> = emptyList(),
            exitCode: Int = 0,
            written: ByteArray? = null,
            json: Boolean = true,
            timeoutMillis: Long = 30_000,
            childArgs: List<String>? = null,
        ): Run {
            var command = emptyList<String>()
            var folder: Path? = null

            fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
            val args = childArgs ?: (listOf("errexit", exitCode.toString(), b64("SECRET")) + lines.map { b64(it) })
            val factory: (Long, Int) -> ImportWorkerSupervisor = { timeout, stdout ->
                ImportWorkerSupervisor(
                    timeout,
                    maxStdoutBytes = stdout,
                    start = { built ->
                        command = built
                        val out = Path.of(built[built.indexOf("--out") + 1])
                        folder = out.parent
                        if (written != null) Files.write(out, written)
                        ProcessBuilder(
                            listOf(
                                ImportWorkerLaunch.javaExecutable(),
                                "-Xmx64m",
                                "-cp",
                                System.getProperty("java.class.path"),
                                FakeScriptChild::class.java.name,
                            ) + args,
                        ).start()
                    },
                )
            }
            val end =
                InterferenceRunner(timeoutMillis, factory)
                    .run(CliCommand.Interference("a.kstep.kts", 0.5, json))
            return Run(end, command, folder!!)
        }

        fun Run.refused() {
            end.exitCode shouldBe 1
            end.report shouldBe null
            end.errors.single() shouldContain "KSTEP-X-006"
            end.errors.single() shouldContain "nothing is known about the assembly"
            end.errors.single() shouldNotContain "SECRET"
            Files.exists(folder) shouldBe false
        }

        "a consistent result is passed on and the private folder is removed".config(timeout = 180.seconds) {
            for ((verdict, code) in listOf("clear" to 0, "findings" to 3, "incomplete" to 4)) {
                val result = run(listOf("noise", success(verdict)), code, document(verdict))
                result.end.exitCode shouldBe code
                result.end.report!!.toList() shouldBe document(verdict).toList()
                result.command.contains(InterferenceWorker.MAIN_CLASS) shouldBe true
                result.command.contains("-Djava.awt.headless=true") shouldBe true
                Files.exists(result.folder) shouldBe false
            }
            run(listOf(success("clear")), 0, "text".toByteArray(), json = false).end.exitCode shouldBe 0
        }

        "nothing inconsistent is ever a report".config(timeout = 180.seconds) {
            val huge = ByteArray(MAX_INTERFERENCE_REPORT_BYTES + 1) { ' '.code.toByte() }
            run(listOf(success("findings")), 0, document("findings")).refused()
            run(listOf(success("clear")), 3, document("clear")).refused()
            run(listOf(success("clear")), 0, document("findings")).refused()
            run(listOf(success("clear")), 0, """{"schema":"x","verdict":"clear"}""".toByteArray()).refused()
            run(listOf(success("clear")), 0, "{ nope".toByteArray()).refused()
            run(listOf(success("clear")), 0, "[".repeat(100_000).toByteArray()).refused()
            run(listOf(success("clear")), 0, null).refused()
            run(listOf(success("clear")), 0, huge, json = false).refused()
            run(listOf(success("bogus")), 0, document("clear")).refused()
            run(listOf("""{"command":"verify","status":"success","verdict":"clear"}"""), 0, document("clear")).refused()
            // An out of memory worker ends with 3, the exit code of a finding: without a status line it is nothing.
            run(emptyList(), 3, document("findings")).refused()
            run(listOf("""{"command":"interference","status":"error"}"""), 0, document("clear")).refused()
        }

        "an error line of the worker becomes the message with its code and details".config(timeout = 60.seconds) {
            val line =
                """{"command":"interference","status":"error","code":"KSTEP-X-003","message":"two","details":["d"]}"""
            val result = run(listOf(line), 1)
            result.end.exitCode shouldBe 1
            result.end.report shouldBe null
            result.end.errors shouldBe listOf("KSTEP-X-003: two", "d")
        }

        "a timeout and too much output end without a report".config(timeout = 60.seconds) {
            run(childArgs = listOf("sleep"), timeoutMillis = 400).refused()
            run(childArgs = listOf("flood", (McpScriptRunner.MAX_STDOUT_BYTES * 2).toString())).refused()
        }

        "a worker that cannot start or keeps a pipe open ends without a report" {
            val path = Path.of("unused")
            for (outcome in listOf(
                WorkerOutcome.StartFailed("x"),
                WorkerOutcome.IncompleteOutput(1, 0, ByteArray(0), ByteArray(0)),
            )) {
                val end = judgeInterferenceWorker(outcome, path, true)
                end.exitCode shouldBe 1
                end.errors.single() shouldContain "KSTEP-X-006"
            }
        }
    })
