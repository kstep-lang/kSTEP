package dev.kstep.tests

import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.CentroidKind
import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.geometry.select.Point3
import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RequirementRef
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import dev.kstep.script.ExpectationCheck
import dev.kstep.script.MassReason
import dev.kstep.script.PartMass
import dev.kstep.script.RequirementCondition
import dev.kstep.script.RequirementEvaluator
import dev.kstep.script.RequirementValue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class RequirementEvaluatorTest :
    FunSpec({
        val box =
            ShapeMeasurement(
                volume = 6000.0,
                area = 2200.0,
                boundingBox = BoundingBox(0.0, 0.0, 0.0, 10.0, 20.0, 30.0),
                centroid = Point3(5.0, 10.0, 15.0),
                centroidKind = CentroidKind.VOLUME,
                valid = true,
                solidCount = 1,
            )
        val ref = RequirementRef.of("R-1", "text")
        val subject = Subject(kind = "shape", id = "R-1")

        fun run(
            vararg conditions: RequirementCondition,
            measurement: ShapeMeasurement? = box,
            problem: String? = null,
            mass: PartMass? = null,
        ): RuleResult = RequirementEvaluator.evaluate(ref, subject, conditions.toList(), measurement, problem, mass)

        fun limit(
            value: RequirementValue,
            min: Double? = null,
            max: Double? = null,
        ) = RequirementCondition.Limit(value, min, max)

        test("a limit is met on the bound and reports limit and margin") {
            val result = run(limit(RequirementValue.VOLUME, max = 6000.0))
            result.status shouldBe RuleStatus.SATISFIED
            result.rule shouldBe "local#R-1"
            result.domain shouldBe "geometry"
            result.reason.shouldBeNull()
            result.measurement shouldBe Measurement.Values(6000.0, 6000.0, 0.0, "mm3")
        }

        test("a missed limit is violated with a negative margin") {
            val result = run(limit(RequirementValue.AREA, min = 2300.0))
            result.status shouldBe RuleStatus.VIOLATED
            result.measurement shouldBe Measurement.Values(2200.0, 2300.0, -100.0, "mm2")
        }

        test("between reports the nearer bound") {
            val result = run(limit(RequirementValue.VOLUME, min = 5999.0, max = 7000.0))
            result.measurement shouldBe Measurement.Values(6000.0, 5999.0, 1.0, "mm3")
        }

        test("a missing value is not_checked, a violated condition stays violated") {
            val missing = RequirementCondition.MissingValue("not delivered")
            val alone = run(missing)
            alone.status shouldBe RuleStatus.NOT_CHECKED
            alone.domain shouldBe "requirement"
            alone.reason shouldBe "not delivered"
            run(limit(RequirementValue.VOLUME, max = 10.0), missing).status shouldBe RuleStatus.VIOLATED
            val met = run(limit(RequirementValue.VOLUME, max = 6000.0), missing)
            met.status shouldBe RuleStatus.NOT_CHECKED
            met.domain shouldBe "geometry"
        }

        test("no condition and manual are not_checked in the domain requirement") {
            val empty = run()
            empty.status shouldBe RuleStatus.NOT_CHECKED
            empty.domain shouldBe "requirement"
            val manual = run(RequirementCondition.Manual("by inspection"))
            manual.status shouldBe RuleStatus.NOT_CHECKED
            manual.reason shouldBe "by inspection"
            manual.domain shouldBe "requirement"
        }

        test("everything that cannot be judged is not_checked, never satisfied") {
            val volume = limit(RequirementValue.VOLUME, max = 1e9)
            val bbox =
                RequirementCondition.Shape(
                    ExpectationCheck.BoundingBoxWithin(BoundingBox(-1.0, -1.0, -1.0, 99.0, 99.0, 99.0), 0.0),
                )
            val centroid = RequirementCondition.Shape(ExpectationCheck.CentroidNear(5.0, 10.0, 15.0, 1.0))
            val cases =
                listOf(
                    run(volume, measurement = null),
                    run(volume, measurement = null, problem = "shape could not be measured: X"),
                    run(volume, measurement = box.copy(valid = false)),
                    run(volume, measurement = box.copy(volume = 0.0, solidCount = 0)),
                    run(volume, measurement = box.copy(volume = Double.NaN)),
                    run(limit(RequirementValue.AREA, max = 1e9), measurement = box.copy(area = Double.NaN)),
                    run(bbox, measurement = box.copy(boundingBox = null)),
                    run(
                        bbox,
                        measurement = box.copy(boundingBox = BoundingBox(0.0, 0.0, 0.0, Double.NaN, 1.0, 1.0)),
                    ),
                    run(centroid, measurement = box.copy(centroid = null)),
                    run(bbox, measurement = box.copy(valid = false)),
                )
            for (result in cases) result.status shouldBe RuleStatus.NOT_CHECKED
        }

        test("valid() judges an invalid shape") {
            val valid = RequirementCondition.Shape(ExpectationCheck.Valid)
            run(valid).status shouldBe RuleStatus.SATISFIED
            run(valid, measurement = box.copy(valid = false)).status shouldBe RuleStatus.VIOLATED
        }

        test("the mass is judged only inside a part with a material") {
            val condition = limit(RequirementValue.MASS, max = 2.0)
            run(condition).reason!! shouldContain "only known inside part"
            run(condition, mass = PartMass.Computed(1.5, 100.0), measurement = null).status shouldBe
                RuleStatus.SATISFIED
            run(condition, mass = PartMass.Computed(2.5, 100.0)).status shouldBe RuleStatus.VIOLATED
            run(condition, mass = PartMass.Computed(Double.NaN, 100.0)).status shouldBe RuleStatus.NOT_CHECKED
            for (reason in MassReason.entries) {
                val result = run(condition, mass = PartMass.NotSpecified(reason))
                result.status shouldBe RuleStatus.NOT_CHECKED
                result.reason!! shouldContain reason.id
            }
        }

        test("violated wins over not_checked, and not_checked over satisfied") {
            val ok = limit(RequirementValue.VOLUME, max = 1e9)
            val bad = limit(RequirementValue.AREA, max = 1.0)
            val manual = RequirementCondition.Manual("m")
            run(ok, bad, manual).status shouldBe RuleStatus.VIOLATED
            val open = run(ok, manual)
            open.status shouldBe RuleStatus.NOT_CHECKED
            open.domain shouldBe "geometry"
            run(ok, bad).measurement.shouldBeNull()
        }

        test("long reasons are cut") {
            val long = RequirementCondition.Manual("x".repeat(4096))
            run(long, long).reason!!.length shouldBe 4096
        }
    })
