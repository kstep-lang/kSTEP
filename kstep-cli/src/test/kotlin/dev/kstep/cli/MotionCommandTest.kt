package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** The command line of `kstep motion` and the arguments of its worker (ADR-0219). */
class MotionCommandTest :
    StringSpec({
        "a script with joint and format is a motion command" {
            resolveMotionCommand(listOf("a.kstep.kts")) shouldBe CliCommand.Motion("a.kstep.kts", null, false)
            resolveMotionCommand(listOf("--joint", "slide", "a.kstep.kts", "--format", "json")) shouldBe
                CliCommand.Motion("a.kstep.kts", "slide", true)
        }

        "everything else is a usage error that does not echo a values file" {
            for (args in listOf(
                emptyList(),
                listOf("a", "b"),
                listOf("a", "--joint"),
                listOf("a", "--joint", "1x"),
                listOf("a", "--joint", "x", "--joint", "y"),
                listOf("a", "--format", "xml"),
                listOf("a", "--clearance", "1"),
                listOf("a", "--at", "slide=1"),
                listOf("a", "--out", "r"),
                listOf("a", "--standard-values=/geheim"),
            )) {
                val command = resolveMotionCommand(args).shouldBeInstanceOf<CliCommand.UsageError>()
                (command.toString().contains("geheim")) shouldBe false
            }
        }

        "the worker takes exactly the arguments the runner builds" {
            val base = listOf("s.kstep.kts", "--format", "json", "--out", "r")
            MotionWorker.parse(base)!!.first shouldBe CliCommand.Motion("s.kstep.kts", null, true)
            MotionWorker.parse(base + listOf("--joint", "slide"))!!.first.joint shouldBe "slide"
            for (bad in listOf(
                base.dropLast(1),
                base + "x",
                base + listOf("--joint", "a b"),
                base + listOf("--at", "slide"),
                listOf("-s", "--format", "json", "--out", "r"),
                listOf("s", "--format", "xml", "--out", "r"),
                listOf("s", "--out", "r", "--format", "json"),
            )) {
                MotionWorker.parse(bad) shouldBe null
            }
        }
    })
