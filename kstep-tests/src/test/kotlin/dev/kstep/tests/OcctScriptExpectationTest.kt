package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.ExpectationValue
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

/** ADR-0188: `expectShape { }` against a real OCCT. */
class OcctScriptExpectationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds

        val prelude =
            """
            val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
            val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
            val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
            val p = product("P") { name = "P"; frameOfReference = setOf(prodCtx) }.getOrThrow()
            val f = productDefinitionFormation("P-F") { ofProduct = p }.getOrThrow()
            val pd = productDefinition("P-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
            val box = OcctKernel.makeBox(10.0, 20.0, 30.0)
            """.trimIndent()

        fun eval(expect: String) =
            KStepScriptHost.eval(
                "$prelude\nstepFile(fileName = \"x.step\") {\n  shape(pd, box)\n  $expect\n}\n",
            )

        "matching expectations pass and are counted".config(enabled = available, timeout = limit) {
            val outcome =
                eval(
                    """expectShape(box, "box") {
                        volumeBetween(5999.0, 6001.0)
                        boundingBoxWithin(0.0, 0.0, 0.0, 10.0, 20.0, 30.0)
                        valid()
                    }""",
                ).shouldBeInstanceOf<KStepScriptOutcome.Success>()
            outcome.model.expectationsChecked shouldBe 3
            outcome.model.shapes.size shouldBe 1
        }

        "a wrong volume ends the script as KSTEP-S-020 with the measured value".config(
            enabled = available,
            timeout = limit,
        ) {
            val outcome =
                eval("""expectShape(box, "box") { volumeBetween(1.0, 2.0) }""")
                    .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.code shouldBe KStepScriptOutcomeCodes.EXPECTATION_FAILED
            outcome.message shouldContain "volume_between of 'box'"
            val failure = outcome.expectations!!.single()
            (failure.actual as ExpectationValue.Scalar).value!! shouldBe (6000.0 plusOrMinus 1e-6)
            failure.line shouldBe 10
        }

        "a centroid next to the real one fails with the actual coordinates".config(
            enabled = available,
            timeout = limit,
        ) {
            val outcome =
                eval("""expectShape(box) { centroidNear(0.0, 0.0, 0.0, 1.0) }""")
                    .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            val actual = outcome.expectations!!.single().actual as ExpectationValue.Point
            actual.x shouldBe (5.0 plusOrMinus 1e-6)
            actual.y shouldBe (10.0 plusOrMinus 1e-6)
            actual.z shouldBe (15.0 plusOrMinus 1e-6)
        }

        "all blocks are evaluated before the script fails".config(enabled = available, timeout = limit) {
            val outcome =
                eval(
                    """expectShape(box, "one") { volumeBetween(1.0, 2.0) }
                       expectShape(box, "two") { areaBetween(1.0, 2.0) }""",
                ).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.expectations!!.map { it.label } shouldBe listOf("one", "two")
        }

        "invalid arguments are a plain runtime error".config(enabled = available, timeout = limit) {
            for (call in listOf(
                "volumeBetween(5.0, 1.0)",
                "volumeBetween(Double.NaN, 1.0)",
                "centroidNear(0.0, 0.0, 0.0, -1.0)",
            )) {
                val outcome =
                    eval("expectShape(box) { $call }").shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                outcome.code shouldBe KStepScriptOutcomeCodes.RUNTIME_ERROR
            }
        }

        "a closed shape fails its checks as not measurable".config(enabled = available, timeout = limit) {
            val outcome =
                KStepScriptHost
                    .eval(
                        "$prelude\nstepFile(fileName = \"x.step\") {\n  box.close()\n  expectShape(box, \"gone\") { valid() }\n}\n",
                    ).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            val actual = outcome.expectations!!.single().actual
            actual.shouldBeInstanceOf<ExpectationValue.Unavailable>()
        }
    })
