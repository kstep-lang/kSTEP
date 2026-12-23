package dev.kstep.cli

import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.Base64

/** The decoder of the drawing worker's answer (ADR-0167): a hostile or broken answer is read_failed, never an exception. */
class DrawingWorkerResultTest :
    StringSpec({
        val svg = "<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\"/>\n"

        fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.US_ASCII))

        fun success(
            svgB64: String = b64(svg),
            extra: String = "",
            warnings: String = "[]",
            instances: String = "3",
            format: String = "svg",
            field: String = if (format == "pdf") "pdfBase64" else "svgBase64",
        ) = (
            """{"status":"success","command":"drawing","projection":"third_angle","isoMethod":3,""" +
                """"instances":$instances,""" +
                """"views":[{"view":"front","direction":"front","visible":12,"hidden":4}],"warnings":$warnings,""" +
                """"format":"$format","$field":"$svgB64"$extra}""" + "\n"
        ).toByteArray()

        val invalid = DrawingWorkerResult.Error("read_failed", "the drawing worker returned an invalid result")

        "a valid answer is decoded" {
            val r =
                decodeDrawingWorkerResult(
                    success(warnings = """["kstep drawing: one"]"""),
                ).shouldBeInstanceOf<DrawingWorkerResult.Success>()
            String(r.document, Charsets.US_ASCII) shouldBe svg
            r.projection shouldBe ProjectionMethod.THIRD_ANGLE
            r.instances shouldBe 3
            r.stats shouldBe listOf(ViewStatLine("front", "front", 12, 4))
            r.warnings shouldBe listOf("kstep drawing: one")
        }

        val pdf = "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n1 0 obj\nendobj\n%%EOF\n"

        fun b64l(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.ISO_8859_1))

        "a valid PDF answer is decoded when a PDF was requested" {
            val r =
                decodeDrawingWorkerResult(success(svgB64 = b64l(pdf), format = "pdf"), DrawingFormat.PDF)
                    .shouldBeInstanceOf<DrawingWorkerResult.Success>()
            r.format shouldBe DrawingFormat.PDF
            String(r.document, Charsets.ISO_8859_1) shouldBe pdf
        }

        "the child's format must match the request and the field" {
            decodeDrawingWorkerResult(success(svgB64 = b64l(pdf), format = "pdf"), DrawingFormat.SVG) shouldBe invalid
            decodeDrawingWorkerResult(success(), DrawingFormat.PDF) shouldBe invalid
            // a pdf format with the svg field, and the reverse
            decodeDrawingWorkerResult(
                success(svgB64 = b64l(pdf), format = "pdf", field = "svgBase64"),
                DrawingFormat.PDF,
            ) shouldBe
                invalid
            decodeDrawingWorkerResult(success(format = "svg", field = "pdfBase64"), DrawingFormat.SVG) shouldBe invalid
            // no format field at all
            decodeDrawingWorkerResult(
                success().decodeToString().replace("\"format\":\"svg\",", "").toByteArray(),
            ) shouldBe invalid
        }

        "PDF bodies with a wrong header, a missing trailer, a NUL byte or SVG content are invalid" {
            fun pdfCase(body: String) =
                decodeDrawingWorkerResult(success(svgB64 = b64l(body), format = "pdf"), DrawingFormat.PDF)
            pdfCase(pdf.replace("%PDF-1.4", "%PDF-1.7")) shouldBe invalid
            pdfCase(pdf.removeSuffix("%%EOF\n")) shouldBe invalid
            pdfCase(pdf.replace("obj\n", "obj\u0000")) shouldBe invalid
            pdfCase(svg) shouldBe invalid
            pdfCase("") shouldBe invalid
            val big = "A".repeat(((RenderLimits.DRAWING_MAX_PDF_BYTES + 2) / 3) * 4 + 4)
            decodeDrawingWorkerResult(success(svgB64 = big, format = "pdf"), DrawingFormat.PDF) shouldBe invalid
        }

        "broken base64, an empty or non-svg body and a non-ASCII body are invalid" {
            decodeDrawingWorkerResult(success(svgB64 = "***not base64***")) shouldBe invalid
            decodeDrawingWorkerResult(success(svgB64 = "")) shouldBe invalid
            decodeDrawingWorkerResult(success(svgB64 = b64("<html>"))) shouldBe invalid
            val nonAscii = Base64.getEncoder().encodeToString("<svg>\u00e4</svg>".toByteArray(Charsets.UTF_8))
            decodeDrawingWorkerResult(success(svgB64 = nonAscii)) shouldBe invalid
        }

        "an oversized body is rejected by its length before decoding" {
            val tooLong = "A".repeat(((RenderLimits.DRAWING_MAX_SVG_BYTES + 2) / 3) * 4 + 4)
            decodeDrawingWorkerResult(success(svgB64 = tooLong)) shouldBe invalid
        }

        "missing or wrongly typed fields are invalid" {
            decodeDrawingWorkerResult("""{"status":"success","command":"drawing"}""".plus("\n").toByteArray()) shouldBe
                invalid
            decodeDrawingWorkerResult(success(instances = "0")) shouldBe invalid
            decodeDrawingWorkerResult(success(instances = "\"3\"")) shouldBe invalid
            decodeDrawingWorkerResult(success(warnings = "\"x\"")) shouldBe invalid
            decodeDrawingWorkerResult(
                success().decodeToString().replace("third_angle", "fourth").toByteArray(),
            ) shouldBe
                invalid
            decodeDrawingWorkerResult(
                success().decodeToString().replace("\"command\":\"drawing\"", "\"command\":\"import\"").toByteArray(),
            ) shouldBe
                invalid
            decodeDrawingWorkerResult("not json".toByteArray()) shouldBe invalid
            decodeDrawingWorkerResult("[]".toByteArray()) shouldBe invalid
        }

        "an error answer is passed on with its kind, stripped of control characters" {
            val doc =
                """{"status":"error","command":"drawing","errorKind":"not_step",""" +
                    """"message":"bad\u001b[31m file\nname"}""" +
                    "\n"
            val r = decodeDrawingWorkerResult(doc.toByteArray()).shouldBeInstanceOf<DrawingWorkerResult.Error>()
            r.kind shouldBe "not_step"
            r.message shouldNotContain "\u001b"
            r.message shouldNotContain "\n"
        }

        "an error kind of an unexpected shape becomes read_failed, long messages are cut" {
            val doc =
                """{"status":"error","command":"drawing","errorKind":"X; rm -rf","message":"${"m".repeat(1000)}"}""" +
                    "\n"
            val r = decodeDrawingWorkerResult(doc.toByteArray()).shouldBeInstanceOf<DrawingWorkerResult.Error>()
            r.kind shouldBe "read_failed"
            r.message.length shouldBe 300
        }

        "warnings are capped at 100 entries and cleaned" {
            val many = (1..150).joinToString(",", "[", "]") { "\"w$it\\u0007\"" }
            val r =
                decodeDrawingWorkerResult(
                    success(warnings = many),
                ).shouldBeInstanceOf<DrawingWorkerResult.Success>()
            r.warnings.size shouldBe 100
            r.warnings.first() shouldBe "w1"
        }

        val dxf = "0\nSECTION\n2\nHEADER\n0\nENDSEC\n0\nEOF\n"

        fun dxfCase(
            body: String,
            format: String = "dxf",
            field: String = "dxfBase64",
        ) = decodeDrawingWorkerResult(success(svgB64 = b64(body), format = format, field = field), DrawingFormat.DXF)

        "a valid DXF answer is decoded when a DXF was requested" {
            val r = dxfCase(dxf).shouldBeInstanceOf<DrawingWorkerResult.Success>()
            r.format shouldBe DrawingFormat.DXF
            String(r.document, Charsets.US_ASCII) shouldBe dxf
        }

        "DXF answers with the wrong field, format, header, trailer, NUL or non-ASCII byte are invalid" {
            dxfCase(dxf, field = "svgBase64") shouldBe invalid
            dxfCase(dxf, format = "svg") shouldBe invalid
            dxfCase(svg) shouldBe invalid
            dxfCase(dxf.removeSuffix("0\nEOF\n")) shouldBe invalid
            dxfCase(dxf.replace("HEADER", "HEAD\u0000R")) shouldBe invalid
            val nonAscii =
                Base64.getEncoder().encodeToString(
                    dxf.replace("HEADER", "H\u00E4").toByteArray(Charsets.ISO_8859_1),
                )
            decodeDrawingWorkerResult(
                success(svgB64 = nonAscii, format = "dxf", field = "dxfBase64"),
                DrawingFormat.DXF,
            ) shouldBe
                invalid
            decodeDrawingWorkerResult(
                success(svgB64 = b64(dxf), format = "dxf", field = "dxfBase64"),
                DrawingFormat.PDF,
            ) shouldBe
                invalid
            val big = "A".repeat(((RenderLimits.DRAWING_MAX_DXF_BYTES + 2) / 3) * 4 + 4)
            decodeDrawingWorkerResult(
                success(svgB64 = big, format = "dxf", field = "dxfBase64"),
                DrawingFormat.DXF,
            ) shouldBe
                invalid
        }
    })
