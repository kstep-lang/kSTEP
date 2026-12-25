package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** The `--measure` flag of the export worker whitelist (ADR-0188): step only, fixed position, never twice. */
class DesktopExportWorkerMeasureTest :
    StringSpec({
        val request =
            SectionViewRequest(
                "kSTEP section X 40 %",
                listOf(SectionViewPlane(8.0, 0.0, -1.5e-7, -1.0, 0.0, 0.0)),
                SectionViewCamera(-100.0, 5.0, 5.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 105.0, 60.0),
            )
        val spec = SectionViewArg.format(request)

        fun parse(
            format: String,
            vararg more: String,
        ) = DesktopExportWorker.parse(
            listOf("a.kstep.kts", "--format", format, "--out", "/tmp/o", "--output", "json") + more,
        )

        "--measure is accepted for step and sets the flag" {
            parse("step").shouldBeInstanceOf<CliCommand.Export>().measure shouldBe false
            parse("step", "--measure").shouldBeInstanceOf<CliCommand.Export>().measure shouldBe true
        }

        "--measure goes before --validate" {
            val command = parse("step", "--measure", "--validate").shouldBeInstanceOf<CliCommand.Export>()
            command.measure shouldBe true
            command.validate shouldBe true
            parse("step", "--validate", "--measure") shouldBe null
        }

        "--measure after --section-view is accepted, before it is refused" {
            val combined = parse("step", "--section-view", spec, "--measure").shouldBeInstanceOf<CliCommand.Export>()
            combined.measure shouldBe true
            combined.sectionView shouldBe request
            parse("step", "--section-view", spec, "--measure", "--validate")
                .shouldBeInstanceOf<CliCommand.Export>()
                .validate shouldBe true
            parse("step", "--measure", "--section-view", spec) shouldBe null
        }

        "--measure twice or with another format is refused" {
            parse("step", "--measure", "--measure") shouldBe null
            for (format in listOf("glb", "stl", "3mf", "dxf", "svg", "drawing")) {
                parse(format, "--measure") shouldBe null
            }
            parse("step", "--measure", "x") shouldBe null
            parse("step", "--meassure") shouldBe null
        }
    })
