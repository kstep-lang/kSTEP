package dev.kstep.tests

import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.CentroidKind
import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.geometry.select.Point3
import dev.kstep.script.ExpectationCheck
import dev.kstep.script.ExpectationFailedException
import dev.kstep.script.ExpectationFailure
import dev.kstep.script.ExpectationValue
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.ShapeExpectationEvaluator
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** `expectShape { }` (ADR-0188): the pure evaluation and the script outcome, without OCCT. */
class ShapeExpectationsTest :
    StringSpec({
        val box = BoundingBox(0.0, 0.0, 0.0, 10.0, 20.0, 30.0)
        val measured =
            ShapeMeasurement(
                6000.0,
                2200.0,
                box,
                Point3(5.0, 10.0, 15.0),
                CentroidKind.VOLUME,
                valid = true,
                solidCount = 1,
            )

        fun eval(
            vararg checks: ExpectationCheck,
            m: ShapeMeasurement? = measured,
        ) = ShapeExpectationEvaluator.evaluate("part", 12, m, if (m == null) "gone" else null, checks.toList())

        "every check passes on a matching measurement, bounds inclusive" {
            eval(
                ExpectationCheck.VolumeBetween(6000.0, 6000.0),
                ExpectationCheck.AreaBetween(2000.0, 2200.0),
                ExpectationCheck.BoundingBoxWithin(box, 0.0),
                ExpectationCheck.CentroidNear(5.0, 10.0, 15.0, 0.0),
                ExpectationCheck.Valid,
            ).shouldBeEmpty()
        }

        "a failing volume reports the measured and the asked value" {
            val f = eval(ExpectationCheck.VolumeBetween(1.0, 2.0)).single()
            f.check shouldBe "volume_between"
            f.line shouldBe 12
            f.label shouldBe "part"
            f.actual shouldBe ExpectationValue.Scalar(6000.0)
            f.expected shouldBe ExpectationValue.Range(1.0, 2.0)
        }

        "area, bounding box, centroid and validity each fail on their own" {
            val bad = measured.copy(valid = false)
            val failures =
                eval(
                    ExpectationCheck.AreaBetween(0.0, 1.0),
                    ExpectationCheck.BoundingBoxWithin(BoundingBox(0.0, 0.0, 0.0, 5.0, 5.0, 5.0), 1e-6),
                    ExpectationCheck.CentroidNear(0.0, 0.0, 0.0, 1.0),
                    ExpectationCheck.Valid,
                    m = bad,
                )
            failures.map { it.check } shouldBe listOf("area_between", "bbox_within", "centroid_near", "valid")
            failures[2].actual shouldBe ExpectationValue.Point(5.0, 10.0, 15.0, null)
            failures[3].actual shouldBe ExpectationValue.Flag(false)
        }

        "a missing bounding box fails with Box(null), a missing centroid with unavailable" {
            val none = measured.copy(boundingBox = null, centroid = null, centroidKind = null)
            val failures =
                eval(
                    ExpectationCheck.BoundingBoxWithin(box, 0.0),
                    ExpectationCheck.CentroidNear(0.0, 0.0, 0.0, 1.0),
                    m = none,
                )
            failures[0].actual shouldBe ExpectationValue.Box(null)
            failures[1].actual.shouldBeInstanceOf<ExpectationValue.Unavailable>()
        }

        "a shape that could not be measured fails every check with the reason" {
            val failures = eval(ExpectationCheck.Valid, ExpectationCheck.VolumeBetween(0.0, 1.0), m = null)
            failures shouldHaveSize 2
            failures.forEach { it.actual shouldBe ExpectationValue.Unavailable("gone") }
        }

        "a non-finite measured volume never satisfies a range" {
            val nan = measured.copy(volume = Double.NaN)
            eval(ExpectationCheck.VolumeBetween(-1e300, 1e300), m = nan).single().actual shouldBe
                ExpectationValue.Scalar(null)
        }

        "a script whose check fails ends as KSTEP-S-020 with the failed checks" {
            val failure =
                ExpectationFailure(
                    "bracket",
                    3,
                    "volume_between",
                    ExpectationValue.Scalar(6000.0),
                    ExpectationValue.Range(1.0, 2.0),
                )
            // the exception is thrown directly, which needs no OCCT
            val code =
                """
                throw dev.kstep.script.ExpectationFailedException(
                    listOf(
                        dev.kstep.script.ExpectationFailure(
                            "bracket", 3, "volume_between",
                            dev.kstep.script.ExpectationValue.Scalar(6000.0),
                            dev.kstep.script.ExpectationValue.Range(1.0, 2.0),
                        ),
                    ),
                    4,
                )
                """.trimIndent()
            val outcome = KStepScriptHost.eval(code).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.code shouldBe KStepScriptOutcomeCodes.EXPECTATION_FAILED
            outcome.message shouldContain "[KSTEP-S-020] 1 of 4 expectation(s) failed"
            outcome.message shouldContain "volume_between of 'bracket' (line 3) is 6000.0, expected 1.0..2.0"
            outcome.expectations shouldBe listOf(failure)
        }

        "the exception message names at most five failures and marks the rest" {
            val failures =
                (1..8).map {
                    ExpectationFailure("p$it", it, "valid", ExpectationValue.Flag(false), ExpectationValue.Flag(true))
                }
            val text = ExpectationFailedException(failures, 8, sourceName = "a.kstep.kts").message!!
            text shouldContain "8 of 8 expectation(s) failed"
            text shouldContain "a.kstep.kts:1"
            text shouldContain "..."
            text.contains("'p6'") shouldBe false
        }

        "a script that evaluates without a failing check has no expectations and counts none" {
            val outcome =
                KStepScriptHost
                    .eval(
                        "stepFile(fileName = \"x.step\") { }",
                    ).shouldBeInstanceOf<KStepScriptOutcome.Success>()
            outcome.model.expectationsChecked shouldBe 0
        }
    })
