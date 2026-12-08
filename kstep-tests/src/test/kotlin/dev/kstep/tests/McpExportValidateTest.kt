package dev.kstep.tests

import dev.kstep.mcp.buildServer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalMcpApi::class)
private suspend fun newClient(): Client {
    val server = buildServer()
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "kstep-mcp-export-validate-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.errorKind(): String? = structuredContent?.get("errorKind")?.jsonPrimitive?.content

private suspend fun Client.ok(
    tool: String,
    args: Map<String, Any?>,
) {
    callTool(tool, args).isError shouldBe null
}

/** Consistent contexts + product TOP's definition; N1/N2 name attributes are added by the individual tests. */
private suspend fun Client.base() {
    ok("build_application_context", mapOf("handle" to "AC", "application" to "cc"))
    ok(
        "build_product_context",
        mapOf("handle" to "PC", "name" to "e", "frame_of_reference_handle" to "AC", "discipline_type" to "m"),
    )
    ok(
        "build_product_definition_context",
        mapOf("handle" to "PDC", "name" to "e", "frame_of_reference_handle" to "AC", "life_cycle_stage" to "d"),
    )
    ok("build_product", mapOf("id" to "P", "name" to "p", "frame_of_reference_handles" to listOf("PC")))
    ok("build_product_definition_formation", mapOf("id" to "F", "of_product_id" to "P"))
    ok(
        "build_product_definition",
        mapOf("id" to "TOP", "formation_id" to "F", "frame_of_reference_handle" to "PDC"),
    )
}

private suspend fun Client.export(
    roots: List<String>,
    extra: Map<String, Any?> = emptyMap(),
): CallToolResult =
    callTool(
        "export_part21",
        mapOf("root_ids" to roots, "file_name" to "x.step", "timestamp" to "2026-12-08T12:00:00") + extra,
    )

private suspend fun Client.addDuplicateNames() {
    ok("build_name_attribute", mapOf("handle" to "N1", "attribute_value" to "Housing", "named_item_id" to "TOP"))
    ok("build_name_attribute", mapOf("handle" to "N2", "attribute_value" to "Casing", "named_item_id" to "TOP"))
}

@OptIn(ExperimentalMcpApi::class)
class McpExportValidateTest :
    StringSpec({
        "a consistent model exports byte-identically with and without validate_model" {
            val c = newClient()
            c.base()
            val plain = c.export(listOf("TOP"))
            val explicitFalse = c.export(listOf("TOP"), mapOf("validate_model" to false))
            val validated = c.export(listOf("TOP"), mapOf("validate_model" to true))
            plain.isError shouldBe null
            validated.isError shouldBe null
            validated.text() shouldBe plain.text()
            explicitFalse.text() shouldBe plain.text()
            validated.text() shouldContain "ISO-10303-21;"
        }

        "validate_model=true refuses a UNIQUE/WR1 violation, names the handle and returns no Part 21 text" {
            val c = newClient()
            c.base()
            c.addDuplicateNames()
            val before = c.callTool("list_entities", emptyMap()).text()

            val result = c.export(listOf("N1", "N2"), mapOf("validate_model" to true))
            result.isError shouldBe true
            result.errorKind() shouldBe "model_validation_failed"
            result.structuredContent!!["valid"]!!.jsonPrimitive.content shouldBe "false"
            result.structuredContent!!["violations"]!!.jsonArray.isNotEmpty() shouldBe true
            result.text() shouldContain "TOP"
            result.text() shouldNotContain "ISO-10303-21"
            c.callTool("list_entities", emptyMap()).text() shouldBe before
        }

        "without the flag the same violating model still exports (documented limitation)" {
            val c = newClient()
            c.base()
            c.addDuplicateNames()
            val result = c.export(listOf("N1", "N2"))
            result.isError shouldBe null
            result.text() shouldContain "ISO-10303-21;"
        }

        "validate_model=true refuses an application_context without a referrer" {
            val c = newClient()
            c.ok("build_application_context", mapOf("handle" to "LONELY", "application" to "cc"))
            val result = c.export(listOf("LONELY"), mapOf("validate_model" to true))
            result.isError shouldBe true
            result.errorKind() shouldBe "model_validation_failed"
            result.text() shouldNotContain "ISO-10303-21"
            // off by default
            c.export(listOf("LONELY")).isError shouldBe null
        }

        "the population is the export roots: an unrelated violating entity elsewhere does not block the export" {
            val c = newClient()
            c.base()
            c.ok("build_application_context", mapOf("handle" to "LONELY", "application" to "cc"))
            c.export(listOf("TOP"), mapOf("validate_model" to true)).isError shouldBe null
        }

        "validate_model is optional in the schema and typed boolean" {
            val c = newClient()
            val tool = c.listTools().tools.first { it.name == "export_part21" }
            val props = tool.inputSchema.properties!!
            props["validate_model"]!!.jsonObject["type"]!!.jsonPrimitive.content shouldBe "boolean"
            (tool.inputSchema.required ?: emptyList()).contains("validate_model") shouldBe false
        }

        "a wrongly typed validate_model is a clean malformed-input error, never a silent export" {
            val c = newClient()
            c.base()
            for (bad in listOf<Any?>("yes", "true", 1, null)) {
                val result = c.export(listOf("TOP"), mapOf("validate_model" to bad))
                result.isError shouldBe true
                result.text() shouldNotContain "ISO-10303-21"
                result.text() shouldNotContain "at dev.kstep"
            }
        }

        "an unknown root id keeps the unknown_reference error with validate_model=true" {
            val c = newClient()
            val result = c.export(listOf("nope"), mapOf("validate_model" to true))
            result.isError shouldBe true
            result.errorKind() shouldBe "unknown_reference"
        }
    })
