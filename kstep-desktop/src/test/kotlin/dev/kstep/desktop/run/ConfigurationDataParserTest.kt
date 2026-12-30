package dev.kstep.desktop.run

import dev.kstep.desktop.run.ConfigurationBlocks.ITEM
import dev.kstep.desktop.run.ConfigurationBlocks.REF
import dev.kstep.desktop.run.ConfigurationBlocks.USAGE
import dev.kstep.desktop.run.ConfigurationBlocks.block
import dev.kstep.desktop.run.ConfigurationBlocks.line
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** The configuration block is hostile input: it is taken as a whole or not at all (ADR-0240). */
class ConfigurationDataParserTest :
    StringSpec({
        fun parse(block: String) = ConfigurationDataParser.of(line(block))

        "a sound block is read" {
            val data = parse(block()).shouldBeInstanceOf<ConfigurationData.Data>()
            val item = data.items.entries.single()
            item.target.revision shouldBe "B"
            item.approver!!.role shouldBe "quality"
            item.approvalDate shouldBe "2026-03-01"
            data.usages.entries
                .single()
                .range
                .shouldBeInstanceOf<ConfigurationRange.Serial>()
            data.requests.entries
                .single()
                .requester!!
                .role shouldBe null
            data.orders.entries
                .single()
                .requests.entries shouldBe listOf("CR-7")
        }

        "a cut list is read when the totals and truncated agree" {
            val data =
                parse(block(totals = listOf(412, 1, 1, 1, 1, 1), truncated = "true"))
                    .shouldBeInstanceOf<ConfigurationData.Data>()
            data.items.total shouldBe 412
        }

        "the states without data" {
            parse("""{"version":1,"status":"none"}""") shouldBe ConfigurationData.None
            parse("""{"version":1,"status":"withheld"}""") shouldBe ConfigurationData.Withheld
            parse("""{"version":1,"status":"too_large"}""") shouldBe ConfigurationData.TooLarge
            parse("""{"version":1,"status":"failed"}""") shouldBe ConfigurationData.Unreadable
        }

        "anything else is Unreadable, never nothing declared" {
            val serial = """{"kind":"serial","from":"100","to":"200"}"""
            val person = """{"personId":"g","organization":"o","role":"r"}"""
            val request =
                """[{"id":"C","description":"d","requester":$person,"revisions":[$REF],"revisionsTotal":1}]"""
            val earlier = List(51) { """{"id":"A"}""" }.joinToString(",", "[", "]")
            val bad =
                mapOf(
                    "no json" to "nonsense",
                    "other version" to block(version = "2"),
                    "version as text" to block(version = "\"1\""),
                    "unknown status" to """{"version":1,"status":"maybe"}""",
                    "none with data" to """{"version":1,"status":"none","items":[]}""",
                    "unknown key" to block(extra = ""","x":1"""),
                    "bidi in revision" to block(items = "[${ITEM.replace("\"B\"", "\"B\\u202e\"")}]"),
                    "revision as number" to block(items = "[${ITEM.replace("\"B\"", "2")}]"),
                    "line break" to block(items = "[${ITEM.replace("wider", "wi\\nder")}]"),
                    "lone surrogate" to block(items = "[${ITEM.replace("wider", "\\ud800")}]"),
                    "private use" to block(items = "[${ITEM.replace("wider", "\\ue000")}]"),
                    "long text" to block(items = "[${ITEM.replace("wider", "x".repeat(257))}]"),
                    "unknown status word" to
                        block(items = "[${ITEM.replace("approved\",\"approver", "ok\",\"approver")}]"),
                    "bad date" to block(items = "[${ITEM.replace("2026-03-01", "2026-13-01")}]"),
                    "loose date" to block(items = "[${ITEM.replace("2026-03-01", "+12026-03-01")}]"),
                    "ref out of range" to block(items = "[${ITEM.replace("\"ref\":0", "\"ref\":100000")}]"),
                    "negative ref" to block(items = "[${ITEM.replace("\"ref\":0", "\"ref\":-1")}]"),
                    "unknown item key" to
                        block(items = "[${ITEM.replace("\"earlierTotal\"", "\"x\":1,\"earlierTotal\"")}]"),
                    "sub total below size" to
                        block(items = "[${ITEM.replace("\"earlierTotal\":1", "\"earlierTotal\":0")}]"),
                    "cut sub list not truncated" to
                        block(items = "[${ITEM.replace("\"earlierTotal\":1", "\"earlierTotal\":9")}]"),
                    "truncated without a cut" to block(truncated = "true"),
                    "truncated as text" to block(truncated = "\"false\""),
                    "total below returned" to block(totals = listOf(0, 1, 1, 1, 1, 1)),
                    "returned not the size" to block(items = "[]"),
                    "huge list" to
                        block(
                            items = List(201) { ITEM }.joinToString(",", "[", "]"),
                            totals = List(6) { 1 },
                        ),
                    "huge sub list" to block(items = "[${ITEM.replace("""[{"id":"A"}]""", earlier)}]"),
                    "huge block" to
                        block(productIds = List(200) { "\"${"ა".repeat(256)}\"" }.joinToString(",", "[", "]")),
                    "zero lot" to block(usages = "[${USAGE.replace(serial, """{"kind":"lot","lot":"L","size":0}""")}]"),
                    "empty dates" to block(usages = "[${USAGE.replace(serial, """{"kind":"dates"}""")}]"),
                    "unknown range" to block(usages = "[${USAGE.replace("serial", "batch")}]"),
                    "role at a requester" to block(requests = request),
                    "deep nesting" to block(items = "[".repeat(20_000) + "]".repeat(20_000)),
                )
            for ((name, text) in bad) {
                withClue(name) { parse(text) shouldBe ConfigurationData.Unreadable }
            }
            ConfigurationDataParser.of("""{"status":"success"}""") shouldBe ConfigurationData.Unreadable
            ConfigurationDataParser.of("[1]") shouldBe ConfigurationData.Unreadable
        }

        "no toString of a model, a result or a state shows a value" {
            val model =
                DesktopModel(null, 0, 1, java.time.Instant.EPOCH, 1, emptyList(), configurationData = parse(block()))
            val file =
                java.nio.file.Path
                    .of("a.kstep.kts")
            val all =
                listOf(
                    model,
                    RunResult.Success(model),
                    DesktopState.Ok(file, 1, model),
                    model.configurationData,
                    shownConfiguration(DesktopState.Ok(file, 1, model), "x", false, true),
                ).joinToString()
            all shouldNotContain "Lovelace"
            all shouldNotContain "ACME"
            all shouldNotContain "bracket"
        }
    })
