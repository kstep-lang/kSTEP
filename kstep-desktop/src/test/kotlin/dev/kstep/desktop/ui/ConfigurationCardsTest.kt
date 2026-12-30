package dev.kstep.desktop.ui

import dev.kstep.desktop.run.ConfigurationData
import dev.kstep.desktop.run.ConfigurationEarlier
import dev.kstep.desktop.run.ConfigurationItemEntry
import dev.kstep.desktop.run.ConfigurationList
import dev.kstep.desktop.run.ConfigurationOrder
import dev.kstep.desktop.run.ConfigurationPerson
import dev.kstep.desktop.run.ConfigurationRange
import dev.kstep.desktop.run.ConfigurationRef
import dev.kstep.desktop.run.ConfigurationRequest
import dev.kstep.desktop.run.ConfigurationUsage
import dev.kstep.desktop.run.ConfigurationVariant
import dev.kstep.desktop.run.LastRun
import dev.kstep.desktop.run.ShownConfiguration
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/** The text rules of the configuration dialog (ADR-0240). */
internal object ConfigurationSample {
    val bracketA = ConfigurationRef(0, "P1", "bracket", "A")
    val bracketB = ConfigurationRef(1, "P1", "bracket", "B")
    val gearbox = ConfigurationRef(2, "A1", "gearbox", null)
    val ada = ConfigurationPerson("al", "Lovelace", "Ada", "ACME", "quality")
    val grace = ConfigurationPerson("gh", "Hopper", "Grace", "ACME", null)

    fun <T> list(
        vararg entries: T,
        total: Int = entries.size,
    ) = ConfigurationList(entries.toList(), total)

    fun item(
        ref: ConfigurationRef = bracketB,
        status: String? = "approved",
        earlier: ConfigurationList<ConfigurationEarlier> = list(ConfigurationEarlier("A", null)),
    ) = ConfigurationItemEntry(ref, "wider", status, ada, "2026-03-01", earlier)

    fun data(
        items: ConfigurationList<ConfigurationItemEntry> = list(item()),
        usages: ConfigurationList<ConfigurationUsage> =
            list(
                ConfigurationUsage("U1", gearbox, bracketB, "E1", ConfigurationRange.Serial("100", "200")),
                ConfigurationUsage("U1", gearbox, bracketB, "E2", null),
            ),
        requests: ConfigurationList<ConfigurationRequest> =
            list(ConfigurationRequest("CR-7", "wider slot", grace, list(bracketB))),
        orders: ConfigurationList<ConfigurationOrder> = list(ConfigurationOrder("CO-2", "do it", list("CR-7"))),
        configurations: ConfigurationList<ConfigurationVariant> =
            list(
                ConfigurationVariant(
                    "CI-1",
                    "base",
                    null,
                    "sale",
                    "PC-1",
                    "drive",
                    null,
                    "eu",
                    list(bracketB, gearbox),
                ),
            ),
        truncated: Boolean = false,
    ) = ConfigurationData.Data(items, usages, configurations, requests, orders, list("P1", "A1"), truncated)
}

private fun List<ConfigurationSection>.card(title: String): List<String> =
    flatMap { it.cards }.single { it.title == title }.lines.map { (if (it.indented) "  " else "") + it.text }

class ConfigurationCardsTest :
    StringSpec({
        val s = ConfigurationSample

        "parts, requests, orders and configuration items in that order" {
            val sections = configurationCards(s.data())
            sections.map { it.heading } shouldContainExactly
                listOf("Parts and assemblies", "Change requests", "Change orders", "Configuration items")
            sections.card("bracket (P1)") shouldContainExactly
                listOf(
                    "Revision B · approved",
                    "wider",
                    "Approved by Ada Lovelace (id al), ACME, role quality",
                    "Date: 2026-03-01",
                    "Earlier revisions: A",
                    "Change requests: CR-7",
                )
            sections.card("gearbox (A1)") shouldContainExactly
                listOf(
                    "No revision declared",
                    "Uses bracket (P1), revision B, usage U1",
                    "  E1: serial numbers 100 to 200",
                    "  E2: name only, no range stated",
                )
            sections.card("CR-7: wider slot") shouldContainExactly
                listOf(
                    "Requester: Grace Hopper (id gh), ACME",
                    "Affects: bracket (P1), revision B",
                    "Ordered by CO-2",
                )
            sections.card("CO-2: do it") shouldContainExactly listOf("Requests: CR-7")
            sections.card("CI-1: base") shouldContainExactly
                listOf(
                    "Concept PC-1: drive, market segment eu",
                    "Purpose: sale",
                    "Designs: bracket (P1), revision B; gearbox (A1)",
                )
        }

        "two revisions of one part are two cards, a request names only its own" {
            val data =
                s.data(
                    items = s.list(s.item(), s.item(s.bracketA, status = "withdrawn", earlier = s.list())),
                    usages = s.list(),
                )
            val cards = configurationCards(data).first().cards
            cards.map { it.title } shouldContainExactly listOf("bracket (P1)", "bracket (P1)")
            cards[1].lines.map { it.text } shouldContainExactly
                listOf(
                    "Revision A · withdrawn",
                    "wider",
                    "Approver: Ada Lovelace (id al), ACME, role quality",
                    "Date: 2026-03-01",
                )
        }

        "no status, no product id, described earlier revisions and effectivity kinds" {
            val anonymous = ConfigurationRef(5, null, "pin", null)
            val earlier =
                s.list(ConfigurationEarlier("A", "first"), ConfigurationEarlier("B", null), total = 4)
            val data =
                s.data(
                    items = s.list(ConfigurationItemEntry(anonymous, null, null, null, null, earlier)),
                    usages =
                        s.list(
                            ConfigurationUsage(null, anonymous, anonymous, "a", ConfigurationRange.Serial("1", null)),
                            ConfigurationUsage(null, anonymous, anonymous, "b", ConfigurationRange.Lot("L7", 50)),
                            ConfigurationUsage(null, anonymous, anonymous, "c", ConfigurationRange.Dates("X", "Y")),
                            ConfigurationUsage(null, anonymous, anonymous, "d", ConfigurationRange.Dates("X", null)),
                            ConfigurationUsage(null, anonymous, anonymous, "e", ConfigurationRange.Dates(null, "Y")),
                        ),
                    requests = s.list(),
                )
            configurationCards(data).card("pin (no product id)") shouldContainExactly
                listOf(
                    "No revision declared · status not stated",
                    "Earlier revisions: (2 of 4 shown)",
                    "  A: first",
                    "  B",
                    "Uses pin (no product id)",
                    "  a: serial numbers from 1",
                    "  b: lot L7, size 50",
                    "  c: dates from X until Y",
                    "  d: dates from X",
                    "  e: dates until Y",
                )
        }

        "a cut item list never claims that no revision is declared" {
            val data =
                s.data(
                    items = s.list<ConfigurationItemEntry>(total = 412),
                    usages =
                        s.list(
                            ConfigurationUsage("1", s.gearbox, s.bracketB, "E", null),
                            ConfigurationUsage("2", s.bracketA, s.bracketB, "E", null),
                        ),
                    requests = s.list(),
                    truncated = true,
                )
            val sections = configurationCards(data)
            sections.first().note shouldBe "0 of 412 shown"
            sections.card("gearbox (A1)").first() shouldBe "Revision not shown"
            sections.card("bracket (P1)").take(2) shouldContainExactly listOf("Revision A", "Details not shown")
        }

        "the status line" {
            fun text(
                data: ConfigurationData?,
                line: String = "Shown: the latest run.",
            ) = configurationStatusText(ShownConfiguration(data, LastRun.OK, line, false))

            text(null, "The preview is running.") shouldBe "The preview is running."
            text(ConfigurationData.None) shouldBe "Shown: the latest run. That run declared no configuration data."
            text(ConfigurationData.Withheld) shouldBe
                "Shown: the latest run. The configuration data is withheld because the script read values from a " +
                "values file."
            text(ConfigurationData.TooLarge) shouldBe
                "Shown: the latest run. The configuration data is too large to show. The preview is not affected."
            text(ConfigurationData.Unreadable) shouldBe
                "Shown: the latest run. The configuration data of that run could not be read. The preview is not " +
                "affected."
            text(s.data()) shouldBe "Shown: the latest run."
            text(s.data(truncated = true)) shouldBe "Shown: the latest run. Not all entries are shown."
        }
    })
