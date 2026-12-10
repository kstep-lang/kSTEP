package dev.kstep.cli

import dev.kstep.mcp.ScriptRunRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** The child process behind `run_script` (ADR-0133): command line, timeout, output bound; stand-in processes, no real script. */
class McpScriptRunnerTest :
    StringSpec({
        val request = ScriptRunRequest(Path.of("/w/a.kstep.kts"), validateModel = false, out = Path.of("/t/out.step"))

        fun shell(
            script: String,
            seen: MutableList<List<String>> = mutableListOf(),
        ): (Long, Int) -> ImportWorkerSupervisor =
            { timeout, stdout ->
                ImportWorkerSupervisor(
                    timeout,
                    maxStdoutBytes = stdout,
                    start = { command ->
                        seen += command
                        ProcessBuilder("sh", "-c", script).start()
                    },
                )
            }

        "the last JSON line of the child is the result" {
            val response =
                McpScriptRunner(30_000, supervisorFactory = shell("echo noise; echo '{\"status\":\"success\"}'"))
                    .run(request)
            response.timedOut shouldBe false
            response.json!!["status"]!!.jsonPrimitive.content shouldBe "success"
            response.exitCode shouldBe 0
        }

        "the child runs the export worker with the step format, and --validate only when asked" {
            val seen = mutableListOf<List<String>>()
            McpScriptRunner(30_000, supervisorFactory = shell("echo '{}'", seen)).run(request)
            McpScriptRunner(
                30_000,
                supervisorFactory = shell("echo '{}'", seen),
            ).run(request.copy(validateModel = true))
            val plain = seen[0]
            plain shouldContain DesktopExportWorker.MAIN_CLASS
            plain.takeLast(7) shouldBe
                listOf("/w/a.kstep.kts", "--format", "step", "--out", "/t/out.step", "--output", "json")
            plain shouldNotContain "--validate"
            seen[1].last() shouldBe "--validate"
        }

        "the format of the request is passed on as the worker's --format (dxf, svg)" {
            val seen = mutableListOf<List<String>>()
            for (format in listOf("dxf", "svg")) {
                McpScriptRunner(30_000, supervisorFactory = shell("echo '{}'", seen))
                    .run(request.copy(out = Path.of("/t/out.$format"), format = format))
            }
            seen[0].takeLast(7) shouldBe
                listOf("/w/a.kstep.kts", "--format", "dxf", "--out", "/t/out.dxf", "--output", "json")
            seen[1].takeLast(7) shouldBe
                listOf("/w/a.kstep.kts", "--format", "svg", "--out", "/t/out.svg", "--output", "json")
        }

        "a child that outlives the timeout is killed and reported as timed out".config(timeout = 60.seconds) {
            val response = McpScriptRunner(400, supervisorFactory = shell("sleep 30")).run(request)
            response.timedOut shouldBe true
            response.json shouldBe null
        }

        "a child that prints more than the bound is stopped and gives no result".config(timeout = 60.seconds) {
            val response =
                McpScriptRunner(
                    30_000,
                    maxStdoutBytes = 1024,
                    supervisorFactory = shell("head -c 3000000 /dev/zero | tr '\\0' a"),
                ).run(request)
            response.json shouldBe null
            response.timedOut shouldBe false
        }

        "output that is not a JSON object gives no result" {
            val response = McpScriptRunner(30_000, supervisorFactory = shell("echo 'not json'")).run(request)
            response.json shouldBe null
        }
    })
