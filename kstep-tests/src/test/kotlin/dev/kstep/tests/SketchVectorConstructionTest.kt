package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.SketchDxfWriter
import dev.kstep.shape.SketchSvgWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** Construction geometry of a real solved sketch never reaches DXF or SVG (ADR-0136). Needs PlaneGCS to solve. */
class SketchVectorConstructionTest :
    StringSpec({
        val planeGcs = PlaneGcsSolver.availability() is PlaneGcsAvailability.Available
        val prelude =
            """
            val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
            val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
            val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
            val part = product("P") { name = "P"; frameOfReference = setOf(prodCtx) }.getOrThrow()
            val pf = productDefinitionFormation("P-F") { ofProduct = part }.getOrThrow()
            val pd = productDefinition("P-D") { formation = pf; frameOfReference = defCtx }.getOrThrow()
            val solved = sketch {
                val a = point(0.0, 0.0, fixed = true)
                val b = point(10.0, 0.0, fixed = true)
                val c = point(10.0, 5.0, fixed = true)
                line(a, b)
                line(b, c)
                line(a, c, construction = true)
            }.solve()
            """.trimIndent()

        "a construction line is neither a DXF LINE nor an SVG line".config(enabled = planeGcs) {
            val model =
                KStepScriptHost
                    .eval("$prelude\nstepFile(fileName = \"s.step\") { sketchShape(pd, solved) }\n")
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model
            val dxf = SketchDxfWriter.writeAssignments(model.sketches)
            Regex("\r\nLINE\r\n").findAll(dxf).count() shouldBe 2
            val svg = SketchSvgWriter.writeAssignments(model.sketches)
            Regex("<line ").findAll(svg).count() shouldBe 2
            svg.contains("construction") shouldBe false
            dxf.contains("CONSTRUCTION") shouldBe false
        }
    })
