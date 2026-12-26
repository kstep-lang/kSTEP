package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The argument whitelist of the `bill_of_materials` worker of the MCP server (ADR-0212). */
class McpBomWorkerTest :
    StringSpec({
        val good = listOf("/w/a.kstep.kts", "--out", "/t/bom.json")

        "exactly one form is accepted, without values files and totals" {
            McpBomWorker.parse(good) shouldBe
                CliCommand.Bom("/w/a.kstep.kts", BomFormat.JSON, "/t/bom.json", false)
        }

        "everything else is refused" {
            val bad =
                listOf(
                    emptyList(),
                    good.dropLast(1),
                    good + "x",
                    good + listOf("--standard-values", "v.json"),
                    good + "--totals",
                    listOf("/w/a.kstep.kts", "--standard-values", "/t/bom.json"),
                    listOf("/w/a.kstep.kts", "--out", "/t/bom.csv"),
                    listOf("/w/a.kstep.kts", "--out", "-bom.json"),
                    listOf("-script", "--out", "/t/bom.json"),
                    listOf("", "--out", "/t/bom.json"),
                )
            bad.map { McpBomWorker.parse(it) } shouldBe List(bad.size) { null }
        }
    })
