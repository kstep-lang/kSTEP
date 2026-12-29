package dev.kstep.tests

import dev.kstep.cli.McpScriptRunner
import dev.kstep.mcp.DrawingRunResponse
import dev.kstep.mcp.DrawingRunner
import dev.kstep.mcp.EntityStore
import dev.kstep.mcp.McpCapabilities
import dev.kstep.mcp.MeasureResponse
import dev.kstep.mcp.PmiReadResponse
import dev.kstep.mcp.RenderRunResponse
import dev.kstep.mcp.ScriptRunRequest
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import dev.kstep.mcp.buildServer
import dev.kstep.mcp.tools.registerParameterTools
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

private class ParamRunner(
    var response: ScriptRunResponse = ScriptRunResponse(null),
    var fail: Boolean = false,
    var pause: Long = 0,
) : ScriptRunner {
    val requests = mutableListOf<ScriptRunRequest>()
    var folderExisted = false
    var running = 0
    var mostRunning = 0

    override suspend fun run(request: ScriptRunRequest): ScriptRunResponse {
        requests += request
        folderExisted = Files.isDirectory(request.out.parent)
        running++
        mostRunning = maxOf(mostRunning, running)
        if (pause > 0) delay(pause)
        running--
        if (fail) error("runner boom")
        return response
    }
}

@OptIn(ExperimentalMcpApi::class)
private suspend fun connect(server: Server): Client {
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "parameter-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private fun parameterServer(
    runner: ScriptRunner,
    root: Path,
): Server {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerParameterTools(server, runner, root)
    return server
}

/** One `set_parameters` call as raw JSON-RPC lines through the stdio transport; returns the answer line. */
private suspend fun overStdio(
    server: Server,
    values: String,
): String {
    val toServer = PipedOutputStream()
    val serverInput = PipedInputStream(toServer, PIPE_BYTES)
    val fromServer = PipedInputStream(PIPE_BYTES)
    val serverOutput = PipedOutputStream(fromServer)
    server.createSession(
        StdioServerTransport(serverInput.asSource().buffered(), serverOutput.asSink().buffered()),
    )
    val lines =
        listOf(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",""" +
                """"capabilities":{},"clientInfo":{"name":"wire","version":"1"}}}""",
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"set_parameters",""" +
                """"arguments":{"script":"a.kstep.kts","values":$values}}}""",
        )
    toServer.write(lines.joinToString("") { "$it\n" }.toByteArray(Charsets.UTF_8))
    toServer.flush()
    return withContext(Dispatchers.IO) {
        val reader = fromServer.bufferedReader(Charsets.UTF_8)
        generateSequence { reader.readLine() }.first { "\"id\":2" in it }
    }.also { toServer.close() }
}

private const val PIPE_BYTES = 1 shl 20

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.field(name: String): String? = structuredContent?.get(name)?.jsonPrimitive?.content

private fun CallToolResult.number(name: String): Int = structuredContent!![name]!!.jsonPrimitive.int

private fun CallToolResult.encodedSize(): Int =
    structuredContent.toString().toByteArray().size +
        kotlinx.serialization.json
            .JsonPrimitive(text())
            .toString()
            .toByteArray()
            .size

private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

private fun quoted(text: String): String =
    kotlinx.serialization.json
        .JsonPrimitive(text)
        .toString()

private fun param(
    name: String,
    value: String = "80.0",
    overridden: Boolean = false,
    type: String = "double",
): String =
    """{"name":"$name","type":"$type","value":$value,"default":80.0,"min":10.0,"max":200.0,"unit":"mm",
    "overridden":$overridden}"""

private fun part(
    id: String,
    parameters: List<String>,
    features: List<String> = emptyList(),
): String =
    """{"id":${quoted(id)},"name":"plate","parameters":[${parameters.joinToString(",")}],
    "features":[${features.joinToString(",")}]}"""

private fun success(
    vararg parts: String,
    extra: String = "",
): ScriptRunResponse =
    ScriptRunResponse(
        parse(
            """{"status":"success","shapeCount":1,"sketchCount":0,"curveCount":0,$extra
            "partReport":{"parts":[${parts.joinToString(",")}],"partsOmitted":0,"featuresOmitted":0}}""",
        ),
    )

private fun workerError(
    code: String,
    message: String,
    parameter: String?,
): ScriptRunResponse {
    val extra = parameter?.let { ""","parameter":${quoted(it)}""" }.orEmpty()
    return ScriptRunResponse(
        parse(
            """{"status":"error","errorKind":"runtime_error","code":${quoted(
                code,
            )},"message":${quoted(message)}$extra}""",
        ),
        exitCode = 1,
    )
}

/** `list_parameters` and `set_parameters` (ADR-0193) against a fake runner, and the real worker as far as it needs no geometry. */
@OptIn(ExperimentalMcpApi::class)
class McpPartParametersTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-params").toRealPath()
        val source = "// a script\n"
        val script = Files.writeString(root.resolve("a.kstep.kts"), source)
        Files.createDirectories(root.resolve("dir.kstep.kts"))
        val outside = Files.createTempDirectory("kstep-mcp-params-outside").toRealPath()
        val outsideScript = Files.writeString(outside.resolve("evil.kstep.kts"), "// evil")
        val linked = runCatching { Files.createSymbolicLink(root.resolve("link.kstep.kts"), outsideScript) }.isSuccess
        val limit = 60.seconds

        suspend fun call(
            runner: ScriptRunner,
            tool: String,
            arguments: String,
        ): CallToolResult = connect(parameterServer(runner, root)).callTool(tool, parse(arguments))!!

        suspend fun set(
            runner: ScriptRunner,
            values: String,
        ) = call(runner, "set_parameters", """{"script":"a.kstep.kts","values":$values}""")

        suspend fun list(runner: ScriptRunner) = call(runner, "list_parameters", """{"script":"a.kstep.kts"}""")

        "without the script runner neither tool exists, and calling one fails".config(timeout = limit) {
            val client = connect(buildServer())
            val names = client.listTools().tools.map { it.name }
            names shouldNotContain "list_parameters"
            names shouldNotContain "set_parameters"
            val result = client.callTool("set_parameters", parse("""{"script":"a.kstep.kts"}"""))
            result?.isError shouldBe true
        }

        "the script runner adds both tools; no other capability does".config(timeout = limit) {
            val with = connect(buildServer(scriptRunner = ParamRunner())).listTools().tools
            for (name in listOf("list_parameters", "set_parameters")) {
                val description = with.single { it.name == name }.description!!
                description shouldStartWith "Executes the script as local code with your user rights."
                description shouldContain "Experimental until 1.0"
                description shouldContain "Use only scripts you trust"
            }
            val others =
                McpCapabilities(
                    pmiReader = { PmiReadResponse(null) },
                    drawingRunner = DrawingRunner { DrawingRunResponse(null, null) },
                    measureReader = { MeasureResponse(null) },
                    renderRunner = { RenderRunResponse(null, null) },
                )
            val names = connect(buildServer(EntityStore(), others)).listTools().tools.map { it.name }
            names shouldNotContain "list_parameters"
            names shouldNotContain "set_parameters"
            names shouldContain "render"
        }

        "list_parameters lists parts, parameters and features".config(timeout = limit) {
            val runner =
                ParamRunner(
                    success(
                        part(
                            "PLT-001",
                            listOf(param("width")),
                            listOf("""{"name":"bore","index":1,"outcome":"ok"}"""),
                        ),
                    ),
                )
            val result = list(runner)
            result.isError shouldBe null
            result.field("status") shouldBe "ok"
            result.field("experimental") shouldBe "true"
            result.field("truncated") shouldBe "false"
            result.number("partCount") shouldBe 1
            result.number("parameterCount") shouldBe 1
            result.number("featureCount") shouldBe 1
            val p =
                result.structuredContent!!["parts"]!!
                    .jsonArray[0]
                    .jsonObject["parameters"]!!
                    .jsonArray[0]
                    .jsonObject
            p["key"]!!.jsonPrimitive.content shouldBe "PLT-001.width"
            result.text() shouldContain "PLT-001.width = 80.0 (range 10.0..200.0)"
            val request = runner.requests.single()
            request.scriptPath shouldBe script
            request.measure shouldBe false
            request.partReport shouldBe true
            request.parameters shouldBe emptyMap()
            request.format shouldBe "step"
            runner.folderExisted shouldBe true
            Files.exists(request.out.parent) shouldBe false
        }

        // ADR-0203.
        "a hostile standard field is rebuilt or marked omitted, never dropped".config(timeout = limit) {
            val good =
                """{"package":"demo-values","edition":"2026-03","sha256":"${"a".repeat(64)}","table":"demo-holes",""" +
                    """"row":{"size":"A1"},"column":"diameter","value":12.5,"unit":"mm","applies":true,""" +
                    """"openPoints":[],"extra":"SECRET"}"""

            fun entry(
                name: String,
                standard: String,
                deviates: String = "false",
            ) = """{"name":"$name","type":"double","value":13.0,"default":12.5,"min":null,"max":null,""" +
                """"unit":"mm","overridden":true,"standard":$standard,"deviates":$deviates}"""

            val cases =
                mapOf(
                    "good" to entry("good", good),
                    "text" to entry("text", "\"nonsense\""),
                    "nan" to entry("nan", good.replace("12.5", "\"NaN\""), "true"),
                    "unit" to entry("unit", good.replace("\"mm\"", "\"furlong\"")),
                    "long" to entry("long", good.replace("demo-values", "p".repeat(500))),
                    "rows" to
                        entry(
                            "rows",
                            good.replace("""{"size":"A1"}""", """{"a":"1","b":"2","c":"3","d":"4","e":"5"}"""),
                        ),
                )
            val answer = list(ParamRunner(success(part("A", cases.values.toList()))))
            answer.isError shouldBe null
            val parameters =
                answer.structuredContent!!["parts"]!!
                    .jsonArray
                    .single()
                    .jsonObject["parameters"]!!
                    .jsonArray
                    .map { it.jsonObject }
                    .associateBy { it["name"]!!.jsonPrimitive.content }
            parameters.keys shouldBe cases.keys
            // The worker said false, the values differ: computed here.
            parameters.getValue("good")["deviates"]!!.jsonPrimitive.content shouldBe "true"
            answer.text() shouldContain "standard 12.5 mm from demo-values@2026-03#demo-holes DEVIATES"
            for (name in listOf("text", "nan", "unit", "rows")) {
                withClue(name) {
                    parameters
                        .getValue(name)["standard"]!!
                        .jsonObject["omitted"]!!
                        .jsonPrimitive.content shouldBe
                        "true"
                }
            }
            parameters.getValue("nan")["deviates"]!!.jsonPrimitive.content shouldBe "true"
            parameters
                .getValue("long")["standard"]!!
                .jsonObject["package"]!!
                .jsonPrimitive.content.length shouldBe 64
            answer.structuredContent.toString() shouldNotContain "SECRET"
        }

        "a script without parts is a success".config(timeout = limit) {
            val result = list(ParamRunner(success()))
            result.isError shouldBe null
            result.structuredContent!!["parts"]!!.jsonArray.size shouldBe 0
            result.text() shouldContain "no parameters declared"
        }

        "the throw-away folder is removed when the runner throws".config(timeout = limit) {
            val runner = ParamRunner(fail = true)
            list(runner).field("errorKind") shouldBe "internal_error"
            Files.exists(
                runner.requests
                    .single()
                    .out.parent,
            ) shouldBe false
        }

        "set_parameters reports the changes and the measurements and leaves the script alone".config(timeout = limit) {
            val extra =
                """"measurements":{"available":true,"shapes":[],"shapesTruncated":false,"totals":{"volume":5.5,
                "area":1.0,"allValid":true}},"""
            val runner =
                ParamRunner(success(part("PLT-001", listOf(param("width", "120.0", true))), extra = extra))
            val result = set(runner, """{"PLT-001.width":120}""")
            result.isError shouldBe null
            val changed =
                result.structuredContent!!["changed"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            changed["key"]!!.jsonPrimitive.content shouldBe "PLT-001.width"
            changed["value"]!!.jsonPrimitive.content shouldBe "120.0"
            changed["default"]!!.jsonPrimitive.content shouldBe "80.0"
            result.structuredContent!!["measurements"]!!
                .jsonObject["totals"]!!
                .jsonObject["volume"]!!
                .jsonPrimitive.content shouldBe "5.5"
            result.number("shapeCount") shouldBe 1
            result.structuredContent!!["written"] shouldBe JsonNull
            val request = runner.requests.single()
            request.parameters shouldBe mapOf("PLT-001.width" to 120.0)
            request.measure shouldBe true
            request.partReport shouldBe true
            Files.exists(request.out.parent) shouldBe false
            Files.readString(script) shouldBe source
        }

        "malformed values are refused before anything runs".config(timeout = limit) {
            val runner = ParamRunner()
            for (arguments in listOf(
                """{"script":"a.kstep.kts"}""",
                """{"script":"a.kstep.kts","values":null}""",
                """{"script":"a.kstep.kts","values":[1]}""",
                """{"script":"a.kstep.kts","values":"x"}""",
                """{"script":"a.kstep.kts","values":{}}""",
            )) {
                withClue(arguments) {
                    call(runner, "set_parameters", arguments).field("errorKind") shouldBe "malformed_input"
                }
            }
            runner.requests.size shouldBe 0
        }

        "a value that is not a finite JSON number is KSTEP-P-002".config(timeout = limit) {
            val runner = ParamRunner()
            val literals = listOf("\"1\"", "true", "null", "{}", "[1]")
            for (literal in literals) {
                withClue(literal) {
                    val result = set(runner, """{"z.b":1,"a.b":$literal}""")
                    result.field("code") shouldBe "KSTEP-P-002"
                    result.field("errorKind") shouldBe "parameter_error"
                    result.field("parameter") shouldBe "a.b"
                }
            }
            runner.requests.size shouldBe 0
        }

        // The client of the SDK cannot send these, so they go over the wire as another client could. The SDK or the
        // tool refuses them; either way nothing runs. (The SDK rewrites long finite literals before the tool sees them.)
        "a number that is not finite never reaches the runner".config(timeout = limit) {
            val runner = ParamRunner()
            for (literal in listOf("1e999", "-1e999", "NaN", "Infinity")) {
                withClue(literal) {
                    val answer = overStdio(parameterServer(runner, root), """{"a.b":$literal}""")
                    answer shouldContain "error"
                }
            }
            runner.requests.size shouldBe 0
        }

        "count and key length are bounded: 512 and 265 pass, 513 and 266 do not".config(timeout = limit) {
            fun values(count: Int) = (0 until count).joinToString(",", "{", "}") { "\"a.p$it\":1" }
            val runner = ParamRunner()
            set(runner, values(512))
            runner.requests.size shouldBe 1
            val tooMany = set(runner, values(513))
            tooMany.field("code") shouldBe "KSTEP-P-004"
            tooMany.structuredContent!!["parameter"] shouldBe JsonNull
            set(runner, """{"${"k".repeat(265)}":1}""")
            runner.requests.size shouldBe 2
            val tooLong = set(runner, """{"${"k".repeat(266)}":1}""")
            tooLong.field("code") shouldBe "KSTEP-P-004"
            tooLong.field("parameter")!!.length shouldBe 265
            runner.requests.size shouldBe 2
        }

        "each KSTEP-P code of the worker is reported with code, message and parameter".config(timeout = limit) {
            val codes =
                (1..7).map { "KSTEP-P-00$it" } +
                    listOf("KSTEP-P-010", "KSTEP-P-013", "KSTEP-P-018", "KSTEP-P-019", "KSTEP-P-020") +
                    listOf("KSTEP-P-021", "KSTEP-P-022", "KSTEP-P-023", "KSTEP-P-024")
            for (code in codes) {
                withClue(code) {
                    val dirty = "[$code] bad \u2028\u202e value\n\tat dev.kstep.X(X.kt:12)"
                    val result = set(ParamRunner(workerError(code, dirty, "a.b\u202e")), """{"a.b":1}""")
                    result.isError shouldBe true
                    result.field("code") shouldBe code
                    result.field("errorKind") shouldBe
                        if (code.takeLast(3).toInt() < 10) "parameter_error" else "part_error"
                    result.field("parameter") shouldBe "a.b?"
                    val message = result.field("message")!!
                    message.all { it in ' '..'~' } shouldBe true
                    message shouldNotContain "X.kt"
                    result.text() shouldStartWith "set_parameters failed ("
                    result.text().all { it in ' '..'~' } shouldBe true
                }
            }
            val listed = list(ParamRunner(workerError("KSTEP-P-005", "twice", null)))
            listed.text() shouldStartWith "list_parameters failed (parameter_error KSTEP-P-005)"
            listed.structuredContent!!["parameter"] shouldBe JsonNull
        }

        "a forged or foreign code, a script failure and a failed expectation keep the run_script kinds"
            .config(timeout = limit) {
                for (code in listOf("KSTEP-P-1", "KSTEP-P-001x", "KSTEP-P-099", "KSTEP-S-003")) {
                    val result = list(ParamRunner(workerError(code, "boom", "a.b")))
                    result.field("errorKind") shouldBe "script_failed"
                    result.text() shouldStartWith "list_parameters failed (script_failed)"
                }
                list(ParamRunner(workerError("KSTEP-S-020", "off", null))).field("errorKind") shouldBe
                    "expectation_failed"
                list(ParamRunner(ScriptRunResponse(null, timedOut = true))).field("errorKind") shouldBe "timeout"
                list(ParamRunner(ScriptRunResponse(null, exitCode = 3))).field("errorKind") shouldBe "script_failed"
            }

        "paths outside the folder, links, folders and wrong types are refused".config(timeout = limit) {
            val runner = ParamRunner()
            val paths =
                listOf(
                    "../evil.kstep.kts",
                    outsideScript.toString(),
                    "dir.kstep.kts",
                    "a.txt",
                    "A.KSTEP.KTS",
                    "a\u0001.kstep.kts",
                    "missing.kstep.kts",
                ) + if (linked) listOf("link.kstep.kts") else emptyList()
            for (path in paths) {
                for (tool in listOf("list_parameters", "set_parameters")) {
                    val extra = if (tool == "set_parameters") ""","values":{"a.b":1}""" else ""
                    withClue("$tool $path") {
                        call(runner, tool, """{"script":${quoted(path)}$extra}""").field("errorKind") shouldBe
                            "malformed_input"
                    }
                }
            }
            for (arguments in listOf(
                "{}",
                """{"script":1}""",
                """{"path":"a.kstep.kts"}""",
                """{"script":"a.kstep.kts","out":"x.step"}""",
                """{"script":"a.kstep.kts","values":{"a.b":1}}""",
            )) {
                withClue(arguments) {
                    call(runner, "list_parameters", arguments).field("errorKind") shouldBe "malformed_input"
                }
            }
            runner.requests.size shouldBe 0
        }

        "an answer under the limit has no truncation note".config(timeout = limit) {
            val result = list(ParamRunner(success(part("P", (1..64).map { param("w$it") }))))
            result.field("truncated") shouldBe "false"
            result.structuredContent!!.containsKey("truncation") shouldBe false
            result.text() shouldContain "... and 44 more"
        }

        "a big answer is cut to 64 KiB and says what is missing".config(timeout = limit) {
            val features = (1..64).map { """{"name":"f$it","index":$it,"outcome":"ok"}""" }
            val parts =
                (1..8).map { p ->
                    part("$p" + "\u00e4".repeat(199), (1..64).map { param("w$it", "1.0", true) }, features)
                }
            val values = (1..8).flatMap { p -> (1..64).map { "\"$p${"\u00e4".repeat(199)}.w$it\":1" } }
            val listed = list(ParamRunner(success(*parts.toTypedArray())))
            val changed = set(ParamRunner(success(*parts.toTypedArray())), values.joinToString(",", "{", "}"))
            for (result in listOf(listed, changed)) {
                result.isError shouldBe null
                (result.encodedSize() <= 64 * 1024) shouldBe true
                result.field("truncated") shouldBe "true"
                result.number("partCount") shouldBe 8
                result.number("parameterCount") shouldBe 512
                result.number("featureCount") shouldBe 512
                val shown = result.structuredContent!!["parts"]!!.jsonArray.map { it.jsonObject }
                val truncation = result.structuredContent!!["truncation"]!!.jsonObject

                fun omitted(name: String) = truncation[name]!!.jsonPrimitive.int
                shown.size + omitted("partsOmitted") shouldBe 8
                shown.sumOf { it["parameters"]!!.jsonArray.size } + omitted("parametersOmitted") shouldBe 512
                shown.sumOf { it["features"]!!.jsonArray.size } + omitted("featuresOmitted") shouldBe 512
                result.text() shouldContain truncation["message"]!!.jsonPrimitive.content
            }
            val truncation = changed.structuredContent!!["truncation"]!!.jsonObject
            changed.structuredContent!!["changed"]!!.jsonArray.size +
                truncation["changedOmitted"]!!.jsonPrimitive.int shouldBe 512
            // changed values come first: nothing else fits while some of them are left out
            truncation["parametersOmitted"]!!.jsonPrimitive.int shouldBe 512
            truncation["featuresOmitted"]!!.jsonPrimitive.int shouldBe 512
        }

        "cut sketches of the run part set truncated".config(timeout = limit) {
            val sketches =
                (1..200).joinToString(",", "\"sketches\":[", "],") {
                    """{"name":"${"s".repeat(200)}","status":"ok","degreesOfFreedom":0,"curveCount":1}"""
                }
            val runner = ParamRunner(success(part("P", listOf(param("w", "1.0", true))), extra = sketches))
            val result = set(runner, """{"P.w":1}""")
            result.field("truncated") shouldBe "true"
            result.text() shouldContain "sketches"
            (result.encodedSize() <= 64 * 1024) shouldBe true
        }

        "hostile worker documents are rebuilt or refused".config(timeout = limit) {
            list(ParamRunner(ScriptRunResponse(parse("""{"status":"success"}""")))).field("errorKind") shouldBe
                "invalid_result"
            for (report in listOf("1", "[]", """{"parts":1}""")) {
                val response = ScriptRunResponse(parse("""{"status":"success","partReport":$report}"""))
                withClue(report) { list(ParamRunner(response)).field("errorKind") shouldBe "invalid_result" }
            }
            val odd =
                part(
                    "P\u202e",
                    listOf(
                        param("ok"),
                        param("nan", "\"NaN\""),
                        param("1bad"),
                        param("kind", type = "string"),
                        param("half", "1.5", type = "int"),
                        """7""",
                    ),
                    listOf("""{"name":"f","index":"1","outcome":"ok"}""", """{"name":"g","index":1,"outcome":"??"}"""),
                ).replace("\"name\":\"plate\"", "\"name\":\"plate\",\"secret\":\"x\"")
            val result = list(ParamRunner(success(odd)))
            result.structuredContent.toString() shouldNotContain "secret"
            result.number("parameterCount") shouldBe 1
            result.number("featureCount") shouldBe 2
            result.text().all { it == '\n' || it in ' '..'~' } shouldBe true

            val many = list(ParamRunner(success(*Array(10_000) { part("p$it", emptyList()) })))
            many.number("partCount") shouldBe 10_000
            (many.encodedSize() <= 64 * 1024) shouldBe true
        }

        "material and mass of a worker are rebuilt and never zero".config(timeout = limit) {
            fun withMass(extra: String) =
                part("P", emptyList()).replace("\"name\":\"plate\"", "\"name\":\"plate\",$extra")

            suspend fun shown(extra: String): JsonObject {
                val result = list(ParamRunner(success(withMass(extra))))
                result.isError shouldBe null
                return result.structuredContent!!["parts"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            }
            val steel = """"material":{"name":"Steel","densityKgPerM3":7850,"inStep":true,"secret":"x"}"""

            val good = shown("""$steel,"massKg":0.3925,"massUnavailable":null""")
            good["material"]!!.jsonObject.keys shouldBe setOf("name", "densityKgPerM3", "inStep")
            good["material"]!!.jsonObject["inStep"]!!.jsonPrimitive.content shouldBe "false"
            good["massKg"]!!.jsonPrimitive.content shouldBe "0.3925"
            good["massUnavailable"] shouldBe JsonNull

            for (mass in listOf("0", "-1", "\"1\"", "1e999", "null", "[1]")) {
                withClue(mass) {
                    val bad = shown("""$steel,"massKg":$mass""")
                    bad["massKg"] shouldBe JsonNull
                    bad["massUnavailable"]!!.jsonPrimitive.content shouldBe "unknown"
                }
            }
            for (material in listOf(
                "1",
                "{}",
                """{"name":"  ","densityKgPerM3":7850}""",
                """{"name":"a","densityKgPerM3":0.5}""",
                """{"name":"a","densityKgPerM3":25001}""",
                """{"name":"a","densityKgPerM3":"7850"}""",
                """{"name":5,"densityKgPerM3":7850}""",
            )) {
                withClue(material) {
                    val bad = shown(""""material":$material,"massKg":5""")
                    bad["material"] shouldBe JsonNull
                    bad["massKg"] shouldBe JsonNull
                    bad["massUnavailable"]!!.jsonPrimitive.content shouldBe "unknown"
                }
            }
            shown(""""massKg":5""")["massKg"] shouldBe JsonNull
            shown(""""massKg":5""")["massUnavailable"]!!.jsonPrimitive.content shouldBe "no_material"
            shown("""$steel,"massUnavailable":"no_solid"""")["massUnavailable"]!!
                .jsonPrimitive.content shouldBe "no_solid"
            shown("""$steel,"massUnavailable":"rm -rf /"""")["massUnavailable"]!!
                .jsonPrimitive.content shouldBe "unknown"

            val dirty = "\\u0001\\u202e" + "n".repeat(500)
            val result =
                list(ParamRunner(success(withMass(""""material":{"name":"$dirty","densityKgPerM3":1},"massKg":2"""))))
            val name =
                result.structuredContent!!["parts"]!!
                    .jsonArray
                    .single()
                    .jsonObject["material"]!!
                    .jsonObject["name"]!!
                    .jsonPrimitive.content
            name.length shouldBe 128
            name.none { it.isISOControl() } shouldBe true
            result.text().all { it == '\n' || it in ' '..'~' } shouldBe true
            result.text() shouldContain "mass 2.0 kg"
        }

        "64 parts with long non-ASCII materials stay within 64 KiB".config(timeout = limit) {
            val wide = "\u00e4"
            val parts =
                (1..64).map { p ->
                    part("$p" + wide.repeat(197), emptyList()).replace(
                        "\"name\":\"plate\"",
                        "\"name\":\"${wide.repeat(256)}\",\"material\":" +
                            "{\"name\":\"${wide.repeat(128)}\",\"densityKgPerM3\":7850},\"massKg\":1.5",
                    )
                }
            val result = list(ParamRunner(success(*parts.toTypedArray())))
            result.isError shouldBe null
            (result.encodedSize() <= 64 * 1024) shouldBe true
            result.field("truncated") shouldBe "true"
            val shown = result.structuredContent!!["parts"]!!.jsonArray.size
            val omitted =
                result.structuredContent!!["truncation"]!!
                    .jsonObject["partsOmitted"]!!
                    .jsonPrimitive.int
            shown + omitted shouldBe 64
            result.text() shouldContain "... and 44 more with a material"
        }

        "a value the worker does not confirm is never a success".config(timeout = limit) {
            for (response in listOf(
                success(part("P", listOf(param("w", "1.0", false)))),
                success(part("P", listOf(param("other", "1.0", true)))),
                success(),
                ScriptRunResponse(parse("""{"status":"success"}""")),
            )) {
                val result = set(ParamRunner(response), """{"P.w":1}""")
                result.isError shouldBe true
                result.field("errorKind") shouldBe "invalid_result"
            }
        }

        "two calls of the server run one after the other".config(timeout = limit) {
            val runner = ParamRunner(success(), pause = 200)
            val client = connect(buildServer(scriptRunner = runner))
            val cwdScript =
                Files.createTempFile(Path.of("").toRealPath(), "params-", ".kstep.kts")
            try {
                val arguments = parse("""{"script":${quoted(cwdScript.fileName.toString())}}""")
                coroutineScope {
                    listOf("list_parameters", "list_parameters")
                        .map { async { client.callTool(it, arguments) } }
                        .awaitAll()
                }
                runner.requests.size shouldBe 2
                runner.mostRunning shouldBe 1
            } finally {
                Files.delete(cwdScript)
            }
        }

        "the repeated limits and codes match the script host".config(timeout = limit) {
            fun code(values: Map<String, Double>): String? {
                val outcome = KStepScriptHost.eval("""stepFile("x.step") { }""", "c.kstep.kts", values)
                return outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>().code
            }
            KStepPartCodes.PARAMETER_TYPE shouldBe "KSTEP-P-002"
            KStepPartCodes.PARAMETER_LIMIT shouldBe "KSTEP-P-004"
            code((0 until 513).associate { "a.p$it" to 1.0 }) shouldBe KStepPartCodes.PARAMETER_LIMIT
            code((0 until 512).associate { "a.p$it" to 1.0 }) shouldBe KStepPartCodes.UNKNOWN_PARAMETER
            code(mapOf("a".repeat(200) + "." + "b".repeat(64) to 1.0)) shouldBe KStepPartCodes.UNKNOWN_PARAMETER
            code(mapOf("a".repeat(200) + "." + "b".repeat(65) to 1.0)) shouldBe KStepPartCodes.PARAMETER_LIMIT
        }

        "the real worker receives the value and reports the host codes".config(timeout = 180.seconds) {
            Files.writeString(
                root.resolve("real.kstep.kts"),
                """
                stepFile(fileName = "x.step") {
                    part("PLT-001", "plate") {
                        val width by param(80.0, range = 10.0..200.0)
                        error("width=${'$'}width")
                    }
                }
                """.trimIndent(),
            )
            Files.writeString(root.resolve("empty.kstep.kts"), """stepFile(fileName = "x.step") { }""")

            suspend fun real(
                file: String,
                values: String,
            ) = call(McpScriptRunner(), "set_parameters", """{"script":"$file","values":$values}""")

            real("real.kstep.kts", """{"PLT-001.width":123.5}""").field("message")!! shouldContain "width=123.5"
            val unknown = real("empty.kstep.kts", """{"PLT-001.width":1}""")
            unknown.field("code") shouldBe KStepPartCodes.UNKNOWN_PARAMETER
            unknown.field("parameter") shouldBe "PLT-001.width"
            val malformed = real("empty.kstep.kts", """{"nodot":1}""")
            malformed.field("code") shouldBe KStepPartCodes.PARAMETER_KEY
            malformed.field("parameter") shouldBe "nodot"
        }
    })
