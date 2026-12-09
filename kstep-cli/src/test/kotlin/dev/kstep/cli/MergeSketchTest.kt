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

        // Welle L2 (ADR-0132): several sketches, sketches next to root(...)
        val multiPrelude =
            prelude +
                """

                fun pdOf(id: String) = productDefinition("${'$'}id-D") {
                    formation = productDefinitionFormation("${'$'}id-F") {
                        ofProduct = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    }.getOrThrow()
                    frameOfReference = defCtx
                }.getOrThrow()
                val ok = "listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(3.0, 4.0)))"
                val rect = listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(3.0, 4.0)))
                """.trimIndent()

        fun multi(body: String): KStepModel =
            KStepScriptHost
                .eval("$multiPrelude\nstepFile(fileName = \"s.step\") { $body }\n")
                .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                .model

        fun count(
            text: String,
            entity: String,
        ) = Regex("=$entity\\(").findAll(text).count()

        "two sketches give two curve sets, two product definition shapes and one application protocol definition" {
            val text =
                mergeSketch(
                    multi(
                        "sketchShape(SketchAssignment(pdOf(\"A\"), rect, \"a\")); " +
                            "sketchShape(SketchAssignment(pdOf(\"B\"), rect, \"b\"))",
                    ),
                ).getOrThrow()
            count(text, "GEOMETRIC_CURVE_SET") shouldBe 2
            count(text, "PRODUCT_DEFINITION_SHAPE") shouldBe 2
            count(text, "APPLICATION_PROTOCOL_DEFINITION") shouldBe 1
            count(text, "PRODUCT_RELATED_PRODUCT_CATEGORY") shouldBe 1
        }

        "a sketch next to a root writes both products, the sketch product once" {
            val text =
                mergeSketch(
                    multi("val s = pdOf(\"S\"); root(s); root(pdOf(\"R\")); sketchShape(SketchAssignment(s, rect))"),
                ).getOrThrow()
            count(text, "PRODUCT_DEFINITION") shouldBe 2
            count(text, "GEOMETRIC_CURVE_SET") shouldBe 1
        }

        "the same product definition in two sketches fails closed" {
            val r =
                mergeSketch(
                    multi(
                        "val p = pdOf(\"X\"); sketchShape(SketchAssignment(p, rect)); sketchShape(SketchAssignment(p, rect))",
                    ),
                )
            r.exceptionOrNull().shouldBeInstanceOf<GeometryExportFailure>().message!! shouldContain "X-D"
        }

        "more than 256 sketches fail closed" {
            val r = mergeSketch(multi("repeat(257) { sketchShape(SketchAssignment(pdOf(\"S${'$'}it\"), rect)) }"))
            r.exceptionOrNull().shouldBeInstanceOf<GeometryExportFailure>().message!! shouldContain "too many sketches"
        }

        "more than 50000 curves in total fail closed" {
            val r =
                mergeSketch(
                    multi(
                        "val many = List(10_000) { " +
                            "SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(1.0, 1.0 + it)) }; " +
                            "repeat(6) { sketchShape(SketchAssignment(pdOf(\"S${'$'}it\"), many)) }",
                    ),
                )
            r.exceptionOrNull().shouldBeInstanceOf<GeometryExportFailure>().message!! shouldContain "over all sketches"
        }

        "a hostile number in the second sketch writes nothing and names the sketch" {
            val r =
                mergeSketch(
                    multi(
                        "sketchShape(SketchAssignment(pdOf(\"A\"), rect)); " +
                            "sketchShape(SketchAssignment(pdOf(\"B\"), " +
                            "listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), " +
                            "ProfilePoint(Double.NaN, 1.0)))))",
                    ),
                )
            r.exceptionOrNull().shouldBeInstanceOf<GeometryExportFailure>().message!! shouldContain "sketch 2: curve 0"
        }

        "an empty sketch among several is refused" {
            val r =
                mergeSketch(
                    multi(
                        "sketchShape(SketchAssignment(pdOf(\"A\"), rect)); sketchShape(SketchAssignment(pdOf(\"B\"), emptyList()))",
                    ),
                )
            r.exceptionOrNull().shouldBeInstanceOf<GeometryExportFailure>().message!! shouldContain "sketch 2: "
        }

        "one sketch gives messages without a sketch prefix" {
            val r = mergeSketch(model("emptyList()"))
            r.exceptionOrNull()!!.message shouldBe "the sketch has no curve to export"
        }
    })
