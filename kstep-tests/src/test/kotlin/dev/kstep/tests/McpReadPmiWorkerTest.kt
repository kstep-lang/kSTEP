package dev.kstep.tests

import dev.kstep.cli.McpPmiReader
import dev.kstep.geometry.StepContainer
import dev.kstep.mcp.tools.registerReadPmiTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalMcpApi::class)
private suspend fun workerCall(
    reader: McpPmiReader,
    root: Path,
    path: String,
): CallToolResult {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerReadPmiTool(server, reader, root)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "read-pmi-worker-test", version = "test"))
    client.connect(clientTransport)
    return client.callTool("read_pmi", mapOf("path" to path))!!
}

private fun CallToolResult.errorKind(): String? = structuredContent?.get("errorKind")?.jsonPrimitive?.content

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun hostileStep(dimensions: Int): String {
    val sb = StringBuilder()
    sb.append("ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n")
    sb.append("FILE_NAME('h','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\nENDSEC;\nDATA;\n")
    sb.append("#1000=SHAPE_ASPECT('','',#50,.T.);\n")
    sb.append("#1001=GEOMETRIC_ITEM_SPECIFIC_USAGE('','',#1000,#51,(#15));\n")
    for (i in 0 until dimensions) {
        val id = 2000 + i * 2
        sb.append("#$id=DIMENSIONAL_SIZE(#1000,'diameter');\n")
        sb.append("#${id + 1}=DIMENSIONAL_CHARACTERISTIC_REPRESENTATION(#$id,#7);\n")
    }
    sb.append("ENDSEC;\nEND-ISO-10303-21;\n")
    return sb.toString()
}

/**
 * `read_pmi` with the real worker subprocess (ADR-0164 wave 6h): no OCCT is needed, the PMI is read from hand-written
 * Part 21 text. The class name has no `Occt`, so the CI skip guard does not cover it; nothing here is skipped.
 */
class McpReadPmiWorkerTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-pmi-worker").toRealPath()

        // the resource is not named *.step: a stray *.step in src/test/resources fails CliExportSketchSelectionIntegrationTest
        fun fixture(
            resource: String,
            name: String,
        ): String {
            requireNotNull(McpReadPmiWorkerTest::class.java.getResourceAsStream("/$resource")) { "missing /$resource" }
                .use { Files.copy(it, root.resolve(name), StandardCopyOption.REPLACE_EXISTING) }
            return name
        }

        "a hand-written file is read by the real worker process".config(timeout = 120.seconds) {
            val result = workerCall(McpPmiReader(), root, fixture("pmi-handwritten.part21", "pmi-handwritten.step"))
            result.isError shouldBe null
            val s = result.structuredContent!!
            s["status"]!!.jsonPrimitive.content shouldBe "read"
            s["unrecognised"]!!.jsonPrimitive.content shouldBe "0"
            s["truncated"]!!.jsonPrimitive.content shouldBe "false"
            val items = s["items"]!!.jsonArray.map { it.jsonObject }
            items.map { it["kind"]!!.jsonPrimitive.content }.sorted() shouldBe
                listOf("datum", "diameter", "flatness", "linearDistance", "parallelism")
            items.forEach { it["partIndex"]!!.toString() shouldBe "null" }
            val datum = items.single { it["kind"]!!.jsonPrimitive.content == "datum" }
            datum["label"]!!.jsonPrimitive.content shouldBe "A"
            datum["stepFaces"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("15")
            val distance = items.single { it["kind"]!!.jsonPrimitive.content == "linearDistance" }
            distance["nominal"]!!.jsonPrimitive.content shouldBe "10.0"
            result.text() shouldBe "PMI: 5 item(s)"
        }

        "a .stpz file is read by the real worker, a refused archive arrives as archive_rejected (ADR-0241)".config(
            timeout = 120.seconds,
        ) {
            val plain = root.resolve(fixture("pmi-handwritten.part21", "packed-source.step"))
            Files.write(root.resolve("packed.stpz"), StepContainer.compress(Files.readAllBytes(plain), "packed.stpz"))
            val result = workerCall(McpPmiReader(), root, "packed.stpz")
            result.isError shouldBe null
            result.text() shouldBe "PMI: 5 item(s)"

            Files.writeString(root.resolve("broken.stpz"), "SECRET-CONTENT is not an archive")
            val refused = workerCall(McpPmiReader(), root, "broken.stpz")
            refused.errorKind() shouldBe "archive_rejected"
            refused.text() shouldNotContain "SECRET-CONTENT"
        }

        "another compressed file renamed to .stpz gives away none of its content".config(timeout = 120.seconds) {
            val values = """{"format":"rule-values/0","secret":"SECRET-CONTENT"}""".toByteArray()
            Files.write(root.resolve("values.stpz"), StepContainer.compress(values, "values.stpz"))
            val result = workerCall(McpPmiReader(), root, "values.stpz")
            result.errorKind() shouldBe "not_step"
            result.text() shouldNotContain "SECRET-CONTENT"
            result.structuredContent.toString() shouldNotContain "SECRET-CONTENT"
        }

        "a file that is not STEP ends as not_step, without echoing the file".config(timeout = 120.seconds) {
            Files.writeString(root.resolve("notstep.step"), "SECRET-CONTENT is not a STEP file")
            val result = workerCall(McpPmiReader(), root, "notstep.step")
            result.isError shouldBe true
            result.errorKind() shouldBe "not_step"
            result.text() shouldNotContain "SECRET-CONTENT"
        }

        "an empty file ends as empty_file".config(timeout = 120.seconds) {
            Files.writeString(root.resolve("empty.step"), "")
            val result = workerCall(McpPmiReader(), root, "empty.step")
            result.errorKind() shouldBe "empty_file"
        }

        "a file with an external reference is rejected".config(timeout = 120.seconds) {
            Files.writeString(
                root.resolve("external.step"),
                "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
                    "FILE_NAME('n','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\nENDSEC;\nDATA;\n" +
                    "#1=DOCUMENT_FILE('x','y',\$,\$,\$,\$);\nENDSEC;\nEND-ISO-10303-21;\n",
            )
            workerCall(McpPmiReader(), root, "external.step").errorKind() shouldBe "external_reference"
        }

        "a hostile file with 50000 unresolvable dimensions ends as a result or limit_exceeded, never a hang".config(
            timeout = 120.seconds,
        ) {
            Files.writeString(root.resolve("hostile.step"), hostileStep(50_000))
            val result = workerCall(McpPmiReader(), root, "hostile.step")
            if (result.isError == true) {
                listOf("limit_exceeded") shouldContain result.errorKind()
            } else {
                result.structuredContent!!["status"]!!.jsonPrimitive.content shouldBe "read"
                result.structuredContent!!["items"]!!.jsonArray.size shouldBe 0
            }
        }

        "a worker that outlives a short timeout is killed and reported as limit_exceeded".config(
            timeout = 120.seconds,
        ) {
            Files.writeString(root.resolve("slow.step"), hostileStep(50_000))
            val result = workerCall(McpPmiReader(timeoutMillis = 50), root, "slow.step")
            result.isError shouldBe true
            result.errorKind() shouldBe "limit_exceeded"
        }
    })
