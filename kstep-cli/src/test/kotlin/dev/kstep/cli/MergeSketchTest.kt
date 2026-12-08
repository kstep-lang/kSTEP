package dev.kstep.cli

import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

class MergeSketchTest :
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

        fun model(curves: String): KStepModel =
            KStepScriptHost
                .eval("$prelude\nstepFile(fileName = \"s.step\") { sketchShape(SketchAssignment(pd, $curves)) }\n")
                .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                .model

        "mergeSketch writes wireframe text for hand-built curves" {
            val text =
                mergeSketch(model("listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(3.0, 4.0)))"))
                    .getOrThrow()
            text shouldContain "GEOMETRIC_CURVE_SET"
        }

        "mergeSketch fails closed on a non-finite coordinate" {
            val r =
                mergeSketch(
                    model("listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(Double.NaN, 4.0)))"),
                )
            r.exceptionOrNull().shouldBeInstanceOf<GeometryExportFailure>()
        }

        "mergeSketch fails closed on an out-of-range coordinate" {
            val r =
                mergeSketch(model("listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(1e9, 4.0)))"))
            r.isFailure shouldBe true
        }

        "mergeSketch fails closed on an empty sketch and on too many curves" {
            mergeSketch(model("emptyList()")).isFailure shouldBe true
            mergeSketch(
                model("List(10_001) { SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(1.0 + it, 1.0)) }"),
            ).isFailure shouldBe true
        }
    })
