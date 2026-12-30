package dev.kstep.tests

import dev.kstep.cli.McpScriptRunner
import dev.kstep.mcp.tools.registerRunScriptTool
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StdioClientTransport
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val VALUES_JSON = "demo.kstep-values.json"
private const val VALUES_CSV = "demo.kstep-values.csv"

/** The ten tools that run a script, with the argument that names it. */
private val SCRIPT_TOOLS =
    listOf(
        "run_script" to "path",
        "list_parameters" to "script",
        "set_parameters" to "script",
        "verify" to "path",
        "bill_of_materials" to "path",
        "render" to "path",
        "drawing" to "path",
        "interference" to "path",
        "motion" to "path",
        "list_joints" to "path",
        "motion_video" to "path",
    )

/** The tools that read a STEP file. */
private val STEP_TOOLS = listOf("read_pmi", "measure", "drawing", "read_configuration")

private fun CallToolResult.everything(): String =
    content.joinToString("") { (it as? TextContent)?.text ?: it.toString() } + structuredContent.toString()

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

/**
 * ADR-0211: the real `kstep mcp` process with every `--allow-*` flag, debug logging and values files in its working
 * folder, also renamed ones. No answer and nothing on stderr may show a value. Needs no OCCT.
 */
@OptIn(ExperimentalMcpApi::class)
class McpValueLeakTest :
    StringSpec({
        val limit = 300.seconds
        val root = Files.createTempDirectory("kstep-mcp-leak").toFile().canonicalFile
        val workDir = File(root, "project").apply { mkdirs() }
        val errors = File(root, "stderr.txt")

        fun put(
            name: String,
            content: String,
        ) = File(workDir, name).writeText(content)

        fun script(body: String) =
            "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) + "\n" + body + "\n}\n"

        put(SKELETON_FILE, skeletonJson())
        put(VALUES_JSON, valuesJson())
        put(VALUES_CSV, valuesCsv('.'))
        put("json.kstep.kts", valuesJson())
        put("json.step", valuesJson())
        for ((name, decimal) in listOf("point" to '.', "comma" to ',')) {
            put("csv$name.kstep.kts", valuesCsv(decimal))
            put("csv$name.step", valuesCsv(decimal))
        }
        put("lookup.kstep.kts", script("val d = ${skeletonCall()}.value\nprintln(d)"))
        put(
            "caught.kstep.kts",
            script("try { println(${skeletonCall()}.value) } catch (e: Exception) { error(\"caught \" + e.message) }"),
        )
        put(
            "usejson.kstep.kts",
            "stepFile(fileName = \"v.step\") {\n" +
                standards("""use("demo-skel", "2026-03", "$VALUES_JSON")""") + "\n}\n",
        )
        put(
            "usecsv.kstep.kts",
            "stepFile(fileName = \"v.step\") {\n" +
                standards("""use("demo-skel", "2026-03", "$VALUES_CSV")""") + "\n}\n",
        )
        put(
            "ranged.kstep.kts",
            script("val d = ${skeletonCall()}.value\nerror(\"range 0.0..\$d\")"),
        )
        val valueFiles = listOf(VALUES_JSON, VALUES_CSV).associateWith { File(workDir, it).readText() }

        val process =
            ProcessBuilder(
                listOf(File(File(System.getProperty("java.home"), "bin"), "java").absolutePath) +
                    SHORT_LIVED_JVM_ARGS +
                    listOf(
                        "-Dorg.slf4j.simpleLogger.defaultLogLevel=debug",
                        "-cp",
                        System.getProperty("java.class.path"),
                        "dev.kstep.cli.MainKt",
                        "mcp",
                        "--allow-scripts",
                        "--allow-pmi-read",
                        "--allow-drawing",
                        "--allow-measure",
                        "--allow-render",
                        "--allow-standards-list",
                        "--allow-motion-video",
                        "--allow-configuration-read",
                    ),
            ).directory(workDir)
                .redirectError(errors)
                .start()
        val client = Client(clientInfo = Implementation(name = "leak-test", version = "test"))

        beforeSpec {
            client.connect(
                StdioClientTransport(
                    process.inputStream.asSource().buffered(),
                    process.outputStream.asSink().buffered(),
                ),
            )
        }

        afterSpec {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly().waitFor()
            root.deleteRecursively()
        }

        suspend fun call(
            tool: String,
            args: Map<String, Any?>,
        ): CallToolResult {
            val answer = client.callTool(tool, args, options = RequestOptions(timeout = 240.seconds))!!
            withClue("$tool $args\n${answer.everything()}") { requireNoValueLeak(answer.everything()) }
            return answer
        }

        var folders = 0

        fun scriptArgs(
            tool: String,
            field: String,
            file: String,
        ): Map<String, Any?> =
            mapOf(field to file) +
                when (tool) {
                    "set_parameters" -> mapOf("values" to mapOf("p.x" to 1))
                    // a folder of its own for every call, so that it is never "already there"
                    "motion_video" -> mapOf("out" to "video${folders++}", "frames" to 2)
                    else -> emptyMap()
                }

        "35 tools, no resources and no prompts".config(timeout = limit) {
            client.listTools().tools.size shouldBe 35
            client.serverCapabilities!!.resources shouldBe null
            client.serverCapabilities!!.prompts shouldBe null
        }

        "every tool with no argument and with the values file in every string field".config(timeout = limit) {
            val tools = client.listTools().tools

            fun stringFields(tool: Tool): List<String> =
                tool.inputSchema.properties
                    .orEmpty()
                    .filter { (_, schema) ->
                        (schema as? JsonObject)?.get("type")?.jsonPrimitive?.content == "string"
                    }.map { it.key }

            for (tool in tools) {
                call(tool.name, emptyMap())
                for (file in listOf(VALUES_JSON, VALUES_CSV)) {
                    val fields = stringFields(tool)
                    for (field in fields) call(tool.name, mapOf(field to file))
                    if (fields.size > 1) call(tool.name, fields.associateWith { file })
                }
            }
        }

        "a renamed JSON values file is refused by all fourteen tools that read a file".config(timeout = limit) {
            val calls =
                SCRIPT_TOOLS.map { (tool, field) -> tool to scriptArgs(tool, field, "json.kstep.kts") } +
                    STEP_TOOLS.map { it to mapOf("path" to "json.step") }
            calls.map { it.first }.distinct().size shouldBe 14
            for ((tool, args) in calls) {
                val answer = call(tool, args)
                withClue("$tool $args ${answer.everything()}") {
                    answer.isError shouldBe true
                    answer.string("errorKind") shouldBe "malformed_input"
                    answer.everything() shouldContain "values file"
                }
            }
        }

        for (name in listOf("csvpoint", "csvcomma")) {
            "a CSV values file renamed to a script shows no value ($name)".config(timeout = limit) {
                for ((tool, field) in SCRIPT_TOOLS) call(tool, scriptArgs(tool, field, "$name.kstep.kts"))
            }

            "a CSV values file renamed to a STEP file shows no value ($name)".config(timeout = limit) {
                for (tool in STEP_TOOLS) call(tool, mapOf("path" to "$name.step"))
            }
        }

        "a script that looks a value up gets none, in all eleven script tools".config(timeout = limit) {
            for ((tool, field) in SCRIPT_TOOLS) {
                val answer = call(tool, scriptArgs(tool, field, "lookup.kstep.kts"))
                // Control: the evaluation was really reached.
                if (tool == "run_script" || tool == "bill_of_materials") {
                    answer.everything() shouldContain "KSTEP-N-015"
                }
                if (tool == "verify") answer.everything() shouldContain "kstep#missingStandardValue/1"
                if (tool == "motion_video") {
                    val reached = answer.everything()
                    ("KSTEP-F-001" in reached || "KSTEP-N-015" in reached) shouldBe true
                }
                if (tool == "interference" || tool == "motion" || tool == "list_joints") {
                    // Without OCCT the script does not run; with OCCT the lookup fails with the same code.
                    val reached = answer.everything()
                    ("KSTEP-X-004" in reached || "KSTEP-N-015" in reached) shouldBe true
                }
            }
        }

        "a looked up value in a range or error text reaches no motion answer".config(timeout = limit) {
            for (tool in listOf("motion", "list_joints")) {
                val reached = call(tool, mapOf("path" to "ranged.kstep.kts")).everything()
                ("KSTEP-X-004" in reached || "KSTEP-N-015" in reached) shouldBe true
            }
        }

        "a caught lookup and use of the values file give no value".config(timeout = limit) {
            for (name in listOf("caught", "usejson", "usecsv")) {
                for ((tool, field) in SCRIPT_TOOLS.filter { it.first == "run_script" || it.first == "verify" }) {
                    call(tool, scriptArgs(tool, field, "$name.kstep.kts"))
                }
            }
        }

        "debug logging was active and stderr shows no value, the values files are unchanged".config(timeout = limit) {
            val log = errors.readText()
            log shouldContain "DEBUG"
            requireNoValueLeak(log)
            for ((name, content) in valueFiles) File(workDir, name).readText() shouldBe content
        }

        // The limit of ADR-0211, and the proof that the detector works: scripts are trusted local code. A script that
        // reads the file itself shows what it likes. In process and apart from the server above.
        "known limit: a script that reads the values file itself can show a value".config(timeout = limit) {
            val path = File(workDir, VALUES_JSON).invariantSeparatorsPath
            put(
                "reads.kstep.kts",
                "error(Regex(\"73[.]125\").find(java.io.File(\"$path\").readText())!!.value)\n",
            )
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerRunScriptTool(server, McpScriptRunner(), workDir.toPath())
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val inProcess = Client(clientInfo = Implementation(name = "leak-control", version = "test"))
            inProcess.connect(clientTransport)
            val answer =
                inProcess.callTool(
                    "run_script",
                    mapOf("path" to "reads.kstep.kts"),
                    options = RequestOptions(timeout = 240.seconds),
                )!!
            answer.everything() shouldContain SECRET_DIAMETER
        }
    })
