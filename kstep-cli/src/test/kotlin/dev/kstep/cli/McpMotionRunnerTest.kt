package dev.kstep.cli

import dev.kstep.mcp.JointListResponse
import dev.kstep.mcp.MotionFailureKind
import dev.kstep.mcp.MotionRunRequest
import dev.kstep.mcp.MotionRunResponse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

private fun motionSuccess(
    verdict: String,
    joint: String? = null,
) = """{"command":"motion","status":"success","verdict":"$verdict"""" +
    (joint?.let { ""","joint":"$it"""" } ?: "") + "}"

private fun motionError(code: String?) =
    """{"command":"motion","status":"error","code":${code?.let {
        "\"$it\""
    } ?: "null"},"message":"m","details":["d"]}"""

private fun motionDocument(
    verdict: String,
    joint: String = "slide",
) = """{"schema":"motion-report/0","verdict":"$verdict","travel":{"joint":"$joint"}}""".toByteArray()

/**
 * The runner behind the MCP tool `motion` (ADR-0226), with stand-in child processes; the report is written by the
 * injected start hook, which reads the `--out` path from the command line.
 */
class McpMotionRunnerTest :
    StringSpec({
        val script = Path.of("/w/a.kstep.kts").toAbsolutePath()

        class Run(
            val response: MotionRunResponse,
            val command: List<String>,
            val folder: Path,
        )

        suspend fun run(
            lines: List<String> = emptyList(),
            exitCode: Int = 0,
            written: ByteArray? = null,
            joint: String? = null,
            timeoutMillis: Long = 30_000,
            childArgs: List<String>? = null,
        ): Run {
            var command = emptyList<String>()
            var folder: Path? = null

            fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
            val args =
                childArgs ?: (listOf("errexit", exitCode.toString(), b64("SECRET-STDERR")) + lines.map { b64(it) })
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
            val response = McpMotionRunner(timeoutMillis, factory).check(MotionRunRequest(script, joint))
            return Run(response, command, folder!!)
        }

        fun MotionRunResponse.kind(): MotionFailureKind = (this as MotionRunResponse.Failed).kind

        "the joint ids of the request are those of the command line" {
            for (id in listOf("a", "slide_1-x", "a".repeat(64))) {
                MotionRunRequest.isJointId(id) shouldBe true
                isJointId(id) shouldBe true
            }
            for (id in listOf("", "1a", "a b", "a\n", "a".repeat(65), "--x")) {
                MotionRunRequest.isJointId(id) shouldBe false
                isJointId(id) shouldBe false
            }
        }

        "the child runs the motion worker with JSON, a private file and the joint".config(timeout = 180.seconds) {
            val plain = run(listOf("noise", motionSuccess("clear")), written = motionDocument("clear"))
            plain.command shouldContain MotionWorker.MAIN_CLASS
            plain.command.takeLast(5) shouldBe
                listOf(script.toString(), "--format", "json", "--out", plain.folder.resolve("report").toString())
            plain.command shouldNotContain "--joint"
            plain.command shouldNotContain "--standard-values"
            (plain.response as MotionRunResponse.Checked).document.keys shouldBe setOf("schema", "verdict", "travel")
            Files.exists(plain.folder) shouldBe false

            val chosen =
                run(listOf(motionSuccess("clear", "slide")), written = motionDocument("clear"), joint = "slide")
            chosen.command.takeLast(2) shouldBe listOf("--joint", "slide")
            (chosen.response is MotionRunResponse.Checked) shouldBe true
        }

        "all four verdicts are checked reports".config(timeout = 180.seconds) {
            for ((verdict, exit) in listOf("clear" to 0, "findings" to 3, "incomplete" to 4, "unproven" to 5)) {
                val result = run(listOf(motionSuccess(verdict)), exit, motionDocument(verdict))
                (result.response as MotionRunResponse.Checked).document["verdict"].toString() shouldBe "\"$verdict\""
                Files.exists(result.folder) shouldBe false
            }
        }

        "nothing inconsistent is ever a report".config(timeout = 180.seconds) {
            val huge = ByteArray(MAX_INTERFERENCE_REPORT_BYTES + 1) { ' '.code.toByte() }
            val deep = "[".repeat(100_000).toByteArray()

            suspend fun expect(
                kind: MotionFailureKind,
                lines: List<String>,
                exit: Int = 0,
                written: ByteArray? = motionDocument("clear"),
                joint: String? = null,
            ) {
                val result = run(lines, exit, written, joint)
                result.response.kind() shouldBe kind
                (result.response as MotionRunResponse.Failed).code shouldBe "KSTEP-X-006"
                Files.exists(result.folder) shouldBe false
            }
            val clear = listOf(motionSuccess("clear"))
            expect(MotionFailureKind.INVALID_RESULT, clear, written = null)
            expect(MotionFailureKind.WORKER_FAILED, emptyList())
            expect(MotionFailureKind.WORKER_FAILED, emptyList(), 3, motionDocument("findings"))
            expect(MotionFailureKind.INVALID_RESULT, clear, 5)
            expect(MotionFailureKind.INVALID_RESULT, clear, written = motionDocument("unproven"))
            expect(MotionFailureKind.INVALID_RESULT, clear, written = huge)
            expect(MotionFailureKind.INVALID_RESULT, clear, written = deep)
            expect(MotionFailureKind.INVALID_RESULT, clear, joint = "slide")
            expect(MotionFailureKind.INVALID_RESULT, listOf(motionSuccess("clear", "lift")), joint = "slide")
            expect(MotionFailureKind.WORKER_FAILED, listOf("""{"command":"interference","status":"success"}"""))
        }

        "error codes of the worker are mapped, stderr never appears".config(timeout = 180.seconds) {
            val motion =
                listOf("T-001", "T-002", "T-003", "T-004", "K-009", "K-010", "K-013", "X-001", "X-002", "X-003")
                    .associate { "KSTEP-$it" to MotionFailureKind.MOTION_ERROR }
            val expected =
                motion +
                    mapOf(
                        "KSTEP-X-004" to MotionFailureKind.GEOMETRY_UNAVAILABLE,
                        "KSTEP-X-005" to MotionFailureKind.LIMIT_EXCEEDED,
                        "KSTEP-X-006" to MotionFailureKind.WORKER_FAILED,
                        "KSTEP-K-005" to MotionFailureKind.SCRIPT_FAILED,
                        "KSTEP-S-003" to MotionFailureKind.SCRIPT_FAILED,
                        null to MotionFailureKind.SCRIPT_FAILED,
                    )
            for ((code, kind) in expected) {
                val failed = run(listOf(motionError(code)), 1).response as MotionRunResponse.Failed
                failed.kind shouldBe kind
                failed.code shouldBe code
                failed.message shouldBe "m"
                (failed.message + failed.details) shouldNotContain "SECRET"
            }
        }

        "list_joints runs the second form of the worker and judges its status line".config(timeout = 180.seconds) {
            suspend fun list(
                lines: List<String>,
                exit: Int = 0,
                childArgs: List<String>? = null,
                timeoutMillis: Long = 30_000,
            ): Pair<JointListResponse, List<String>> {
                var command = emptyList<String>()

                fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
                val args = childArgs ?: (listOf("errexit", exit.toString(), b64("SECRET")) + lines.map { b64(it) })
                val factory: (Long, Int) -> ImportWorkerSupervisor = { timeout, stdout ->
                    ImportWorkerSupervisor(
                        timeout,
                        maxStdoutBytes = stdout,
                        start = { built ->
                            command = built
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
                return McpMotionRunner(timeoutMillis, factory).joints(script) to command
            }

            val success = """{"command":"motion-joints","status":"success","mechanisms":[]}"""
            val (listed, command) = list(listOf("noise", success))
            command.takeLast(2) shouldBe listOf(script.toString(), "--list-joints")
            (listed as JointListResponse.Listed).document.keys shouldBe setOf("command", "status", "mechanisms")

            suspend fun kind(
                lines: List<String>,
                exit: Int = 0,
            ) = (list(lines, exit).first as JointListResponse.Failed).kind
            kind(listOf(success), 3) shouldBe MotionFailureKind.INVALID_RESULT
            kind(listOf(motionSuccess("clear"))) shouldBe MotionFailureKind.WORKER_FAILED
            kind(emptyList()) shouldBe MotionFailureKind.WORKER_FAILED
            val error = """{"command":"motion-joints","status":"error","code":"KSTEP-X-004","message":"m"}"""
            kind(listOf(error), 1) shouldBe MotionFailureKind.GEOMETRY_UNAVAILABLE
            (list(emptyList(), childArgs = listOf("sleep"), timeoutMillis = 400).first as JointListResponse.Failed)
                .kind shouldBe MotionFailureKind.TIMEOUT
        }

        "a timeout and too much output end without a report".config(timeout = 60.seconds) {
            val slow = run(childArgs = listOf("sleep"), timeoutMillis = 400)
            slow.response.kind() shouldBe MotionFailureKind.TIMEOUT
            Files.exists(slow.folder) shouldBe false
            val loud = run(childArgs = listOf("flood", (McpScriptRunner.MAX_STDOUT_BYTES * 2).toString()))
            loud.response.kind() shouldBe MotionFailureKind.LIMIT_EXCEEDED
            Files.exists(loud.folder) shouldBe false
        }
    })
