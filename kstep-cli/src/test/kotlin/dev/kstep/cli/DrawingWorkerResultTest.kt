package dev.kstep.cli

import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.render.RenderLimits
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
        ) = (
            """{"status":"success","command":"drawing","projection":"third_angle","isoMethod":3,""" +
                """"instances":$instances,""" +
                """"views":[{"view":"front","direction":"front","visible":12,"hidden":4}],"warnings":$warnings,""" +
                """"svgBase64":"$svgB64"$extra}""" + "\n"
        ).toByteArray()

        val invalid = DrawingWorkerResult.Error("read_failed", "the drawing worker returned an invalid result")

        "a valid answer is decoded" {
            val r =
                decodeDrawingWorkerResult(
                    success(warnings = """["kstep drawing: one"]"""),
                ).shouldBeInstanceOf<DrawingWorkerResult.Success>()
            String(r.svg, Charsets.US_ASCII) shouldBe svg
            r.projection shouldBe ProjectionMethod.THIRD_ANGLE
            r.instances shouldBe 3
            r.stats shouldBe listOf(ViewStatLine("front", "front", 12, 4))
            r.warnings shouldBe listOf("kstep drawing: one")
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
    })
