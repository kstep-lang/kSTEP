package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The argument whitelist of the PMI worker (ADR-0164 wave 6h): exactly one plain path, nothing an option parser could take. */
class PmiReadWorkerTest :
    StringSpec({
        "exactly one plain path is accepted" {
            PmiReadWorker.parse(listOf("/w/a.step")) shouldBe "/w/a.step"
            PmiReadWorker.parse(listOf("rel/dir/b.stp")) shouldBe "rel/dir/b.stp"
        }

        "no argument, two arguments and an empty path are refused" {
            PmiReadWorker.parse(emptyList()) shouldBe null
            PmiReadWorker.parse(listOf("a.step", "b.step")) shouldBe null
            PmiReadWorker.parse(listOf("")) shouldBe null
        }

        "anything that looks like an option is refused" {
            PmiReadWorker.parse(listOf("-x")) shouldBe null
            PmiReadWorker.parse(listOf("--output")) shouldBe null
        }

        "control characters are refused" {
            PmiReadWorker.parse(listOf("a\u0000.step")) shouldBe null
            PmiReadWorker.parse(listOf("a\n.step")) shouldBe null
            PmiReadWorker.parse(listOf("a\u001b[31m.step")) shouldBe null
        }

        "the worker is a separate main class and the item cap is the MCP one" {
            PmiReadWorker.MAIN_CLASS shouldBe "dev.kstep.cli.PmiReadWorker"
            PmiReadWorker.MCP_MAX_PMI_ITEMS shouldBe 500
        }
    })
