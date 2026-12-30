package dev.kstep.tests

import dev.kstep.mcp.PmiReadRequest
import dev.kstep.mcp.PmiReadResponse
import dev.kstep.mcp.PmiReader
import dev.kstep.mcp.buildServer
import dev.kstep.mcp.tools.registerReadPmiTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

private class FakePmiReader(
    var response: PmiReadResponse = PmiReadResponse(null),
) : PmiReader {
    val requests = mutableListOf<PmiReadRequest>()

    override suspend fun read(request: PmiReadRequest): PmiReadResponse {
        requests += request
        return response
    }
}

@OptIn(ExperimentalMcpApi::class)
private suspend fun pmiClientFor(server: Server): Client {
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "read-pmi-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private fun pmiServerWith(
    reader: PmiReader,
    workDir: Path,
): Server {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerReadPmiTool(server, reader, workDir)
    return server
}

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.errorKind(): String? = structuredContent?.get("errorKind")?.jsonPrimitive?.content

private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

private fun success(pmi: String): PmiReadResponse =
    PmiReadResponse(parse("""{"status":"success","command":"pmi","pmi":$pmi}"""))

private fun failure(
    kind: String,
    message: String = "m",
): PmiReadResponse =
    PmiReadResponse(
        parse("""{"status":"error","command":"pmi","errorKind":"$kind","code":"KSTEP-I-001","message":"$message"}"""),
    )

/** The MCP tool `read_pmi` (ADR-0164 wave 6h), against a fake reader: path boundary, cleaning, bounds, error mapping. */
@OptIn(ExperimentalMcpApi::class)
class McpReadPmiTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-pmi-test").toRealPath()
        val step = Files.writeString(root.resolve("a.step"), "ISO-10303-21;")
        Files.writeString(root.resolve("b.STP"), "ISO-10303-21;")
        Files.createDirectories(root.resolve("sub"))
        Files.writeString(root.resolve("sub/c.step"), "ISO-10303-21;")
        Files.createDirectories(root.resolve("d.step"))
        val outside = Files.createTempDirectory("kstep-mcp-pmi-outside").toRealPath()
        val outsideStep = Files.writeString(outside.resolve("evil.step"), "x")
        val symlinks =
            try {
                Files.createSymbolicLink(root.resolve("link.step"), outsideStep)
                Files.createSymbolicLink(root.resolve("linkdir"), outside)
                true
            } catch (_: Exception) {
                false
            }

        val readPmi =
            """{"status":"read","items":[
                {"kind":"datum","label":"A","stepFaces":[15],"partIndex":null},
                {"kind":"linearDistance","stepFaces":[15,25],"nominal":10.0,"lower":-0.1,"upper":0.05,"partIndex":null},
                {"kind":"parallelism","stepFaces":[25],"zone":0.05,"datums":["A"],"partIndex":null}],
                "unrecognised":2,"truncated":false}"""

        suspend fun call(
            reader: FakePmiReader,
            args: Map<String, Any?>,
        ): CallToolResult = pmiClientFor(pmiServerWith(reader, root)).callTool("read_pmi", args)!!

        "a .stpz path inside the folder is accepted and archive_rejected comes through (ADR-0241)" {
            val packed = Files.writeString(root.resolve("packed.stpZ"), "x")
            val reader = FakePmiReader(failure("archive_rejected"))
            val result = call(reader, mapOf("path" to "packed.stpZ"))
            reader.requests.single().stepPath shouldBe packed
            result.errorKind() shouldBe "archive_rejected"
        }

        "the tool is listed only with a reader" {
            val without = pmiClientFor(buildServer()).listTools().tools.map { it.name }
            without shouldNotContain "read_pmi"
            val withReader = pmiClientFor(buildServer(pmiReader = FakePmiReader())).listTools().tools.map { it.name }
            withReader shouldContain "read_pmi"
            withReader shouldNotContain "run_script"
            withReader.size shouldBe 21
            val both =
                pmiClientFor(buildServer(scriptRunner = { error("never") }, pmiReader = FakePmiReader()))
                    .listTools()
                    .tools
                    .map { it.name }
            both.size shouldBe 24
        }

        "the description tells the limits" {
            val tool = pmiClientFor(pmiServerWith(FakePmiReader(), root)).listTools().tools.single()
            tool.name shouldBe "read_pmi"
            tool.description!! shouldStartWith "Reads the semantic PMI"
            tool.description!! shouldContain "500"
        }

        "a file in the working folder is read and the result is the cleaned pmi object" {
            val reader = FakePmiReader(success(readPmi))
            val result = call(reader, mapOf("path" to "a.step"))
            result.isError shouldBe null
            reader.requests.single().stepPath shouldBe step
            val s = result.structuredContent!!
            s["status"]!!.jsonPrimitive.content shouldBe "read"
            s["items"]!!.jsonArray.size shouldBe 3
            s["unrecognised"]!!.jsonPrimitive.content shouldBe "2"
            s["truncated"]!!.jsonPrimitive.content shouldBe "false"
            s["items"]!!.jsonArray[1].jsonObject["partIndex"] shouldBe JsonNull
            s["items"]!!
                .jsonArray[2]
                .jsonObject["datums"]!!
                .jsonArray.size shouldBe 1
            result.text() shouldBe "PMI: 3 item(s) (2 not recognised)"
        }

        "both suffixes work in any case, also in a subfolder, and ./ paths" {
            for (p in listOf("b.STP", "sub/c.step", "./a.step")) {
                call(FakePmiReader(success(readPmi)), mapOf("path" to p)).isError shouldBe null
            }
        }

        "a not_read result is no error and keeps its reason" {
            val reader =
                FakePmiReader(
                    success(
                        """{"status":"not_read","items":[],"unrecognised":0,"truncated":false,"reason":"no\u0007pe"}""",
                    ),
                )
            val result = call(reader, mapOf("path" to "a.step"))
            result.isError shouldBe null
            result.structuredContent!!["status"]!!.jsonPrimitive.content shouldBe "not_read"
            result.structuredContent!!["reason"]!!.jsonPrimitive.content shouldBe "no pe"
            result.text() shouldContain "not read"
        }

        "a truncated read is reported" {
            val reader =
                FakePmiReader(success("""{"status":"read","items":[],"unrecognised":0,"truncated":true}"""))
            val result = call(reader, mapOf("path" to "a.step"))
            result.structuredContent!!["truncated"]!!.jsonPrimitive.content shouldBe "true"
            result.text() shouldContain "truncated"
        }

        "hostile worker JSON is rebuilt: unknown kinds, extra keys, long labels and odd numbers are dropped or cut" {
            val longLabel = "L".repeat(10_000)
            val reader =
                FakePmiReader(
                    success(
                        """{"status":"read","evil":"x","items":[
                        {"kind":"evilKind","stepFaces":[1]},
                        {"kind":"datum","label":"$longLabel\u0007\u001b[31m","stepFaces":[1,2,3],"extra":"x","partIndex":"7"},
                        {"kind":"diameter","stepFaces":[3],"nominal":"12.5","lower":1e999,"upper":2.0,"zone":9},
                        {"kind":"flatness","stepFaces":[],"zone":1.0},
                        {"kind":"position","stepFaces":[4],"zone":0.1,"datums":["A","B","C","D","E"]},
                        "not an object", 5, null],
                        "unrecognised":-3,"truncated":"yes","reason":"ignored for read"}""",
                    ),
                )
            val s = call(reader, mapOf("path" to "a.step")).structuredContent!!
            s.keys shouldBe setOf("status", "items", "unrecognised", "truncated")
            s["unrecognised"]!!.jsonPrimitive.content shouldBe "0"
            s["truncated"]!!.jsonPrimitive.content shouldBe "false"
            val items = s["items"]!!.jsonArray.map { it.jsonObject }
            items.size shouldBe 3
            val datum = items[0]
            datum.keys shouldBe setOf("kind", "label", "stepFaces", "partIndex")
            datum["label"]!!.jsonPrimitive.content.length shouldBe 256
            datum["label"]!!.jsonPrimitive.content.any { it.isISOControl() } shouldBe false
            datum["stepFaces"]!!.jsonArray.size shouldBe 2
            datum["partIndex"] shouldBe JsonNull
            val size = items[1]
            size.keys shouldBe setOf("kind", "stepFaces", "nominal", "lower", "upper", "partIndex")
            size["nominal"] shouldBe JsonNull
            size["lower"] shouldBe JsonNull
            size["upper"]!!.jsonPrimitive.content shouldBe "2.0"
            val position = items[2]
            position.keys shouldBe setOf("kind", "stepFaces", "zone", "datums", "partIndex")
            position["datums"]!!.jsonArray.size shouldBe 3
        }

        "a huge item list is cut to 500 items and marked truncated" {
            val many =
                (1..2000).joinToString(",") { """{"kind":"datum","label":"D$it","stepFaces":[$it],"partIndex":null}""" }
            val reader =
                FakePmiReader(success("""{"status":"read","items":[$many],"unrecognised":0,"truncated":false}"""))
            val s = call(reader, mapOf("path" to "a.step")).structuredContent!!
            s["items"]!!.jsonArray.size shouldBe 500
            s["truncated"]!!.jsonPrimitive.content shouldBe "true"
        }

        "the answer stays under 256 KiB, with truncated=true, when 500 long items would exceed it" {
            val label = "x".repeat(250)
            val datums = (1..3).joinToString(",") { """"${"d".repeat(250)}$it"""" }
            val many =
                (1..500).joinToString(",") {
                    """{"kind":"position","stepFaces":[$it],"zone":0.1,"datums":[$datums],"partIndex":null,"label":"$label"}"""
                }
            val reader =
                FakePmiReader(success("""{"status":"read","items":[$many],"unrecognised":0,"truncated":false}"""))
            val s = call(reader, mapOf("path" to "a.step")).structuredContent!!
            (s.toString().toByteArray().size <= 256 * 1024) shouldBe true
            // 500 items of about 1 KiB each (3 datums of 250 characters) are about 400 KiB: some are cut
            (s["items"]!!.jsonArray.size < 500) shouldBe true
            s["truncated"]!!.jsonPrimitive.content shouldBe "true"
        }

        "a worker result that is not a pmi document is a read_failed" {
            for (r in listOf(
                PmiReadResponse(null),
                PmiReadResponse(parse("""{"status":"success","command":"pmi"}""")),
                PmiReadResponse(parse("""{"status":"success","command":"pmi","pmi":{"status":"weird","items":[]}}""")),
                PmiReadResponse(parse("""{"status":"what"}""")),
                PmiReadResponse(parse("""{}""")),
            )) {
                val result = call(FakePmiReader(r), mapOf("path" to "a.step"))
                result.isError shouldBe true
                result.errorKind() shouldBe "read_failed"
            }
        }

        "error kinds map to limit_exceeded or read_pmi_failed results" {
            for (kind in listOf("limit_exceeded", "file_too_large")) {
                val result = call(FakePmiReader(failure(kind, "too big")), mapOf("path" to "a.step"))
                result.isError shouldBe true
                result.errorKind() shouldBe "limit_exceeded"
                result.text() shouldContain "too big"
            }
            for (
            kind in
            listOf(
                "not_step",
                "external_reference",
                "symlink_rejected",
                "not_a_regular_file",
                "empty_file",
                "file_not_found",
                "io_error",
                "read_failed",
            )
            ) {
                val result = call(FakePmiReader(failure(kind, "bad file")), mapOf("path" to "a.step"))
                result.isError shouldBe true
                result.errorKind() shouldBe kind
                result.text() shouldBe "read_pmi failed ($kind): bad file"
            }
        }

        "an unknown error kind from the worker becomes read_failed and the message is cleaned" {
            val result =
                call(
                    FakePmiReader(failure("\\u001b[2Jevil", "at dev.kstep.cli.Secret(File.kt:42) ${"m".repeat(2000)}")),
                    mapOf("path" to "a.step"),
                )
            result.errorKind() shouldBe "read_failed"
            result.text() shouldNotContain "File.kt"
            (result.text().length < 700) shouldBe true
        }

        "a reader that throws gives an internal error, not a crash" {
            val reader = PmiReader { error("secret detail") }
            val result = pmiClientFor(pmiServerWith(reader, root)).callTool("read_pmi", mapOf("path" to "a.step"))!!
            result.isError shouldBe true
            result.text() shouldNotContain "secret detail"
        }

        "paths outside the working folder, the folder itself and folders are refused and the reader is not called" {
            val reader = FakePmiReader(success(readPmi))
            for (bad in listOf(
                "../x.step",
                outsideStep.toString(),
                "sub/../../x.step",
                "/etc/passwd.step",
                "d.step",
                "sub",
                ".",
            )) {
                call(reader, mapOf("path" to bad)).isError shouldBe true
            }
            reader.requests.size shouldBe 0
        }

        "a wrong extension, a missing file and odd text are refused" {
            val reader = FakePmiReader(success(readPmi))
            Files.writeString(root.resolve("plain.txt"), "x")
            Files.writeString(root.resolve("s.kstep.kts"), "x")
            for (bad in listOf(
                "plain.txt",
                "s.kstep.kts",
                "missing.step",
                "a.step\u0000",
                "a.step\n",
                "",
                " ",
                "a".repeat(5000) + ".step",
            )) {
                call(reader, mapOf("path" to bad)).isError shouldBe true
            }
            reader.requests.size shouldBe 0
        }

        "a symbolic link as the file or as a folder on the way is refused" {
            if (symlinks) {
                val reader = FakePmiReader(success(readPmi))
                call(reader, mapOf("path" to "link.step")).isError shouldBe true
                call(reader, mapOf("path" to "linkdir/evil.step")).isError shouldBe true
                reader.requests.size shouldBe 0
            }
        }

        "path must be a string, a missing path and extra arguments are refused" {
            val reader = FakePmiReader(success(readPmi))
            call(reader, mapOf("path" to 5)).isError shouldBe true
            call(reader, mapOf("path" to true)).isError shouldBe true
            call(reader, emptyMap()).isError shouldBe true
            call(reader, mapOf("path" to "a.step", "extra" to "x")).isError shouldBe true
            call(reader, mapOf("path" to "a.step", "include_pmi" to true)).isError shouldBe true
            reader.requests.size shouldBe 0
        }

        "the result JSON array type is a real array" {
            val s = call(FakePmiReader(success(readPmi)), mapOf("path" to "a.step")).structuredContent!!
            (s["items"] is JsonArray) shouldBe true
        }
    })
