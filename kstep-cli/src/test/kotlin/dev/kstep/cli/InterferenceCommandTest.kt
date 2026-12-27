package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** The command line of `kstep interference` (ADR-0216). */
class InterferenceCommandTest :
    StringSpec({
        fun resolve(vararg args: String): CliCommand = resolveCommand(arrayOf("interference", *args))

        fun usage(vararg args: String): String = resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>().message

        "the defaults are clearance 0 and the text format" {
            resolve("s") shouldBe CliCommand.Interference("s", 0.0, false)
            resolve("--format", "json", "s", "--clearance", "0.5") shouldBe CliCommand.Interference("s", 0.5, true)
            resolve("s", "--clearance", "-0.0", "--format", "text") shouldBe CliCommand.Interference("s", 0.0, false)
            resolve("s", "--clearance", "1e6") shouldBe CliCommand.Interference("s", 1e6, false)
            resolve("--help") shouldBe CliCommand.ShowCommandHelp("interference")
        }

        "malformed command lines are usage errors" {
            usage() shouldBe "missing <script.kstep.kts>"
            usage("a", "b") shouldBe "unexpected argument 'b'"
            usage("s", "--clearance") shouldBe "--clearance needs a value"
            for (bad in listOf("NaN", "Infinity", "-Infinity", "-1", "1000001", "x", "")) {
                usage("s", "--clearance", bad) shouldBe "invalid value '$bad' for --clearance"
            }
            usage("s", "--clearance", "1", "--clearance", "1") shouldBe "--clearance given twice"
            usage("s", "--format", "csv") shouldBe "invalid value 'csv' for --format"
            usage("s", "--format", "json", "--format", "json") shouldBe "--format given twice"
            usage("s", "--standard-values", "v.json") shouldBe "unknown option '--standard-values'"
            usage("s", "--out", "r.json") shouldBe "unknown option '--out'"
        }

        "the worker accepts exactly its own argument list" {
            val good = listOf("s", "--clearance", "0.5", "--format", "json", "--out", "r")
            InterferenceWorker.parse(good)!!.first shouldBe CliCommand.Interference("s", 0.5, true)
            InterferenceWorker.parse(good.dropLast(1)) shouldBe null
            InterferenceWorker.parse(good.toMutableList().also { it[2] = "NaN" }) shouldBe null
            InterferenceWorker.parse(good.toMutableList().also { it[4] = "xml" }) shouldBe null
            InterferenceWorker.parse(good.toMutableList().also { it[0] = "-s" }) shouldBe null
        }
    })
