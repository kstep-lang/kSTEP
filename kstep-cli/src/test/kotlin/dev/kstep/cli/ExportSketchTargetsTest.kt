package dev.kstep.cli

import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.ScriptExportFormat
import dev.kstep.script.ScriptExportTarget
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** `produceSketchTarget` (ADR-0136): pure, hand-built curves, no OCCT and no PlaneGCS. */
class ExportSketchTargetsTest :
    StringSpec({
        val prelude =
            """
            val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
            val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
            val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
            val part = product("P") { name = "P"; frameOfReference = setOf(prodCtx) }.getOrThrow()
            val pf = productDefinitionFormation("P-F") { ofProduct = part }.getOrThrow()
            val pd = productDefinition("P-D") { formation = pf; frameOfReference = defCtx }.getOrThrow()
            """.trimIndent()

        fun model(body: String): KStepModel =
            KStepScriptHost
                .eval("$prelude\nstepFile(fileName = \"s.step\") { $body }\n")
                .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                .model

        val withSketch =
            model(
                "sketchShape(SketchAssignment(pd, listOf(" +
                    "SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(10.0, 5.0)), " +
                    "SketchCurve.Circle(ProfilePoint(3.0, 3.0), 2.0)), \"<evil>\"))",
            )
        val dxf = ScriptExportTarget(ScriptExportFormat.DXF, "a.dxf")
        val svg = ScriptExportTarget(ScriptExportFormat.SVG, "a.svg")

        "a registered sketch gives DXF and SVG bytes without any user text" {
            val d = produceSketchTarget(withSketch, dxf).shouldBeInstanceOf<SketchProduction.Ok>().produced
            d.target shouldBe dxf
            val dxfText = String(d.bytes, Charsets.UTF_8)
            dxfText shouldContain "AC1009"
            dxfText shouldContain "\r\nCIRCLE\r\n"
            dxfText shouldNotContain "evil"
            val s = produceSketchTarget(withSketch, svg).shouldBeInstanceOf<SketchProduction.Ok>().produced
            String(s.bytes, Charsets.UTF_8) shouldContain "<circle cx=\"3\" cy=\"-3\" r=\"2\"/>"
            s.meshExport shouldBe null
        }

        "no sketch is sketch_required, also for a model with other content" {
            for (m in listOf(model(""), model("root(pd)"))) {
                for (t in listOf(dxf, svg)) {
                    val failed = produceSketchTarget(m, t).shouldBeInstanceOf<SketchProduction.Failed>()
                    failed.kind shouldBe ExportTargetsErrorKind.SKETCH_REQUIRED
                    failed.kind.id shouldBe "sketch_required"
                    failed.message shouldContain "nothing was written"
                }
            }
        }

        "a number the writer refuses is sketch_export_failed and names the curve, not the user text" {
            val m =
                model(
                    "sketchShape(SketchAssignment(pd, listOf(" +
                        "SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(Double.NaN, 5.0))), \"<evil>\"))",
                )
            val failed = produceSketchTarget(m, dxf).shouldBeInstanceOf<SketchProduction.Failed>()
            failed.kind shouldBe ExportTargetsErrorKind.SKETCH_EXPORT_FAILED
            failed.message shouldContain "curve 0 (line)"
            failed.message shouldNotContain "evil"
        }

        "the output is deterministic" {
            val a = produceSketchTarget(withSketch, dxf).shouldBeInstanceOf<SketchProduction.Ok>().produced.bytes
            val b = produceSketchTarget(withSketch, dxf).shouldBeInstanceOf<SketchProduction.Ok>().produced.bytes
            a.contentEquals(b) shouldBe true
        }
    })
