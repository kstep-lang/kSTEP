package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** `--parameters-file` and `--part-report` of the export worker (ADR-0193): strict order, `step` only, internal only. */
class DesktopExportWorkerParametersTest :
    StringSpec({
        fun base(format: String) = listOf("a.kstep.kts", "--format", format, "--out", "o.step", "--output", "json")

        fun parse(
            vararg extra: String,
            format: String = "step",
        ) = DesktopExportWorker.parse(base(format) + extra)

        "the new flags are accepted in their fixed place" {
            val all =
                parse("--measure", "--parameters-file", "p.json", "--part-report", "--validate")
                    .shouldBeInstanceOf<CliCommand.Export>()
            all.measure shouldBe true
            all.validate shouldBe true
            all.parametersFile shouldBe "p.json"
            all.partReport shouldBe true
            all.parameters shouldBe emptyMap()
            parse("--part-report").shouldBeInstanceOf<CliCommand.Export>().partReport shouldBe true
            parse("--parameters-file", "p").shouldBeInstanceOf<CliCommand.Export>().parametersFile shouldBe "p"
            val old = parse("--measure").shouldBeInstanceOf<CliCommand.Export>()
            old.parametersFile.shouldBeNull()
            old.partReport shouldBe false
        }

        "a wrong order, a repeat or an unusable path is refused" {
            parse("--part-report", "--parameters-file", "p").shouldBeNull()
            parse("--parameters-file", "p", "--measure").shouldBeNull()
            parse("--validate", "--part-report").shouldBeNull()
            parse("--part-report", "--part-report").shouldBeNull()
            parse("--parameters-file", "p", "--parameters-file", "q").shouldBeNull()
            parse("--parameters-file").shouldBeNull()
            parse("--parameters-file", "--validate").shouldBeNull()
            parse("--parameters-file", "").shouldBeNull()
            parse("--parameters-file", "-p").shouldBeNull()
            parse("--parameters-file", "p\u0001").shouldBeNull()
        }

        "other formats refuse the new flags" {
            for (format in listOf("glb", "stl", "3mf", "dxf", "svg", "drawing", "drawing-pdf")) {
                parse("--part-report", format = format).shouldBeNull()
                parse("--parameters-file", "p", format = format).shouldBeNull()
            }
        }

        "the public export command knows neither flag" {
            for (args in listOf(listOf("--part-report"), listOf("--parameters-file", "p"))) {
                resolveCommand((listOf("export", "a.kstep.kts") + args).toTypedArray()) shouldBe
                    CliCommand.UsageError("export", "unknown option '${args.first()}'")
            }
        }
    })
