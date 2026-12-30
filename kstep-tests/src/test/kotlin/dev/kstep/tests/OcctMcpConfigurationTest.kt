package dev.kstep.tests

import dev.kstep.cli.ImportWorkerSupervisor
import dev.kstep.cli.McpConfigurationDataReader
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.ConfigurationReadRequest
import dev.kstep.mcp.tools.registerReadConfigurationTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val CALLS =
    """val cr = changeRequest(
           "CR-1", "Flansch", listOf(plate, slider),
           ChangeRequester("p-1", "Werk Ü", "Müller", "Jörg"),
       )
       changeOrder("CO-1", listOf(cr), "order")"""

private const val EXTRAS =
    """effectivity(uPlate, "E-1")
       val family = productConcept("PC-1", "Pumps", "industrial")
       configurationItem(family, "CI-1", "A", listOf(plate))
       part("EXTRA", "extra") {
           revision("B", status = RevisionStatus.APPROVED,
               approver = RevisionApprover("p-1", "Werk Ü", "approver", "Müller", "Jörg"))
           result(OcctKernel.makeBox(5.0, 5.0, 5.0))
       }
       place(uSlider, translation = vec(0.0, 0.0, 10.0))"""

/** `read_configuration` with the real worker (ADR-0240), compared with `kstep import` on the same file. */
@OptIn(ExperimentalMcpApi::class)
class OcctMcpConfigurationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-mcp-config-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)

        afterSpec { workDir.deleteRecursively() }

        suspend fun call(
            reader: McpConfigurationDataReader,
            vararg args: Pair<String, Any?>,
        ): CallToolResult {
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerReadConfigurationTool(server, reader, workDir.toPath())
            val client = Client(clientInfo = Implementation(name = "config-occt-test", version = "test"))
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            client.connect(clientTransport)
            return client.callTool("read_configuration", args.toMap(), options = RequestOptions(timeout = limit))!!
        }

        fun export(
            name: String,
            script: String,
        ): File {
            File(workDir, "$name.kstep.kts").writeText(script)
            val result = runner.run("export", "$name.kstep.kts", "--out", "$name.step")
            result.exitCode shouldBe 0
            return File(workDir, "$name.step")
        }

        fun importDocument(name: String): JsonObject {
            val result = runner.run("import", "$name.step", "--output", "json")
            result.exitCode shouldBe 0
            return Json.parseToJsonElement(result.stdout.trim()).jsonObject
        }

        fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

        "every block and assignment equals the one of kstep import".config(enabled = available, timeout = limit) {
            export("config", changeScript(CALLS, EXTRAS))
            val imported = importDocument("config")
            val answer = call(McpConfigurationDataReader(), "path" to "config.step")
            answer.isError shouldBe null
            val data = answer.structuredContent!!
            data.str("stated") shouldBe "true"
            for (key in listOf("revisions", "effectivities")) data[key] shouldBe imported[key]
            data["configurations"] shouldBe imported["configurations"]
            data["changes"] shouldBe imported["changes"]
            val parts = imported.getValue("parts").jsonArray + imported.getValue("assemblies").jsonArray
            val stated = parts.map { it.jsonObject }.filter { it["revision"].toString() != "null" }
            val items = data.getValue("items").jsonArray.map { it.jsonObject }
            items.map { it["revision"] } shouldBe stated.map { it["revision"] }
            items.map { it["productId"] } shouldBe stated.map { it["productId"] }
            val components =
                imported
                    .getValue("assemblies")
                    .jsonArray
                    .flatMap { it.jsonObject.getValue("components").jsonArray }
                    .map { it.jsonObject }
                    .filter { "effectivity" in it }
            val usages = data.getValue("usages").jsonArray.map { it.jsonObject }
            usages.size shouldNotBe 0
            usages.map { it["effectivity"] } shouldBe components.map { it["effectivity"] }
            usages.map { it["usageId"] } shouldBe components.map { it["usageId"] }

            val one = call(McpConfigurationDataReader(), "path" to "config.step", "productId" to "EXTRA")
            one.structuredContent!!.str("productMatched") shouldBe "true"
            one.structuredContent!!.str("statedForProduct") shouldBe "true"
        }

        "a file without configuration data states none".config(enabled = available, timeout = limit) {
            export("plain", changeScript(""))
            val data = call(McpConfigurationDataReader(), "path" to "plain.step").structuredContent!!
            data.str("stated") shouldBe "false"
            data.getValue("items").jsonArray.size shouldBe 0
            data.getValue("changes").jsonObject.str("status") shouldBe "none"
        }

        // Runs everywhere: the bridge is made unavailable in the child, so no skip is needed.
        "without the OCCT bridge the tool answers geometry_unavailable".config(timeout = limit) {
            File(workDir, "any.step").writeText("ISO-10303-21;\n")
            val reader =
                McpConfigurationDataReader(
                    supervisorFactory = { timeout, stdout ->
                        ImportWorkerSupervisor(
                            timeout,
                            maxStdoutBytes = stdout,
                            start = { built ->
                                val at = built.indexOf("-cp")
                                val broken = "-Dkstep.occt.bridge.library=/nonexistent/libkstep-none"
                                ProcessBuilder(built.take(at) + SHORT_LIVED_JVM_ARGS + broken + built.drop(at)).start()
                            },
                        )
                    },
                )
            val answer = call(reader, "path" to "any.step")
            answer.isError shouldBe true
            val data = answer.structuredContent!!
            data.str("errorKind") shouldBe "geometry_unavailable"
            data.str("message") shouldContain "read_configuration needs the OCCT geometry bridge"
            // the raw worker answer is one ASCII line
            val raw = reader.read(ConfigurationReadRequest(File(workDir, "any.step").toPath())).json!!
            raw.str("command") shouldBe "configuration"
        }
    })
