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

        val pdf = ExportFormat.DRAWING_PDF
        val pdfBytes = "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n1 0 obj\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)

        "the PDF drawing follows the SVG drawing in the dialog order, with the pdf worker id" {
            val all = ExportFormat.ALL
            all.indexOf(pdf) shouldBe all.indexOf(drawing) + 1
            pdf.workerId shouldBe "drawing-pdf"
            pdf.label shouldBe "PDF drawing"
            pdf.extension shouldBe ".pdf"
            pdf.kind shouldBe FormatKind.DRAWING
            all.map { it.workerId }.toSet().size shouldBe all.size
        }

        "the PDF drawing is blocked only by a missing native bridge" {
            for (s in sketches) {
                ExportAvailability.reason(pdf, false, s) shouldBe null
                ExportAvailability.reason(pdf, true, s) shouldBe ExportAvailability.OCCT_REASON
            }
        }

        "names of the PDF drawing keep the drawing suffix and the pdf extension" {
            ExportNaming.defaultFileName("part.kstep.kts", pdf) shouldBe "part-drawing.pdf"
            ExportNaming.defaultFileName("my.v2.kstep.kts", pdf) shouldBe "my.v2-drawing.pdf"
            ExportNaming.withFormatChange("part-drawing.svg", drawing, pdf) shouldBe "part-drawing.pdf"
            ExportNaming.withFormatChange("part-drawing.pdf", pdf, drawing) shouldBe "part-drawing.svg"
            ExportNaming.withFormatChange("part.step", ExportFormat.STEP, pdf) shouldBe "part-drawing.pdf"
            ExportNaming.withFormatChange("part-drawing.pdf", pdf, ExportFormat.STEP) shouldBe "part.step"
            ExportNaming.withFormatChange("part-drawing.pdf", pdf, ExportFormat.SVG) shouldBe "part.svg"
            ExportNaming.withExtension("x.pdf", ExportFormat.STEP) shouldBe "x.step"
            ExportNaming.withExtension("x.svg", pdf) shouldBe "x.pdf"
        }

        "the worker arguments of the PDF drawing carry the pdf worker id" {
            val runner = ExportWorkerRunner(Path.of("unused"), validateModel = { true }, sectionView = { null })
            val args = runner.workerArguments(Path.of("/w/a.kstep.kts"), pdf, Path.of("/s/out.pdf"))
            args.size shouldBe 7
            args[2] shouldBe "drawing-pdf"
            args.contains("--validate") shouldBe false
        }

        "the output check of the PDF drawing needs header and trailer" {
            check(pdfBytes, pdf).shouldBeInstanceOf<ValidationResult.Ok>()
            check(pdfBytes.copyOf(pdfBytes.size - 3), pdf).shouldBeInstanceOf<ValidationResult.Invalid>()
            check("%PDF-1.7\n%%EOF\n".toByteArray(), pdf).shouldBeInstanceOf<ValidationResult.Invalid>()
            check("<svg xmlns=\"x\"></svg>".toByteArray(), pdf).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(pdfBytes, drawing).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(pdfBytes, ExportFormat.STEP).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "a PDF drawing above the PDF limit is refused" {
            val dir = TestSupport.newDir()
            try {
                val file = dir.resolve("big.pdf")
                RandomAccessFile(file.toFile(), "rw").use {
                    it.write("%PDF-1.4\n".toByteArray())
                    it.setLength(RenderLimits.DRAWING_MAX_PDF_BYTES + 1L)
                }
                ExportOutputValidator
                    .validate(
                        file,
                        pdf,
                    ).shouldBeInstanceOf<ValidationResult.Invalid>()
                    .reason shouldContain
                    "16 MiB"
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "a PDF drawing success report gives the same note as the SVG drawing" {
            val report =
                ExportReportParser.parse(
                    """{"status":"success","command":"export","format":"drawing","documentFormat":"pdf",""" +
                        """"projection":"third_angle","isoMethod":3,"instances":1,"views":[{"view":"front"}],""" +
                        """"warnings":[],"bytes":10}""",
                    pdf,
                )
            report.shouldBeInstanceOf<ExportReport.ProducedWithNote>()
        }

        val dxfDrawing = ExportFormat.DRAWING_DXF
        val dxfBytes = "0\nSECTION\n2\nHEADER\n0\nENDSEC\n0\nEOF\n".toByteArray(Charsets.US_ASCII)

        "the DXF drawing is distinct from the sketch DXF: own worker id, drawing kind" {
            dxfDrawing.workerId shouldBe "drawing-dxf"
            dxfDrawing.extension shouldBe ".dxf"
            dxfDrawing.kind shouldBe FormatKind.DRAWING
            ExportFormat.DXF.workerId shouldBe "dxf"
            ExportFormat.DXF.kind shouldBe FormatKind.SKETCH
            ExportFormat.ALL
                .map { it.workerId }
                .toSet()
                .size shouldBe ExportFormat.ALL.size
        }

        "names of the DXF drawing keep the drawing suffix, the sketch DXF does not" {
            ExportNaming.defaultFileName("part.kstep.kts", dxfDrawing) shouldBe "part-drawing.dxf"
            ExportNaming.withFormatChange("part.dxf", ExportFormat.DXF, dxfDrawing) shouldBe "part-drawing.dxf"
            ExportNaming.withFormatChange("part-drawing.dxf", dxfDrawing, ExportFormat.DXF) shouldBe "part.dxf"
            ExportNaming.withFormatChange("part-drawing.pdf", pdf, dxfDrawing) shouldBe "part-drawing.dxf"
        }

        "the worker arguments of the DXF drawing carry the drawing-dxf id" {
            val runner = ExportWorkerRunner(Path.of("unused"), validateModel = { true }, sectionView = { null })
            val args = runner.workerArguments(Path.of("/w/a.kstep.kts"), dxfDrawing, Path.of("/s/out.dxf"))
            args[2] shouldBe "drawing-dxf"
            args.contains("--validate") shouldBe false
        }

        "the output check of the DXF drawing needs opening and EOF and applies by format" {
            check(dxfBytes, dxfDrawing).shouldBeInstanceOf<ValidationResult.Ok>()
            check(dxfBytes.copyOf(dxfBytes.size - 3), dxfDrawing).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(pdfBytes, dxfDrawing).shouldBeInstanceOf<ValidationResult.Invalid>()
            check("<svg xmlns=\"x\"></svg>".toByteArray(), dxfDrawing).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "a DXF drawing above the DXF limit is refused" {
            val dir = TestSupport.newDir()
            try {
                val file = dir.resolve("big.dxf")
                RandomAccessFile(file.toFile(), "rw").use {
                    it.write("0\nSECTION\n".toByteArray())
                    it.setLength(RenderLimits.DRAWING_MAX_DXF_BYTES + 1L)
                }
                ExportOutputValidator
                    .validate(file, dxfDrawing)
                    .shouldBeInstanceOf<ValidationResult.Invalid>()
                    .reason shouldContain "16 MiB"
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
