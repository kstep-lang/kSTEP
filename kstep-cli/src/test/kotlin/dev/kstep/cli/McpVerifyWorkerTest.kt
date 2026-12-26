package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate

/** The argument whitelist of the `verify` worker of the MCP server (ADR-0199). */
class McpVerifyWorkerTest :
    StringSpec({
        val good = listOf("/w/a.kstep.kts", "--as-of", "2026-01-31", "--out", "/t/report.json")

        "exactly one form is accepted" {
            McpVerifyWorker.parse(good) shouldBe
                CliCommand.Verify("/w/a.kstep.kts", LocalDate.of(2026, 1, 31), "/t/report.json")
        }

        "everything else is refused" {
            val bad =
                listOf(
                    emptyList(),
                    good.dropLast(1),
                    good + "x",
                    listOf("/w/a.kstep.kts", "--out", "/t/report.json", "--as-of", "2026-01-31"),
                    listOf("/w/a.kstep.kts", "--as-of", "2026-01-31", "--as-of", "2026-01-31"),
                    listOf("/w/a.kstep.kts", "--out", "/t/report.json", "--out", "/t/report.json"),
                    listOf("/w/a.kstep.kts", "--as-of", "today", "--out", "/t/report.json"),
                    listOf("-script", "--as-of", "2026-01-31", "--out", "/t/report.json"),
                    listOf("", "--as-of", "2026-01-31", "--out", "/t/report.json"),
                    listOf("/w/a.kstep.kts", "--as-of", "2026-01-31", "--out", "/t/report.txt"),
                )
            bad.map { McpVerifyWorker.parse(it) } shouldBe List(bad.size) { null }
        }
    })
