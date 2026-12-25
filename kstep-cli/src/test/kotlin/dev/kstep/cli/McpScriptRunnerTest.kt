package dev.kstep.cli

import dev.kstep.mcp.ScriptRunRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

/** The child process behind `run_script` (ADR-0133): command line, timeout, output bound; stand-in processes, no real script. */
class McpScriptRunnerTest :
    StringSpec({
        val request = ScriptRunRequest(Path.of("/w/a.kstep.kts"), validateModel = false, out = Path.of("/t/out.step"))

        fun child(
            vararg childArgs: String,
            seen: MutableList<List<String>> = mutableListOf(),
        ): (Long, Int) -> ImportWorkerSupervisor =
            { timeout, stdout ->
                ImportWorkerSupervisor(
                    timeout,
                    maxStdoutBytes = stdout,
                    start = { command ->
                        seen += command
                        ProcessBuilder(
                            listOf(
                                ImportWorkerLaunch.javaExecutable(),
                                "-Xmx64m",
                                "-cp",
                                System.getProperty("java.class.path"),
                                FakeScriptChild::class.java.name,
                            ) + childArgs,
                        ).start()
                    },
                )
            }

        fun lines(
            vararg text: String,
            seen: MutableList<List<String>> = mutableListOf(),
        ) = child(
            "lines",
            *text.map { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }.toTypedArray(),
            seen = seen,
        )

        val scriptArg = request.scriptPath.toString()

        "the last JSON line of the child is the result" {
            val response =
                McpScriptRunner(30_000, supervisorFactory = lines("noise", """{"status":"success"}"""))
                    .run(request)
            response.timedOut shouldBe false
            response.json!!["status"]!!.jsonPrimitive.content shouldBe "success"
            response.exitCode shouldBe 0
        }

        "the child runs the export worker with the step format, and --validate only when asked" {
            val seen = mutableListOf<List<String>>()
            McpScriptRunner(30_000, supervisorFactory = lines("{}", seen = seen)).run(request)
            McpScriptRunner(
                30_000,
                supervisorFactory = lines("{}", seen = seen),
            ).run(request.copy(validateModel = true))
            val plain = seen[0]
            plain shouldContain DesktopExportWorker.MAIN_CLASS
            plain.takeLast(8) shouldBe
                listOf(scriptArg, "--format", "step", "--out", request.out.toString(), "--output", "json", "--measure")
            plain shouldNotContain "--validate"
            seen[1].takeLast(2) shouldBe listOf("--measure", "--validate")
        }

        "the format of the request is passed on as the worker's --format (dxf, svg)" {
            val seen = mutableListOf<List<String>>()
            for (format in listOf("dxf", "svg")) {
                McpScriptRunner(30_000, supervisorFactory = lines("{}", seen = seen))
                    .run(request.copy(out = Path.of("/t/out.$format"), format = format))
            }
            seen[0].takeLast(7) shouldBe
                listOf(scriptArg, "--format", "dxf", "--out", Path.of("/t/out.dxf").toString(), "--output", "json")
            seen[1].takeLast(7) shouldBe
                listOf(scriptArg, "--format", "svg", "--out", Path.of("/t/out.svg").toString(), "--output", "json")
        }

        "a child that outlives the timeout is killed and reported as timed out".config(timeout = 60.seconds) {
            val response = McpScriptRunner(400, supervisorFactory = child("sleep")).run(request)
            response.timedOut shouldBe true
            response.json shouldBe null
        }

        "a child that prints more than the bound is stopped and gives no result".config(timeout = 60.seconds) {
            val response =
                McpScriptRunner(
                    30_000,
                    maxStdoutBytes = 1024,
                    supervisorFactory = child("flood", "3000000"),
                ).run(request)
            response.json shouldBe null
            response.timedOut shouldBe false
        }

        "overrides travel in a file that exists at start and is gone afterwards; no value is an argument"
            .config(timeout = 60.seconds) {
                val values = (0 until 512).associate { "part.p$it" to 123456.5 + it }
                for ((timeout, stand) in listOf(30_000L to "lines", 400L to "sleep")) {
                    var command = emptyList<String>()
                    var atStart: Map<String, Double>? = null
                    var file: Path? = null
                    val factory: (Long, Int) -> ImportWorkerSupervisor = { t, stdout ->
                        ImportWorkerSupervisor(
                            t,
                            maxStdoutBytes = stdout,
                            start = { built ->
                                command = built
                                file = Path.of(built[built.indexOf("--parameters-file") + 1])
                                atStart = ParameterFile.read(file!!)
                                val args = if (stand == "sleep") listOf("sleep") else listOf("lines")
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
                    val response =
                        McpScriptRunner(timeout, supervisorFactory = factory)
                            .run(request.copy(parameters = values, partReport = true))
                    response.timedOut shouldBe (stand == "sleep")
                    atStart shouldBe values
                    Files.exists(file!!) shouldBe false
                    command.none { it.contains("123456") || it.contains("part.p") } shouldBe true
                    command.takeLast(4) shouldBe
                        listOf("--measure", "--parameters-file", file.toString(), "--part-report")
                }
            }

        "without measure there is no --measure, and --validate stays last" {
            val seen = mutableListOf<List<String>>()
            McpScriptRunner(30_000, supervisorFactory = lines("{}", seen = seen))
                .run(request.copy(measure = false, partReport = true, validateModel = true))
            seen.single() shouldNotContain "--measure"
            seen.single() shouldNotContain "--parameters-file"
            seen.single().takeLast(2) shouldBe listOf("--part-report", "--validate")
        }

        "output that is not a JSON object gives no result" {
            val response = McpScriptRunner(30_000, supervisorFactory = lines("not json")).run(request)
            response.json shouldBe null
        }
    })
