package dev.kstep.desktop.mcp

import dev.kstep.desktop.run.ConfigurationBlocks.block
import dev.kstep.desktop.run.ConfigurationBlocks.line
import dev.kstep.desktop.run.ConfigurationData
import dev.kstep.desktop.run.ConfigurationDataParser
import dev.kstep.desktop.run.LastRun
import dev.kstep.desktop.run.ShownConfiguration
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** `kstep_desktop_get_configuration` (ADR-0240): the permission, the reasons, the filter. */
class McpConfigurationToolTest :
    StringSpec({
        fun data(block: String = block()) = ConfigurationDataParser.of(line(block))

        fun shown(
            data: ConfigurationData?,
            run: LastRun = LastRun.OK,
        ) = ShownConfiguration(data, run, "line", false)

        fun registry(
            configuration: ShownConfiguration?,
            allowed: () -> Boolean = { true },
        ) = McpToolRegistry(
            FakeHost(snap(configuration = configuration)),
            actions =
                McpActionContext(
                    McpActionHost(McpUiBridge(Dispatchers.Default, { false })),
                    allowActions = { false },
                    allowConfiguration = allowed,
                ),
        )

        fun McpToolRegistry.read(args: JsonObject? = null): JsonObject =
            call(McpConfigurationTool.NAME, args, McpProtocol.STRUCTURED_VERSION)

        fun JsonObject.body() = getValue("structuredContent").jsonObject

        fun id(value: String) = buildJsonObject { put("productId", value) }

        "without the permission nothing is told, not even about the arguments" {
            var allowed = false
            val tools = registry(shown(data())) { allowed }
            for (args in listOf(null, id("P1"), buildJsonObject { put("nonsense", 1) })) {
                val answer = tools.read(args)
                answer.body().keys shouldBe setOf("code")
                answer
                    .body()
                    .getValue("code")
                    .jsonPrimitive.content shouldBe McpToolCodes.CONFIGURATION_DISABLED
                answer.toString() shouldNotContain "Lovelace"
            }
            // no context at all is locked too
            McpToolRegistry(FakeHost(snap(configuration = shown(data())))).read().toString() shouldContain
                McpToolCodes.CONFIGURATION_DISABLED
            allowed = true
            tools.read().toString() shouldContain "Lovelace"
        }

        "the data of a good run" {
            val body = registry(shown(data())).read().body()
            body.getValue("available") shouldBe JsonPrimitive(true)
            body.getValue("reason") shouldBe JsonNull
            body.getValue("stated") shouldBe JsonPrimitive(true)
            body.getValue("source") shouldBe JsonPrimitive("script")
            body.getValue("verified") shouldBe JsonPrimitive(false)
            body.getValue("lastRun") shouldBe JsonPrimitive("ok")
            body.getValue("stale") shouldBe JsonPrimitive(false)
            body.getValue("snapshotRevision") shouldBe JsonPrimitive(7)
            val item =
                body
                    .getValue("items")
                    .jsonArray
                    .single()
                    .jsonObject
            item.getValue("productId") shouldBe JsonPrimitive("P1")
            item.getValue("revision") shouldBe JsonPrimitive("B")
            item.containsKey("ref") shouldBe false
            body.containsKey("productIds") shouldBe false
            body.containsKey("productMatched") shouldBe false
        }

        "the reasons, and stated is null when nothing can be said" {
            val cases =
                listOf(
                    shown(data(), LastRun.UNAVAILABLE) to "geometry_unavailable",
                    shown(null, LastRun.RUNNING) to "no_successful_run",
                    null to "no_successful_run",
                    shown(ConfigurationData.Unreadable) to "unreadable",
                    shown(ConfigurationData.Withheld) to "withheld",
                    shown(ConfigurationData.TooLarge) to "too_large",
                )
            for ((configuration, reason) in cases) {
                val body = registry(configuration).read(id("P1")).body()
                body.getValue("reason") shouldBe JsonPrimitive(reason)
                body.getValue("available") shouldBe JsonPrimitive(false)
                body.getValue("stated") shouldBe JsonNull
                body.getValue("statedForProduct") shouldBe JsonNull
                body.containsKey("items") shouldBe false
            }
            val none = registry(shown(ConfigurationData.None)).read().body()
            none.getValue("available") shouldBe JsonPrimitive(true)
            none.getValue("stated") shouldBe JsonPrimitive(false)
            none.getValue("items").jsonArray.size shouldBe 0
        }

        "the filter by productId" {
            val tools = registry(shown(data()))

            fun flags(product: String) =
                tools.read(id(product)).body().let {
                    it.getValue("productMatched") to it.getValue("statedForProduct")
                }
            flags("P1") shouldBe (JsonPrimitive(true) to JsonPrimitive(true))
            flags("p1") shouldBe (JsonPrimitive(false) to JsonNull)
            tools
                .read(id("p1"))
                .body()
                .getValue("changeOrders")
                .jsonArray.size shouldBe 0
            tools
                .read(id("P1"))
                .body()
                .getValue("changeOrders")
                .jsonArray.size shouldBe 1

            // a known product without entries: false when complete, null when the block was cut
            val known = """["P1","A1"]"""
            val complete =
                registry(
                    shown(
                        data(
                            block(
                                productIds = known,
                                totals = listOf(1, 1, 1, 1, 1, 2),
                                sections = SECTIONS_TWO_IDS,
                            ),
                        ),
                    ),
                )
            complete.read(id("A1")).body().getValue("statedForProduct") shouldBe JsonPrimitive(false)
            val cut =
                registry(
                    shown(
                        data(
                            block(
                                productIds = known,
                                totals = listOf(9, 1, 1, 1, 1, 9),
                                sections = SECTIONS_CUT,
                                truncated = "true",
                            ),
                        ),
                    ),
                )
            cut.read(id("A1")).body().getValue("statedForProduct") shouldBe JsonNull
            cut.read(id("Z9")).body().getValue("productMatched") shouldBe JsonNull
        }

        "the label of the status bar knows the tool and the answer of a log never holds names" {
            shown(data()).toString() shouldNotContain "Lovelace"
            snap(configuration = shown(data())).toString() shouldNotContain "Lovelace"
        }
    })

private fun sections(
    items: Int,
    ids: Int,
): String =
    """{"items":{"total":$items,"returned":1},"usages":{"total":1,"returned":1},""" +
        """"configurations":{"total":1,"returned":1},"requests":{"total":1,"returned":1},""" +
        """"orders":{"total":1,"returned":1},"productIds":{"total":$ids,"returned":2}}"""

private val SECTIONS_TWO_IDS = sections(1, 2)
private val SECTIONS_CUT = sections(9, 9)
