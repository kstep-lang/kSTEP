package dev.kstep.tests

import dev.kstep.cli.McpBomRunner
import dev.kstep.mcp.tools.registerBillOfMaterialsTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private fun CallToolResult.everything(): String =
    content.joinToString("") { (it as? TextContent)?.text ?: "" } + structuredContent.toString()

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

/** The MCP tool `bill_of_materials` (ADR-0212) with the real runner and a real child process, without OCCT. */
@OptIn(ExperimentalMcpApi::class)
class McpBomIntegrationTest :
    StringSpec({
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-mcp-bom").toFile().canonicalFile
        val cli = CliProcessRunner(workDir)
        val example = javaClass.getResource("/hello-assembly.kstep.kts")!!.readText()

        afterSpec { workDir.deleteRecursively() }

        suspend fun bom(content: String): CallToolResult {
            File(workDir, "v.kstep.kts").writeText(content)
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerBillOfMaterialsTool(server, McpBomRunner(), workDir.toPath())
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "bom-it", version = "test"))
            client.connect(clientTransport)
            return client.callTool(
                "bill_of_materials",
                mapOf("path" to "v.kstep.kts"),
                options = RequestOptions(timeout = 160.seconds),
            )!!
        }

        fun noHostPath(answer: CallToolResult) {
            val folders =
                listOf(workDir.absolutePath, System.getProperty("user.home"), System.getProperty("java.io.tmpdir"))
            for (folder in folders.map { it.trimEnd('/', '\\') }) {
                answer.everything() shouldNotContain folder
                answer.everything() shouldNotContain folder.replace("\\", "\\\\")
            }
        }

        fun noList(answer: CallToolResult) {
            answer.isError shouldBe true
            answer.structuredContent!!["bom"] shouldBe null
        }

        "the list equals the JSON of the command line and nothing is written".config(timeout = limit) {
            File(workDir, "v.kstep.kts").writeText(example)
            val before = workDir.walkTopDown().map { it.path }.toSet()
            val answer = bom(example)
            workDir.walkTopDown().map { it.path }.toSet() shouldBe before
            answer.isError shouldBe null
            answer.structuredContent!!["massComplete"]!!.jsonPrimitive.boolean shouldBe false
            val result = cli.run("bom", "v.kstep.kts", "--format", "json")
            result.exitCode shouldBe 0
            answer.structuredContent!!["bom"]!!.jsonObject shouldBe Json.parseToJsonElement(result.stdout)
            noHostPath(answer)
        }

        "a declared revision arrives as on the command line".config(timeout = limit) {
            val revised =
                example
                    .replace("\"BRK-001-F\"", "\"B\"")
                    .replace(
                        "stepFile(fileName = \"hello-assembly.step\") {",
                        "stepFile(fileName = \"hello-assembly.step\") {\n    revision(bracketDefinition)",
                    )
            val answer = bom(revised)
            answer.isError shouldBe null
            val result = cli.run("bom", "v.kstep.kts", "--format", "json")
            val expected = Json.parseToJsonElement(result.stdout)
            expected.toString() shouldContain "\"revision\":\"B\""
            answer.structuredContent!!["bom"]!!.jsonObject shouldBe expected
        }

        "a script without an assembly is bom_error KSTEP-B-001".config(timeout = limit) {
            val answer = bom("stepFile(fileName = \"n.step\") { }\n")
            noList(answer)
            answer.string("errorKind") shouldBe "bom_error"
            answer.string("code") shouldBe "KSTEP-B-001"
        }

        "script errors are script_failed without paths of this computer".config(timeout = limit) {
            val compile = bom("this is not kotlin(\n")
            noList(compile)
            compile.string("errorKind") shouldBe "script_failed"
            compile.string("code") shouldBe "KSTEP-S-001"
            compile.everything() shouldContain "line "
            val runtime = bom("error(\"no \" + java.io.File(\"x.txt\").absolutePath)\n")
            noList(runtime)
            runtime.everything() shouldContain "<path>"
            noHostPath(runtime)
        }

        "a script that ends the process never gives a list".config(timeout = limit) {
            for (end in listOf("kotlin.system.exitProcess(0)\n", "Runtime.getRuntime().halt(0)\n")) {
                noList(bom(end + example))
            }
        }

        "printing and replacing System.out do not disturb the result".config(timeout = limit) {
            val noise =
                "println(\"{\\\"command\\\":\\\"bill_of_materials\\\",\\\"status\\\":\\\"error\\\"}\")\n" +
                    "print(\"no line end\")\n" +
                    "System.setOut(java.io.PrintStream(java.io.ByteArrayOutputStream()))\n"
            val answer = bom(noise + example)
            answer.isError shouldBe null
            answer.structuredContent!!["bom"]!!.jsonObject.keys shouldBe
                setOf("schema", "assemblies", "unusedParts")
        }

        "a large assembly leaves the list out".config(timeout = limit) {
            val script =
                example.substringBefore("val bracket =") +
                    """
                    val definitions = HashMap<String, dev.kstep.generated.ap242v1.ProductDefinition>()
                    fun definition(id: String, label: String) =
                        definitions.getOrPut(id) {
                            val item = product(id) { name = label; frameOfReference = setOf(prodCtx) }.getOrThrow()
                            val formation = productDefinitionFormation(id + "-F") { ofProduct = item }.getOrThrow()
                            productDefinition(id + "-D") {
                                this.formation = formation
                                frameOfReference = defCtx
                            }.getOrThrow()
                        }
                    stepFile(fileName = "big.step") {
                        val screw = definition("SCREW", "n".repeat(250))
                        repeat(100) { i ->
                            val sub = definition("SUB-" + i, "s".repeat(250))
                            for ((id, parent, child) in listOf(
                                Triple("t" + i, definition("TOP", "top"), sub),
                                Triple("s" + i, sub, screw),
                            )) {
                                root(nextAssemblyUsageOccurrence(id) {
                                    name = id
                                    relatingProductDefinition = parent
                                    relatedProductDefinition = child
                                }.getOrThrow())
                            }
                        }
                    }
                    """.trimIndent()
            val answer = bom(script)
            answer.isError shouldBe null
            answer.structuredContent!!["itemsOmitted"]!!.jsonPrimitive.boolean shouldBe true
            answer.string("omittedReason") shouldBe "too_large"
            answer.string("lineCount") shouldBe "201"
            answer.structuredContent!!["bom"] shouldBe null
        }
    })
