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
            sections.card("Part or assembly bracket (P1), revision B") shouldContainExactly
                listOf(
                    "Revision B · approved",
                    "wider",
                    "Approved by Ada Lovelace (id al), ACME, role quality",
                    "Approval date: 2026-03-01",
                    "Earlier revisions: A",
                    "Change requests: CR-7",
                )
            sections.card("Assembly gearbox (A1)") shouldContainExactly
                listOf(
                    "No revision declared",
                    "Uses bracket (P1), revision B, usage U1",
                    "  Effectivity E1: serial numbers 100 to 200",
                    "  Effectivity E2: no range stated",
                )
            sections.card("Change request CR-7: wider slot") shouldContainExactly
                listOf(
                    "Requester: Grace Hopper (id gh), ACME",
                    "Affects: bracket (P1), revision B",
                    "Ordered by CO-2",
                )
            sections.card("Change order CO-2: do it") shouldContainExactly listOf("Requests: CR-7")
            sections.card("Configuration item CI-1: base") shouldContainExactly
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
            cards.map { it.title } shouldContainExactly
                listOf("Part or assembly bracket (P1), revision B", "Part or assembly bracket (P1), revision A")
            cards[1].lines.map { it.text } shouldContainExactly
                listOf(
                    "Revision A · withdrawn",
                    "wider",
                    "Approver: Ada Lovelace (id al), ACME, role quality",
                    "Approval date: 2026-03-01",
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
            configurationCards(data).card("Assembly pin (no product id)") shouldContainExactly
                listOf(
                    "No revision declared · status not stated",
                    "Earlier revisions: (2 of 4 shown)",
                    "  A: first",
                    "  B",
                    "Uses pin (no product id)",
                    "  Effectivity a: serial numbers from 1",
                    "  Effectivity b: lot L7, size 50",
                    "  Effectivity c: dates from X until Y",
                    "  Effectivity d: dates from X",
                    "  Effectivity e: dates until Y",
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
            sections.first().note shouldBe "revision records: 0 of 412 shown"
            sections.card("Assembly gearbox (A1)").first() shouldBe "Revision not shown"
            sections.card("Assembly bracket (P1), revision A").first() shouldBe "Details not shown"
        }

        "a formation without an item says nothing about its revision unless none is declared" {
            val data =
                s.data(
                    items = s.list(),
                    usages = s.list(ConfigurationUsage("1", s.bracketA, s.bracketB, "E", null)),
                    requests = s.list(),
                )
            val sections = configurationCards(data)
            sections.card("Assembly bracket (P1), revision A").first() shouldBe
                "Uses bracket (P1), revision B, usage 1"
            sections.first().note shouldBe null
        }

        "the counts name every section, leave out empty ones and say what is cut" {
            configurationCounts(s.data()) shouldBe
                "Parts and assemblies: 2 · Change requests: 1 · Change orders: 1 · Configuration items: 1"
            val cut =
                s.data(
                    items = s.list(s.item(), total = 412),
                    usages = s.list(ConfigurationUsage("U", s.gearbox, s.bracketB, "E", null), total = 9),
                    requests = s.list(ConfigurationRequest("CR-1", "x", null, s.list()), total = 240),
                    orders = s.list(total = 0),
                    configurations = s.list(),
                )
            configurationCounts(cut) shouldBe
                "Parts and assemblies: 2 cards (revision records: 1 of 412 shown; effectivity records: 1 of 9 shown)" +
                " · Change requests: 1 of 240 shown"
            val usagesOnly =
                s.data(
                    items = s.list(),
                    usages = s.list(ConfigurationUsage("U", s.gearbox, s.bracketB, "E", null), total = 9),
                    requests = s.list(),
                    orders = s.list(),
                    configurations = s.list(),
                )
            configurationCounts(usagesOnly) shouldBe
                "Parts and assemblies: 1 card (effectivity records: 1 of 9 shown)"
            configurationCards(usagesOnly).first().note shouldBe "effectivity records: 1 of 9 shown"
        }

        "a long file name keeps its start and end, invisible characters are never raw" {
            val long = "gearbox_".padEnd(188, 'x') + "_v2.kstep.kts"
            val label = configurationFileLabel(long)
            (label.length <= 40) shouldBe true
            label.startsWith("gearbox_") shouldBe true
            label.endsWith("_v2.kstep.kts") shouldBe true
            val pairs = configurationFileLabel("\uD83D\uDE00".repeat(60))
            pairs.indices.all { i ->
                when {
                    pairs[i].isHighSurrogate() -> pairs.getOrNull(i + 1)?.isLowSurrogate() == true
                    pairs[i].isLowSurrogate() -> pairs.getOrNull(i - 1)?.isHighSurrogate() == true
                    else -> true
                }
            } shouldBe true
            val hostile = configurationFileLabel("a\u202Eb\u0007c.kstep.kts")
            hostile.contains('\u202E') shouldBe false
            hostile.contains('\u0007') shouldBe false
            hostile.contains("U+202E") shouldBe true
        }

        "the status line of the latest run" {
            fun text(
                data: ConfigurationData?,
                line: String = "The latest run finished.",
            ) = configurationStatusText(ShownConfiguration(data, LastRun.OK, line, false))

            text(null, "The preview is running.") shouldBe "The preview is running."
            text(ConfigurationData.None) shouldBe "The latest run finished. It declared no configuration data."
            text(ConfigurationData.Withheld) shouldBe
                "The latest run finished. The configuration data is withheld because the script read values from a " +
                "values file."
            text(ConfigurationData.TooLarge) shouldBe
                "The latest run finished. The configuration data is too large to show. The preview is not affected."
            text(ConfigurationData.Unreadable) shouldBe
                "The latest run finished. Its configuration data could not be read. Run the script again; if this " +
                "stays, report it as a bug. The preview is not affected."
            text(s.data(), "Shown: the latest run.") shouldBe "Shown: the latest run."
            text(s.data(truncated = true), "Shown: the latest run.") shouldBe
                "Shown: the latest run. Not all entries are shown."
        }

        "old data is called old first and the reason names the last successful run" {
            fun failed(data: ConfigurationData) =
                configurationStatusText(ShownConfiguration(data, LastRun.FAILED, "The last run failed.", false))

            failed(ConfigurationData.None) shouldBe
                "Not current. The last run failed. The last successful run declared no configuration data."
            failed(ConfigurationData.Unreadable) shouldBe
                "Not current. The last run failed. The configuration data of the last successful run could not be " +
                "read. Run the script again; if this stays, report it as a bug."
            failed(ConfigurationData.Withheld) shouldBe
                "Not current. The last run failed. In the last successful run the script read values from a values " +
                "file, so its configuration data is withheld."
            failed(ConfigurationData.TooLarge) shouldBe
                "Not current. The last run failed. The configuration data of the last successful run is too large " +
                "to show."
            failed(s.data(truncated = true)) shouldBe
                "Not current. The last run failed. Not all entries are shown."
            configurationStatusText(
                ShownConfiguration(ConfigurationData.Unreadable, LastRun.RUNNING, "The preview is running.", false),
            ) shouldBe
                "Not current. The preview is running. The configuration data of the last successful run could not " +
                "be read. If this stays after this run, report it as a bug."
            configurationStatusText(
                ShownConfiguration(
                    ConfigurationData.None,
                    LastRun.WAITING,
                    "The script was not run again.",
                    false,
                ),
            ) shouldBe
                "Not current. The script was not run again. The last successful run declared no configuration data."
            configurationStatusText(
                ShownConfiguration(
                    ConfigurationData.None,
                    LastRun.OK,
                    "The script has changed since this run.",
                    true,
                ),
            ) shouldBe
                "Not current. The script has changed since this run. The last successful run declared no " +
                "configuration data."
        }
    })
