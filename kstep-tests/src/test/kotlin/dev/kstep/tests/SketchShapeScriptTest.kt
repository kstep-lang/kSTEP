package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.sketch.SketchCurve
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** `sketchShape(...)` and `SolvedSketch.drag(...)` inside scripts (ADR-0130). */
class SketchShapeScriptTest :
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
            val line = SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(3.0, 4.0))
            """.trimIndent()

        fun eval(body: String) = KStepScriptHost.eval("$prelude\n$body\n")

        "sketchShape registers one sketch without touching roots or shapes" {
            val outcome =
                eval("stepFile(fileName = \"s.step\") {\n sketchShape(SketchAssignment(pd, listOf(line), \"w\"))\n}")
            val model = outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
            model.sketches.size shouldBe 1
            model.roots shouldBe emptyList()
            model.shapes shouldBe emptyList()
            model.hasSketch shouldBe true
            model.hasGeometry shouldBe false
            model.sketchSourceLines.single() shouldBe prelude.lines().size + 2
        }

        "a model without sketchShape has no sketch" {
            val model =
                eval("stepFile(fileName = \"s.step\") { root(pd) }")
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model
            model.hasSketch shouldBe false
        }

        "two sketchShape calls register two sketches" {
            val model =
                eval(
                    "stepFile(fileName = \"s.step\") { sketchShape(SketchAssignment(pd, listOf(line))); " +
                        "sketchShape(SketchAssignment(pd, listOf(line))) }",
                ).shouldBeInstanceOf<KStepScriptOutcome.Success>().model
            model.sketches.size shouldBe 2
            model.sketchSourceLines.size shouldBe 2
            model.roots.isEmpty() shouldBe true
            model.shapes.isEmpty() shouldBe true
        }

        "a dragged sketch is exported from the new solution".config(enabled = planeGcs) {
            val outcome =
                eval(
                    """
                    lateinit var tip: SketchPointRef
                    val solved = sketch { val a = point(0.0, 0.0, fixed = true); tip = point(10.0, 0.0); line(a, tip); horizontal(a, tip) }
                        .solve(requireFullyConstrained = false)
                    val moved = solved.drag(tip, 20.0, 0.0)
                    stepFile(fileName = "s.step") { sketchShape(pd, moved.solved) }
                    """.trimIndent(),
                )
            val sketch =
                outcome
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model.sketches
                    .single()
            val ends = sketch.curves.filterIsInstance<SketchCurve.Line>().flatMap { listOf(it.start, it.end) }
            ends.any { it.x == 20.0 && it.y == 0.0 } shouldBe true
            ends.any { it.x == 10.0 && it.y == 0.0 } shouldBe false
        }
    })
