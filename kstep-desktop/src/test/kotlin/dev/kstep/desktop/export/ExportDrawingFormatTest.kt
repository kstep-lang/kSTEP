package dev.kstep.desktop.export

import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.run.DesktopErrorCodes
import dev.kstep.render.RenderLimits
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path

/** The "SVG drawing" export format (ADR-0168): availability, names, output check, report, arguments, preferences. */
class ExportDrawingFormatTest :
    StringSpec({
        val drawing = ExportFormat.DRAWING_SVG
        val sketches = listOf(SketchAvailability.Present(2), SketchAvailability.Absent, SketchAvailability.Unknown)

        "the drawing is blocked only by a missing native bridge, never by the sketches, and has no sketch hint" {
            for (s in sketches) {
                ExportAvailability.reason(drawing, false, s) shouldBe null
                ExportAvailability.reason(drawing, true, s) shouldBe ExportAvailability.OCCT_REASON
                ExportAvailability.hint(drawing, s) shouldBe null
            }
        }

        "the default name of the drawing has the suffix so that it never collides with the sketch svg" {
            ExportNaming.defaultFileName("part.kstep.kts", drawing) shouldBe "part-drawing.svg"
            ExportNaming.defaultFileName("part.kstep.kts", ExportFormat.SVG) shouldBe "part.svg"
            ExportNaming.defaultFileName("part-drawing.kstep.kts", drawing) shouldBe "part-drawing.svg"
        }

        "a long stem is cut so that the drawing suffix survives" {
            val name = ExportNaming.defaultFileName("a".repeat(300) + ".kstep.kts", drawing)
            name.endsWith("-drawing.svg") shouldBe true
            (name.length - ".svg".length <= ExportNaming.MAX_STEM_CODE_POINTS) shouldBe true
        }

        "changing between the sketch svg and the drawing adds and removes the suffix" {
            ExportNaming.withFormatChange("part.svg", ExportFormat.SVG, drawing) shouldBe "part-drawing.svg"
            ExportNaming.withFormatChange("part-drawing.svg", drawing, ExportFormat.SVG) shouldBe "part.svg"
            ExportNaming.withFormatChange("part.step", ExportFormat.STEP, drawing) shouldBe "part-drawing.svg"
            ExportNaming.withFormatChange("part-drawing.svg", drawing, ExportFormat.STEP) shouldBe "part.step"
            ExportNaming.withFormatChange("part-drawing.svg", ExportFormat.SVG, ExportFormat.DXF) shouldBe
                "part-drawing.dxf"
            ExportNaming.withFormatChange("part-drawing.svg", ExportFormat.SVG, drawing) shouldBe "part-drawing.svg"
        }

        "the state machine retargets the file name on a format change" {
            val dir = Path.of("/tmp/out")
            var state: ExportState = ExportStateMachine.initial(ExportFormat.SVG, dir.resolve("part.svg"))
            state = ExportStateMachine.reduce(state, ExportEvent.ChooseFormat(drawing)).state
            (state as ExportState.Configuring).target shouldBe dir.resolve("part-drawing.svg")
            state = ExportStateMachine.reduce(state, ExportEvent.ChooseFormat(ExportFormat.SVG)).state
            (state as ExportState.Configuring).target shouldBe dir.resolve("part.svg")
        }

        "the worker arguments of the drawing are exactly the seven base arguments" {
            val runner = ExportWorkerRunner(Path.of("unused"), validateModel = { true }, sectionView = { null })
            val args = runner.workerArguments(Path.of("/w/a.kstep.kts"), drawing, Path.of("/s/out.svg"))
            args.size shouldBe 7
            args[1] shouldBe "--format"
            args[2] shouldBe "drawing"
            args.contains("--validate") shouldBe false
            args.contains("--section-view") shouldBe false
        }

        fun check(
            bytes: ByteArray,
            format: ExportFormat = drawing,
        ): ValidationResult {
            val dir = TestSupport.newDir()
            try {
                return ExportOutputValidator.validate(Files.write(dir.resolve("out"), bytes), format)
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "the output check of the drawing needs an svg" {
            check("<svg xmlns=\"x\"></svg>".toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
            check("<?xml version=\"1.0\"?>\n<svg xmlns=\"x\"/>".toByteArray())
                .shouldBeInstanceOf<ValidationResult.Ok>()
            check("ISO-10303-21;".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
            check("<html><svg></svg></html>".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "a drawing above the renderer's limit is refused although the general limit is larger" {
            val dir = TestSupport.newDir()
            try {
                val file = dir.resolve("big.svg")
                RandomAccessFile(file.toFile(), "rw").use {
                    it.write("<svg xmlns=\"x\">".toByteArray())
                    it.setLength(RenderLimits.DRAWING_MAX_SVG_BYTES + 1L)
                }
                val result = ExportOutputValidator.validate(file, drawing)
                result.shouldBeInstanceOf<ValidationResult.Invalid>().reason shouldContain "16 MiB"
                ExportOutputValidator.validate(file, ExportFormat.SVG).shouldBeInstanceOf<ValidationResult.Ok>()
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "a drawing success report gives a note with views and projection" {
            val report =
                ExportReportParser.parse(
                    """{"status":"success","command":"export","format":"drawing","projection":"first_angle",""" +
                        """"isoMethod":1,"instances":1,"views":[{"view":"front"},{"view":"top"},{"view":"side"}],""" +
                        """"warnings":["a","b"],"bytes":10}""",
                    drawing,
                )
            report shouldBe
                ExportReport.ProducedWithNote("Saved the drawing: 3 view(s), first angle projection. 2 warning(s).")
        }

        "a drawing success report with an odd projection or no views is unreadable" {
            ExportReportParser
                .parse("""{"status":"success","projection":"fourth","views":[{"view":"front"}]}""", drawing)
                .shouldBeInstanceOf<ExportReport.Unreadable>()
            ExportReportParser
                .parse("""{"status":"success","projection":"third_angle","views":[]}""", drawing)
                .shouldBeInstanceOf<ExportReport.Unreadable>()
            ExportReportParser
                .parse("""{"status":"success","projection":"third_angle"}""", drawing)
                .shouldBeInstanceOf<ExportReport.Unreadable>()
        }

        "drawing errors name the drawing and say nothing was exported" {
            for (kind in listOf("drawing_no_shape", "drawing_empty", "drawing_limit_exceeded", "drawing_failed")) {
                val report =
                    ExportReportParser.parse(
                        """{"status":"error","errorKind":"$kind","message":"no shape"}""",
                        drawing,
                    )
                val failed = report.shouldBeInstanceOf<ExportReport.Failed>()
                failed.errors.single().code shouldBe DesktopErrorCodes.EXPORT_FAILED
                failed.errors.single().message shouldBe "The drawing could not be made: no shape. Nothing was exported."
            }
        }

        "geometry_unavailable without OCCT is unavailable for the drawing" {
            ExportReportParser
                .parse(
                    """{"status":"error","errorKind":"geometry_unavailable","message":"m",""" +
                        """"occt":{"available":false,"reason":"r"}}""",
                    drawing,
                ).shouldBeInstanceOf<ExportReport.Unavailable>()
        }

        "broken json is unreadable" {
            ExportReportParser.parse("not json", drawing).shouldBeInstanceOf<ExportReport.Unreadable>()
        }

        "the drawing is remembered per script, never as the global last format" {
            val dir = TestSupport.newDir()
            try {
                val config = Files.createDirectory(dir.resolve("config"))
                val store = ExportPreferencesStore(config)
                val key = "%064x".format(1)
                val entry = ScriptExportPreference(drawing, dir, "part-drawing.svg", 1_000)
                store.remember(drawing, dir, key, entry)
                val loaded = store.load()
                loaded.lastFormat shouldBe null
                loaded.scripts shouldBe mapOf(key to entry)
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
