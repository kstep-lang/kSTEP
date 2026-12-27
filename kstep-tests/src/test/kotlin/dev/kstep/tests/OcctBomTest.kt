package dev.kstep.tests

import dev.kstep.cli.McpBomRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerBillOfMaterialsTool
import dev.kstep.script.BomMass
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PurchaseInfo
import dev.kstep.script.billOfMaterials
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val assemblyScript =
    """
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx = productContext { name = "e"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext {
        name = "e"
        frameOfReference = appCtx
        lifeCycleStage = "design"
    }.getOrThrow()
    val topProduct = product("T") { name = "top"; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val topFormation = productDefinitionFormation("T-F") { ofProduct = topProduct }.getOrThrow()
    val top = productDefinition("T-D") { formation = topFormation; frameOfReference = defCtx }.getOrThrow()

    stepFile(fileName = "b.step") {
        val block = part("A", "block") {
            material("Steel S235", 7850.0)
            purchased(designation = "Demo block X-1", supplier = "Demo Supplier", orderNumber = "DEMO-0001")
            result(OcctKernel.makeBox(100.0, 50.0, 10.0))
        }
        for (n in 1..2) {
            root(nextAssemblyUsageOccurrence("u" + n) {
                name = "u"
                relatingProductDefinition = top
                relatedProductDefinition = block.productDefinition
            }.getOrThrow())
        }
    }
    """.trimIndent()

/** The bill of materials (ADR-0212) with real geometry. */
@OptIn(ExperimentalMcpApi::class)
class OcctBomTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds

        fun bom(script: String) =
            billOfMaterials(
                KStepScriptHost
                    .eval("import dev.kstep.geometry.OcctKernel\n$script", "b.kstep.kts")
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model,
            )

        "two steel blocks of 0.3925 kg weigh 0.785 kg".config(enabled = available, timeout = limit) {
            val assembly = bom(assemblyScript).assemblies.single()
            val item = assembly.items.single()
            item.material shouldBe "Steel S235"
            item.quantity shouldBe 2
            item.purchased shouldBe PurchaseInfo("Demo block X-1", "Demo Supplier", "DEMO-0001")
            item.mass shouldBe BomMass.Known(0.3925, 0.785)
            assembly.root.mass shouldBe BomMass.Known(0.785, 0.785)
        }

        "the MCP tool reports the complete mass".config(enabled = available, timeout = limit) {
            val workDir = Files.createTempDirectory("kstep-bom-occt").toRealPath()
            try {
                Files.writeString(
                    workDir.resolve("b.kstep.kts"),
                    "import dev.kstep.geometry.OcctKernel\n$assemblyScript",
                )
                val server =
                    Server(
                        serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                    )
                registerBillOfMaterialsTool(server, McpBomRunner(), workDir)
                val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
                server.createSession(serverTransport)
                val client = Client(clientInfo = Implementation(name = "bom-occt", version = "test"))
                client.connect(clientTransport)
                val answer =
                    client.callTool(
                        "bill_of_materials",
                        mapOf("path" to "b.kstep.kts"),
                        options = RequestOptions(timeout = 160.seconds),
                    )!!
                answer.structuredContent!!["massComplete"]!!.jsonPrimitive.boolean shouldBe true
                answer.structuredContent!!["bom"]!!
                    .jsonObject["assemblies"]!!
                    .jsonArray[0]
                    .jsonObject["totals"]!!
                    .jsonArray[0]
                    .jsonObject["purchased"]!!
                    .jsonObject["orderNumber"]!!
                    .jsonPrimitive.content shouldBe "DEMO-0001"
                (answer.content.single() as TextContent).text!!.lines()[1] shouldBe "1. T: 0.785 kg"
            } finally {
                workDir.toFile().deleteRecursively()
            }
        }

        "a raw assembly with its own shape and no part block is incomplete"
            .config(enabled = available, timeout = limit) {
                val script =
                    assemblyScript.replace(
                        "stepFile(fileName = \"b.step\") {",
                        "stepFile(fileName = \"b.step\") {\n    shape(top, OcctKernel.makeBox(1.0, 1.0, 1.0))",
                    )
                val assembly = bom(script).assemblies.single()
                assembly.root.includesOwnBody shouldBe true
                assembly.root.mass shouldBe BomMass.Incomplete(0.785)
                assembly.partsWithoutMass shouldBe 1
            }
    })
