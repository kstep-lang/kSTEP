package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** The command line of `kstep print-job` (ADR-0222). */
class PrintJobCommandTest :
    StringSpec({
        fun resolve(vararg args: String): CliCommand = resolveCommand(arrayOf("print-job", *args))

        fun usage(vararg args: String): String = resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>().message

        val full =
            listOf(
                "prepare",
                "s",
                "--slicer",
                "p",
                "--profile",
                "c.ini",
                "--volume",
                "0:200,-5:200,0:180.5",
                "--max-nozzle",
                "250",
                "--max-bed",
                "100",
                "--out",
                "job",
            )

        fun with(
            option: String,
            value: String,
        ) = full.toMutableList().also { it[it.indexOf(option) + 1] = value }.toTypedArray()

        "a full prepare command, approve and check" {
            resolve(*full.toTypedArray()) shouldBe
                CliCommand.PrintJobPrepare(
                    "s",
                    "p",
                    "c.ini",
                    PrintLimits(AxisRange(0.0, 200.0), AxisRange(-5.0, 200.0), AxisRange(0.0, 180.5), 250.0, 100.0),
                    "job",
                )
            resolve("approve", "job") shouldBe CliCommand.PrintJobApprove("job")
            resolve("check", "job") shouldBe CliCommand.PrintJobCheck("job")
            resolve("--help") shouldBe CliCommand.ShowCommandHelp("print-job")
            resolve("approve", "--help") shouldBe CliCommand.ShowCommandHelp("print-job")
        }

        "a value is the next argument, also with a leading minus" {
            val command =
                resolve(*with("--volume", "-100:100,-100:100,0:200")).shouldBeInstanceOf<CliCommand.PrintJobPrepare>()
            command.limits.x shouldBe AxisRange(-100.0, 100.0)
            resolve(*with("--out", "-job")).shouldBeInstanceOf<CliCommand.PrintJobPrepare>().outPath shouldBe "-job"
            resolve(*with("--max-bed", "0")).shouldBeInstanceOf<CliCommand.PrintJobPrepare>().limits.maxBed shouldBe 0.0
        }

        "numbers are plain decimals only" {
            for (bad in listOf("NaN", "Infinity", "1e5", "5f", "0x10", " 5", "+5", "", "5.", "1234567890123")) {
                usage(*with("--max-nozzle", bad)) shouldBe "invalid value '${shown(bad)}' for --max-nozzle"
            }
            usage(*with("--max-nozzle", "0")) shouldContain "--max-nozzle"
            usage(*with("--max-bed", "-1")) shouldContain "--max-bed"
            val badVolumes = listOf("0:1,0:1", "0:1,0:1,1:1", "0:1,0:1,2:1", "0:1,0:1,0:NaN", "0:1:2,0:1,0:1", "a")
            for (bad in badVolumes) {
                usage(*with("--volume", bad)) shouldContain "--volume"
            }
        }

        "every option is required and given once" {
            for (option in listOf("--slicer", "--profile", "--volume", "--max-nozzle", "--max-bed", "--out")) {
                val without = full.toMutableList()
                val at = without.indexOf(option)
                without.removeAt(at)
                without.removeAt(at)
                usage(*without.toTypedArray()) shouldContain "missing $option"
                usage(*(full + listOf(option, "x")).toTypedArray()) shouldBe "$option given twice"
            }
            usage("prepare") shouldBe "missing <script.kstep.kts>"
            usage("prepare", "s", "--out") shouldBe "--out needs a value"
        }

        "there is no way around the checks or the terminal" {
            for (option in listOf("--force", "--yes", "--by", "--timeout", "--parameter")) {
                usage(*(full + option).toTypedArray()) shouldBe "unknown option '$option'"
                usage("approve", "job", option) shouldBe "unknown option '$option'"
                usage("check", "job", option) shouldBe "unknown option '$option'"
            }
            usage(*(full + "--standard-values=/geheim").toTypedArray()) shouldNotContain "geheim"
        }

        "unknown actions and extra arguments are usage errors" {
            usage() shouldContain "missing prepare"
            usage("print", "x") shouldContain "unknown action 'print'"
            usage("approve") shouldContain "missing <folder>"
            usage("check", "a", "b") shouldBe "unexpected argument 'b'"
            usage(*(full + "second").toTypedArray()) shouldBe "unexpected argument 'second'"
        }
    })
