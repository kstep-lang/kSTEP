package dev.kstep.cli

import dev.kstep.mcp.BomFailureKind
import dev.kstep.mcp.BomRunRequest
import dev.kstep.mcp.BomRunResponse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

private const val SUCCESS = """{"command":"bill_of_materials","status":"success"}"""

private fun errorLine(code: String?) =
    """{"command":"bill_of_materials","status":"error","code":${code?.let {
        "\"$it\""
    } ?: "null"},"message":"m","details":["d"]}"""

/**
 * The judge behind `bill_of_materials` (ADR-0212), with stand-in child processes; the list file is written by the
 * injected start hook, which reads the `--out` path from the command line.
 */
class McpBomRunnerTest :
    StringSpec({
        val request = BomRunRequest(Path.of("/w/a.kstep.kts"))
        val list = """{"schema":"bill-of-materials/0"}""".toByteArray()

        class Run(
            val response: BomRunResponse,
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
            val response = McpBomRunner(timeoutMillis, factory).list(request)
            return Run(response, command, folder!!)
        }

        fun BomRunResponse.kind(): BomFailureKind = (this as BomRunResponse.Failed).kind

        "the child runs the parts list worker with the script and a private file".config(timeout = 180.seconds) {
            val result = run(listOf("noise", SUCCESS), written = list)
            result.command shouldContain McpBomWorker.MAIN_CLASS
            result.command.takeLast(3) shouldBe
                listOf(request.scriptPath.toString(), "--out", result.folder.resolve("bom.json").toString())
            (result.response as BomRunResponse.Listed).document.keys shouldBe setOf("schema")
            Files.exists(result.folder) shouldBe false
        }

        "nothing inconsistent is ever a list".config(timeout = 180.seconds) {
            val huge = ByteArray(MAX_BOM_BYTES + 1) { ' '.code.toByte() }
            val deep = "[".repeat(100_000).toByteArray()

            suspend fun expect(
                kind: BomFailureKind,
                lines: List<String>,
                exit: Int = 0,
                written: ByteArray? = list,
            ) {
                val result = run(lines, exit, written)
                result.response.kind() shouldBe kind
                Files.exists(result.folder) shouldBe false
            }
            expect(BomFailureKind.INVALID_RESULT, listOf(SUCCESS), written = null)
            expect(BomFailureKind.WORKER_FAILED, emptyList())
            expect(BomFailureKind.WORKER_FAILED, emptyList(), 3, null)
            expect(BomFailureKind.INVALID_RESULT, listOf(SUCCESS), 1)
            expect(BomFailureKind.INVALID_RESULT, listOf(errorLine("KSTEP-B-001")), 0)
            expect(BomFailureKind.INVALID_RESULT, listOf(SUCCESS), written = "{ nope".toByteArray())
            expect(BomFailureKind.INVALID_RESULT, listOf(SUCCESS), written = "[]".toByteArray())
            expect(BomFailureKind.INVALID_RESULT, listOf(SUCCESS), written = huge)
            expect(BomFailureKind.INVALID_RESULT, listOf(SUCCESS), written = deep)
            expect(BomFailureKind.WORKER_FAILED, listOf("""{"command":"verify","status":"success"}"""))
        }

        "error codes of the worker are mapped, stderr never appears".config(timeout = 180.seconds) {
            val expected =
                mapOf(
                    "KSTEP-B-001" to BomFailureKind.BOM_ERROR,
                    "KSTEP-B-002" to BomFailureKind.BOM_ERROR,
                    "KSTEP-B-003" to BomFailureKind.BOM_ERROR,
                    "KSTEP-B-004" to BomFailureKind.BOM_ERROR,
                    "KSTEP-B-005" to BomFailureKind.BOM_ERROR,
                    "KSTEP-B-006" to BomFailureKind.WORKER_FAILED,
                    "KSTEP-S-003" to BomFailureKind.SCRIPT_FAILED,
                    null to BomFailureKind.SCRIPT_FAILED,
                )
            for ((code, kind) in expected) {
                val failed = run(listOf(errorLine(code)), 1, stderr = "SECRET-STDERR").response as BomRunResponse.Failed
                failed.kind shouldBe kind
                failed.code shouldBe code
                failed.message shouldBe "m"
                failed.details shouldBe listOf("d")
                (failed.message + failed.details) shouldNotContain "SECRET"
            }
        }

        "a timeout and too much output end without a list".config(timeout = 60.seconds) {
            val slow = run(childArgs = listOf("sleep"), timeoutMillis = 400)
            slow.response.kind() shouldBe BomFailureKind.TIMEOUT
            Files.exists(slow.folder) shouldBe false
            val loud = run(childArgs = listOf("flood", (McpScriptRunner.MAX_STDOUT_BYTES * 2).toString()))
            loud.response.kind() shouldBe BomFailureKind.LIMIT_EXCEEDED
            Files.exists(loud.folder) shouldBe false
        }
    })
