package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

private fun success(
    verdict: String,
    joint: String? = null,
) = """{"command":"motion","status":"success","verdict":"$verdict"""" +
    (joint?.let { ""","joint":"$it"""" } ?: "") + "}"

private fun document(
    verdict: String,
    joint: String = "slide",
) = """{"schema":"motion-report/0","verdict":"$verdict","travel":{"joint":"$joint"}}""".toByteArray()

/** The judge behind `kstep motion` (ADR-0219), with stand-in child processes. */
class MotionRunnerTest :
    StringSpec({
        class Run(
            val end: InterferenceEnd,
            val command: List<String>,
        )

        fun run(
            lines: List<String> = emptyList(),
            exitCode: Int = 0,
            written: ByteArray? = null,
            joint: String? = null,
            timeoutMillis: Long = 30_000,
            childArgs: List<String>? = null,
        ): Run {
            var command = emptyList<String>()

            fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
            val args = childArgs ?: (listOf("errexit", exitCode.toString(), b64("SECRET")) + lines.map { b64(it) })
            val factory: (Long, Int) -> ImportWorkerSupervisor = { timeout, stdout ->
                ImportWorkerSupervisor(
                    timeout,
                    maxStdoutBytes = stdout,
                    start = { built ->
                        command = built
                        if (written != null) Files.write(Path.of(built[built.indexOf("--out") + 1]), written)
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
            val end = MotionRunner(timeoutMillis, factory).run(CliCommand.Motion("a.kstep.kts", joint, true))
            return Run(end, command)
        }

        fun Run.refused() {
            end.exitCode shouldBe 1
            end.report shouldBe null
            end.errors.single() shouldContain "KSTEP-X-006"
            end.errors.single() shouldNotContain "SECRET"
        }

        "a consistent result of every verdict is passed on".config(timeout = 180.seconds) {
            for ((verdict, code) in listOf("clear" to 0, "findings" to 3, "incomplete" to 4, "unproven" to 5)) {
                val result = run(listOf("noise", success(verdict)), code, document(verdict))
                result.end.exitCode shouldBe code
                result.end.report!!.toList() shouldBe document(verdict).toList()
                result.command.contains(MotionWorker.MAIN_CLASS) shouldBe true
            }
            run(listOf(success("clear", "slide")), 0, document("clear"), joint = "slide").end.exitCode shouldBe 0
        }

        "nothing inconsistent is ever a report".config(timeout = 180.seconds) {
            run(listOf(success("unproven")), 0, document("unproven")).refused()
            run(listOf(success("clear")), 5, document("clear")).refused()
            run(listOf(success("clear")), 0, document("unproven")).refused()
            run(listOf(success("clear")), 0, """{"schema":"x","verdict":"clear"}""".toByteArray()).refused()
            run(listOf(success("clear")), 0, "[".repeat(100_000).toByteArray()).refused()
            run(listOf(success("clear")), 0, null).refused()
            run(emptyList(), 3, document("findings")).refused()
            // The requested joint must be the checked one, in the line and in the document.
            run(listOf(success("clear")), 0, document("clear"), joint = "slide").refused()
            run(listOf(success("clear", "lift")), 0, document("clear"), joint = "slide").refused()
            run(listOf(success("clear", "slide")), 0, document("clear", "lift"), joint = "slide").refused()
            run(listOf(success("clear", "slide")), 0, document("clear")).refused()
        }

        "an error line becomes the message and a timeout ends without a report".config(timeout = 60.seconds) {
            val line = """{"command":"motion","status":"error","code":"KSTEP-T-002","message":"two","details":[]}"""
            run(listOf(line), 1).end.errors shouldBe listOf("KSTEP-T-002: two")
            run(childArgs = listOf("sleep"), timeoutMillis = 400).refused()
        }
    })
