package dev.kstep.cli

import dev.kstep.mcp.VerifyFailureKind
import dev.kstep.mcp.VerifyRunRequest
import dev.kstep.mcp.VerifyRunResponse
import dev.kstep.rules.report.ReportInput
import dev.kstep.rules.report.ReportLimits
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

private val DAY: LocalDate = LocalDate.of(2026, 1, 31)

private fun report(
    status: RuleStatus,
    asOf: LocalDate = DAY,
): String =
    VerifyReportFormat.encode(
        VerifyReport.of(
            tool = ToolInfo("kstep", "test"),
            asOf = asOf,
            inputs = listOf(ReportInput("script", "a.kstep.kts", "0".repeat(64))),
            results =
                listOf(
                    RuleResult(
                        "local#R",
                        "geometry",
                        Subject("model", "R"),
                        status,
                        reason = if (status == RuleStatus.SATISFIED) null else "because",
                    ),
                ),
        ),
    )

private fun statusLine(verdict: Verdict) = """{"command":"verify","status":"success","verdict":"${verdict.id}"}"""

private fun errorLine(code: String?) =
    """{"command":"verify","status":"error","code":${code?.let {
        "\"$it\""
    } ?: "null"},"message":"m","details":["d"]}"""

/**
 * The judge behind `verify` (ADR-0199), with stand-in child processes; the report file is written by the injected start
 * hook, which reads the `--out` path from the command line.
 */
class McpVerifyRunnerTest :
    StringSpec({
        val request = VerifyRunRequest(Path.of("/w/a.kstep.kts"), DAY)

        class Run(
            val response: VerifyRunResponse,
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
            val args =
                childArgs ?: (
                    listOf("errexit", exitCode.toString(), b64(stderr)) + lines.map { b64(it) }
                )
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
            val response = McpVerifyRunner(timeoutMillis, factory).verify(request)
            return Run(response, command, folder!!)
        }

        fun VerifyRunResponse.kind(): VerifyFailureKind = (this as VerifyRunResponse.Failed).kind

        "the child runs the verify worker with the script, the day and a private report file" {
            val result = run(listOf(statusLine(Verdict.PASSED)), written = report(RuleStatus.SATISFIED).toByteArray())
            result.command shouldContain McpVerifyWorker.MAIN_CLASS
            result.command.takeLast(5) shouldBe
                listOf(
                    request.scriptPath.toString(),
                    "--as-of",
                    "2026-01-31",
                    "--out",
                    result.folder.resolve("report.json").toString(),
                )
            Files.exists(result.folder) shouldBe false
        }

        "a matching exit code, status line and report are judged" {
            val cases =
                listOf(
                    Triple(RuleStatus.SATISFIED, Verdict.PASSED, 0),
                    Triple(RuleStatus.VIOLATED, Verdict.VIOLATED, 3),
                    Triple(RuleStatus.NOT_CHECKED, Verdict.INCOMPLETE, 4),
                )
            for ((status, verdict, exit) in cases) {
                val result = run(listOf("noise", statusLine(verdict)), exit, report(status).toByteArray())
                (result.response as VerifyRunResponse.Judged).report.verdict shouldBe verdict
                Files.exists(result.folder) shouldBe false
            }
        }

        "nothing inconsistent is ever a verdict".config(timeout = 180.seconds) {
            val passed = report(RuleStatus.SATISFIED).toByteArray()
            val violated = report(RuleStatus.VIOLATED).toByteArray()
            val forged = String(violated).replace("\"verdict\": \"violated\"", "\"verdict\": \"passed\"")
            check(forged != String(violated))
            val line = statusLine(Verdict.PASSED)
            val huge = ByteArray(ReportLimits.MAX_DOCUMENT_BYTES + 1) { ' '.code.toByte() }

            run(listOf(line), 0, null).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(emptyList(), 0, passed).response.kind() shouldBe VerifyFailureKind.WORKER_FAILED
            run(listOf(line), 0, violated).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            // exit 3 is also the exit code of an OutOfMemoryError
            run(emptyList(), 3, null).response.kind() shouldBe VerifyFailureKind.WORKER_FAILED
            run(listOf(statusLine(Verdict.VIOLATED)), 3, null).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(listOf(line), 3, violated).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(listOf(line), 0, forged.toByteArray()).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(listOf(line), 0, report(RuleStatus.SATISFIED, DAY.plusDays(1)).toByteArray()).response.kind() shouldBe
                VerifyFailureKind.INVALID_RESULT
            run(listOf(line), 0, huge).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(listOf(line), 0, "{ nope".toByteArray()).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(listOf(line), 1, passed).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(listOf(errorLine("KSTEP-R-001")), 0, passed).response.kind() shouldBe VerifyFailureKind.INVALID_RESULT
            run(listOf("""{"command":"export","status":"success"}"""), 0, passed).response.kind() shouldBe
                VerifyFailureKind.WORKER_FAILED
        }

        "error codes of the worker are mapped, stderr never appears".config(timeout = 180.seconds) {
            val expected =
                mapOf(
                    "KSTEP-R-001" to VerifyFailureKind.INPUT_ERROR,
                    "KSTEP-R-002" to VerifyFailureKind.REPORT_ERROR,
                    "KSTEP-R-003" to VerifyFailureKind.REPORT_ERROR,
                    "KSTEP-S-003" to VerifyFailureKind.SCRIPT_FAILED,
                    null to VerifyFailureKind.SCRIPT_FAILED,
                )
            for ((code, kind) in expected) {
                val result = run(listOf(errorLine(code)), 1, stderr = "SECRET-STDERR")
                val failed = result.response as VerifyRunResponse.Failed
                failed.kind shouldBe kind
                failed.code shouldBe code
                failed.message shouldBe "m"
                failed.details shouldBe listOf("d")
                (failed.message + failed.details) shouldNotContain "SECRET"
            }
        }

        "a timeout and too much output end without a verdict".config(timeout = 60.seconds) {
            val slow = run(childArgs = listOf("sleep"), timeoutMillis = 400)
            slow.response.kind() shouldBe VerifyFailureKind.TIMEOUT
            Files.exists(slow.folder) shouldBe false
            val loud = run(childArgs = listOf("flood", (McpScriptRunner.MAX_STDOUT_BYTES * 2).toString()))
            loud.response.kind() shouldBe VerifyFailureKind.LIMIT_EXCEEDED
            Files.exists(loud.folder) shouldBe false
        }
    })
