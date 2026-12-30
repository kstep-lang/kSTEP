package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import dev.kstep.preview.ConfigurationEarlier
import dev.kstep.preview.ConfigurationItemEntry
import dev.kstep.preview.ConfigurationList
import dev.kstep.preview.ConfigurationOrder
import dev.kstep.preview.ConfigurationPerson
import dev.kstep.preview.ConfigurationRange
import dev.kstep.preview.ConfigurationRef
import dev.kstep.preview.ConfigurationRequest
import dev.kstep.preview.ConfigurationUsage
import dev.kstep.preview.ConfigurationVariant
import dev.kstep.preview.PreviewConfiguration
import dev.kstep.preview.PreviewContentKind
import dev.kstep.preview.PreviewFreedom
import dev.kstep.preview.PreviewJointRatio
import dev.kstep.preview.PreviewMotion
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewStop
import dev.kstep.preview.RenderFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val ref = ConfigurationRef(0, "P1", "bracket", null)

private fun <T> all(vararg entries: T) = ConfigurationList(entries.toList(), entries.size)

private fun data(
    name: String = "bracket",
    items: Int = 1,
    text: String = "d",
): PreviewConfiguration.Data {
    val target = ConfigurationRef(0, "P1", name, null)
    val item =
        ConfigurationItemEntry(
            target,
            text,
            "approved",
            ConfigurationPerson("al", "Lovelace", null, "ACME", "quality"),
            "2026-03-01",
            ConfigurationList(listOf(ConfigurationEarlier("A", null)), 3),
        )
    return PreviewConfiguration.Data(
        items = ConfigurationList(List(items) { item }, items),
        usages =
            all(
                ConfigurationUsage("U1", ref, ref, "E1", ConfigurationRange.Lot("L7", 50)),
                ConfigurationUsage(null, ref, ref, "E2", ConfigurationRange.Dates(null, "2026-01-01")),
                ConfigurationUsage(null, ref, ref, "E3", null),
            ),
        configurations = all(ConfigurationVariant("CI", "n", null, null, "PC", "c", null, "m", all(ref))),
        requests = all(ConfigurationRequest("CR", "d", ConfigurationPerson("g", null, null, "ACME", null), all(ref))),
        orders = all(ConfigurationOrder("CO", null, all("CR"))),
        productIds = all("P1"),
    )
}

/** The `configurationData` key of the desktop worker (ADR-0240). */
class ConfigurationJsonTest :
    StringSpec({
        fun rendered(
            configuration: PreviewConfiguration?,
            motion: PreviewMotion? = null,
        ) = PreviewOutcome.Rendered(
            bytes = ByteArray(0),
            format = RenderFormat.GLB,
            contentKind = PreviewContentKind.SUMMARY,
            fallbackReason = null,
            noticeLines = emptyList(),
            occt = OcctAvailability.Unavailable("test"),
            model = null,
            geometry = null,
            glb = null,
            warnings = emptyList(),
            motion = motion,
            configuration = configuration,
        )

        fun desktop(
            configuration: PreviewConfiguration?,
            motion: PreviewMotion? = null,
        ) = successJson("o.glb", rendered(configuration, motion), null, includeParts = true)

        fun JsonObject.block() = getValue("configurationData").jsonObject

        fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

        "the block is there without motion and without geometry, with every value" {
            val block = desktop(data()).block()
            block.str("version") shouldBe "1"
            block.str("status") shouldBe "ok"
            val item = block.getValue("items").jsonArray[0].jsonObject
            item.str("name") shouldBe "bracket"
            item.containsKey("revision") shouldBe false
            item.str("earlierTotal") shouldBe "3"
            item.getValue("approver").jsonObject.containsKey("firstName") shouldBe false
            val usages = block.getValue("usages").jsonArray.map { it.jsonObject }
            usages[0].getValue("range").jsonObject.str("size") shouldBe "50"
            usages[1].containsKey("usageId") shouldBe false
            usages[2].containsKey("range") shouldBe false
            val items =
                block
                    .getValue("sections")
                    .jsonObject
                    .getValue("items")
                    .jsonObject
            items.str("total") shouldBe "1"
            items.str("returned") shouldBe "1"
            // the earlier revisions are cut
            block.str("truncated") shouldBe "true"
        }

        "every status but ok has nothing else" {
            val cases =
                mapOf(
                    PreviewConfiguration.None to "none",
                    PreviewConfiguration.Withheld to "withheld",
                    PreviewConfiguration.Failed to "failed",
                )
            for ((configuration, status) in cases) {
                val block = desktop(configuration).block()
                block.str("status") shouldBe status
                block.keys shouldBe setOf("version", "status")
            }
        }

        "the block stands next to the motion" {
            val motion =
                PreviewMotion(
                    listOf(
                        PreviewFreedom(
                            joint = "slide",
                            unit = "mm",
                            joints = listOf(PreviewJointRatio("slide", "mm", 1.0)),
                            held = emptyList(),
                            limited = emptyList(),
                            groups = 1,
                            partGroup = intArrayOf(0),
                            stops = listOf(PreviewStop(0.0, listOf(DoubleArray(12)))),
                        ),
                    ),
                    emptyList(),
                )
            val json = desktop(data(), motion)
            json.containsKey("motion") shouldBe true
            json.containsKey("configurationData") shouldBe true
        }

        "the public document is the same with and without data" {
            successJson("o.glb", rendered(data()), null) shouldBe successJson("o.glb", rendered(null), null)
            desktop(null).containsKey("configurationData") shouldBe false
        }

        "a block over its limit says too_large, the rest stays" {
            val json = desktop(data(items = 200, text = "ა".repeat(600)))
            json.block().str("status") shouldBe "too_large"
            json.str("status") shouldBe "success"
        }

        "a document over its limit says too_large" {
            val document = Json.parseToJsonElement("""{"a":"${"x".repeat(15 * 1024 * 1024)}"}""") as JsonObject
            withConfiguration(document, data()).block().str("status") shouldBe "too_large"
        }

        "a name the console cannot hold is written in ASCII" {
            val document = desktop(data(name = "საყრდენი")).toString()
            encodableDocument(document, Charsets.UTF_8) shouldBe document
            val written = encodableDocument(document, charset("windows-1252"))
            written.all { it.code < 128 } shouldBe true
            written shouldContain "\\u10e1"
            Json.parseToJsonElement(written) shouldBe Json.parseToJsonElement(document)
        }
    })
