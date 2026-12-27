package dev.kstep.cli

import dev.kstep.mcp.InterferenceFailureKind
import dev.kstep.mcp.InterferenceRunRequest
import dev.kstep.mcp.InterferenceRunResponse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

private fun successLine(verdict: String) = """{"command":"interference","status":"success","verdict":"$verdict"}"""

private fun errorStatus(code: String?) =
    """{"command":"interference","status":"error","code":${code?.let {
        "\"$it\""
    } ?: "null"},"message":"m","details":["d"]}"""

private fun reportBytes(verdict: String) = """{"schema":"interference-report/0","verdict":"$verdict"}""".toByteArray()

/**
 * The runner behind the MCP tool `interference` (ADR-0216), with stand-in child processes; the report is written by the
 * injected start hook, which reads the `--out` path from the command line.
 */
class McpInterferenceRunnerTest :
    StringSpec({
        val request = InterferenceRunRequest(Path.of("/w/a.kstep.kts").toAbsolutePath(), 0.5)

        class Run(
            val response: InterferenceRunResponse,
            val command: List<String>,
            val folder: Path,
        )

        suspend fun run(
            lines: List<String> = emptyList(),
            exitCode: Int = 0,
            written: ByteArray? = null,
            timeoutMillis: Long = 30_000,
            childArgs: List<String>? = null,
            stderr: String = "",
        ): Run {
            var command = emptyList<String>()
            var folder: Path? = null

            fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
            val args = childArgs ?: (listOf("errexit", exitCode.toString(), b64(stderr)) + lines.map { b64(it) })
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
            val response = McpInterferenceRunner(timeoutMillis, factory).check(request)
            return Run(response, command, folder!!)
        }

        fun InterferenceRunResponse.kind(): InterferenceFailureKind = (this as InterferenceRunResponse.Failed).kind

        "the limit of the clearance is that of the command line" {
            MAX_CLEARANCE_MM shouldBe InterferenceRunRequest.MAX_CLEARANCE_MM
        }

        "the child runs the check worker with the clearance, JSON and a private file".config(timeout = 180.seconds) {
            val result = run(listOf("noise", successLine("clear")), written = reportBytes("clear"))
            result.command shouldContain InterferenceWorker.MAIN_CLASS
            result.command.takeLast(7) shouldBe
                listOf(
                    request.scriptPath.toString(),
                    "--clearance",
                    "0.5",
                    "--format",
                    "json",
                    "--out",
                    result.folder.resolve("report").toString(),
                )
            (result.response as InterferenceRunResponse.Checked).document.keys shouldBe setOf("schema", "verdict")
            Files.exists(result.folder) shouldBe false
        }

        "all three verdicts are checked reports".config(timeout = 180.seconds) {
            for ((verdict, exit) in listOf("clear" to 0, "findings" to 3, "incomplete" to 4)) {
                val result = run(listOf(successLine(verdict)), exit, reportBytes(verdict))
                (result.response as InterferenceRunResponse.Checked)
                    .document["verdict"]
                    .toString() shouldBe "\"$verdict\""
                Files.exists(result.folder) shouldBe false
            }
        }

        "nothing inconsistent is ever a report".config(timeout = 180.seconds) {
            val huge = ByteArray(MAX_INTERFERENCE_REPORT_BYTES + 1) { ' '.code.toByte() }
            val deep = "[".repeat(100_000).toByteArray()

            suspend fun expect(
                kind: InterferenceFailureKind,
                lines: List<String>,
                exit: Int = 0,
                written: ByteArray? = reportBytes("clear"),
            ) {
                val result = run(lines, exit, written)
                result.response.kind() shouldBe kind
                (result.response as InterferenceRunResponse.Failed).code shouldBe "KSTEP-X-006"
                Files.exists(result.folder) shouldBe false
            }
            val clear = listOf(successLine("clear"))
            expect(InterferenceFailureKind.INVALID_RESULT, clear, written = null)
            expect(InterferenceFailureKind.WORKER_FAILED, emptyList())
            // An out of memory worker ends with 3, the exit code of a finding: without a status line it is nothing.
            expect(InterferenceFailureKind.WORKER_FAILED, emptyList(), 3, reportBytes("findings"))
            expect(InterferenceFailureKind.INVALID_RESULT, clear, 3)
            expect(InterferenceFailureKind.INVALID_RESULT, listOf(successLine("findings")), 0)
            expect(InterferenceFailureKind.INVALID_RESULT, clear, written = reportBytes("findings"))
            expect(InterferenceFailureKind.INVALID_RESULT, listOf(successLine("bogus")))
            expect(InterferenceFailureKind.INVALID_RESULT, listOf(errorStatus("KSTEP-X-001")), 0)
            expect(InterferenceFailureKind.INVALID_RESULT, clear, written = "{ nope".toByteArray())
            expect(InterferenceFailureKind.INVALID_RESULT, clear, written = "[]".toByteArray())
            expect(InterferenceFailureKind.INVALID_RESULT, clear, written = huge)
            expect(InterferenceFailureKind.INVALID_RESULT, clear, written = deep)
            expect(InterferenceFailureKind.WORKER_FAILED, listOf("""{"command":"verify","status":"success"}"""))
        }

        "error codes of the worker are mapped, stderr never appears".config(timeout = 180.seconds) {
            val expected =
                mapOf(
                    "KSTEP-X-001" to InterferenceFailureKind.INTERFERENCE_ERROR,
                    "KSTEP-X-002" to InterferenceFailureKind.INTERFERENCE_ERROR,
                    "KSTEP-X-003" to InterferenceFailureKind.INTERFERENCE_ERROR,
                    "KSTEP-X-004" to InterferenceFailureKind.GEOMETRY_UNAVAILABLE,
                    "KSTEP-X-005" to InterferenceFailureKind.LIMIT_EXCEEDED,
                    "KSTEP-X-006" to InterferenceFailureKind.WORKER_FAILED,
                    "KSTEP-S-003" to InterferenceFailureKind.SCRIPT_FAILED,
                    null to InterferenceFailureKind.SCRIPT_FAILED,
                )
            for ((code, kind) in expected) {
                val failed =
                    run(listOf(errorStatus(code)), 1, stderr = "SECRET-STDERR").response
                        as InterferenceRunResponse.Failed
                failed.kind shouldBe kind
                failed.code shouldBe code
                failed.message shouldBe "m"
                failed.details shouldBe listOf("d")
                (failed.message + failed.details) shouldNotContain "SECRET"
            }
        }

        "a timeout and too much output end without a report".config(timeout = 60.seconds) {
            val slow = run(childArgs = listOf("sleep"), timeoutMillis = 400)
            slow.response.kind() shouldBe InterferenceFailureKind.TIMEOUT
            Files.exists(slow.folder) shouldBe false
            val loud = run(childArgs = listOf("flood", (McpScriptRunner.MAX_STDOUT_BYTES * 2).toString()))
            loud.response.kind() shouldBe InterferenceFailureKind.LIMIT_EXCEEDED
            Files.exists(loud.folder) shouldBe false
        }
    })
