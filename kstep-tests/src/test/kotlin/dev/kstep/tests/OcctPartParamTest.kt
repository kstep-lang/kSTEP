package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.ParamType
import dev.kstep.script.PartException
import dev.kstep.script.PartHandle
import dev.kstep.script.stepFile
import dev.kstep.shape.Ap242ShapeExporter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun plate(
    width: String,
    holes: String,
): String =
    """
    stepFile(fileName = "plate.step") {
        part("PLT-001", "plate") {
            val width by param($width, range = 40.0..200.0)
            val holeCount by param($holes, range = 1..3)
            var blank = OcctKernel.makeBox(width, 40.0, 5.0)
            for (i in 1..holeCount) {
                val drill = OcctKernel.makeCylinder(3.0, 7.0, i * width / (holeCount + 1), 20.0, -1.0, 0.0, 0.0, 1.0)
                blank = OcctKernel.cut(blank, drill)
            }
            result(blank)
        }
    }
    """

private fun modelOf(
    script: String,
    parameters: Map<String, Double> = emptyMap(),
): KStepModel =
    KStepScriptHost
        .eval(script, "plate.kstep.kts", parameters)
        .shouldBeInstanceOf<KStepScriptOutcome.Success>()
        .model

private fun export(model: KStepModel): String =
    Ap242ShapeExporter.export(
        model.header.copy(timestamp = "2026-01-01T00:00:00"),
        model.roots,
        model.shapes,
        model.placements,
        model.usageStyles,
        model.sketches,
        model.pmi,
    )

private fun box(): OcctShape = OcctKernel.makeBox(1.0, 1.0, 1.0)

/** Part parameters (ADR-0192) with real geometry. */
class OcctPartParamTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "an override builds the same part as the changed default".config(enabled = available, timeout = limit) {
            val overridden = modelOf(plate("80.0", "1"), mapOf("PLT-001.width" to 120.0, "PLT-001.holeCount" to 2.0))
            val fixed = modelOf(plate("120.0", "2"))

            val expected =
                fixed.shapes
                    .single()
                    .shape.measurement
            val actual =
                overridden.shapes
                    .single()
                    .shape.measurement
            actual.volume shouldBe (expected.volume plusOrMinus 1e-9)
            actual.area shouldBe (expected.area plusOrMinus 1e-9)
            actual.centroid!!.x shouldBe (expected.centroid!!.x plusOrMinus 1e-9)
            actual.centroid!!.y shouldBe (expected.centroid!!.y plusOrMinus 1e-9)
            actual.centroid!!.z shouldBe (expected.centroid!!.z plusOrMinus 1e-9)
            export(overridden) shouldBe export(fixed)
        }

        "the model lists what the run declared".config(enabled = available, timeout = limit) {
            val model = modelOf(plate("80.0", "1"), mapOf("PLT-001.holeCount" to 3.0))
            model.parameters.map { it.key } shouldBe listOf("PLT-001.width", "PLT-001.holeCount")
            val (width, holes) = model.parameters
            width.type shouldBe ParamType.DOUBLE
            width.value shouldBe 80.0
            width.default shouldBe 80.0
            width.min shouldBe 40.0
            width.max shouldBe 200.0
            width.unit shouldBe "mm"
            width.overridden shouldBe false
            holes.type shouldBe ParamType.INT
            holes.value shouldBe 3
            holes.default shouldBe 1
            holes.unit shouldBe ""
            holes.overridden shouldBe true
        }

        "handles and the model keep declaration and part order".config(enabled = available, timeout = limit) {
            lateinit var first: PartHandle
            lateinit var second: PartHandle
            val model =
                stepFile("x.step") {
                    first =
                        part("A", "a") {
                            val z by param(1.0)
                            val a by param(2.0)
                            result(OcctKernel.makeBox(z, a, 1.0))
                        }
                    second =
                        part("B", "b") {
                            val n by param(3)
                            result(OcctKernel.makeBox(n.toDouble(), 1.0, 1.0))
                        }
                }
            first.parameters.map { it.name } shouldBe listOf("z", "a")
            second.parameters.map { it.name } shouldBe listOf("n")
            model.parameters.map { it.key } shouldBe listOf("A.z", "A.a", "B.n")
        }

        "a branch that is not reached declares nothing and its override is unused".config(
            enabled = available,
            timeout = limit,
        ) {
            val script =
                """
                stepFile(fileName = "x.step") {
                    part("A", "a") {
                        val wide by param(0)
                        var size = 1.0
                        if (wide > 0) {
                            val extra by param(5.0)
                            size = extra
                        }
                        result(OcctKernel.makeBox(size, 1.0, 1.0))
                    }
                }
                """
            modelOf(script).parameters.map { it.name } shouldBe listOf("wide")
            val error =
                KStepScriptHost
                    .eval(script, "branch.kstep.kts", mapOf("A.extra" to 2.0))
                    .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            error.code shouldBe KStepPartCodes.UNKNOWN_PARAMETER
            error.parameter shouldBe "A.extra"
        }

        "only parts with parameters count against the limit of eight".config(enabled = available, timeout = limit) {
            val model =
                stepFile("x.step") {
                    for (i in 1..9) part("P$i", "p") { result(box()) }
                    for (i in 1..8) {
                        part("Q$i", "q") {
                            val w by param(1.0)
                            result(OcctKernel.makeBox(w, 1.0, 1.0))
                        }
                    }
                    part("R", "r") { result(box()) }
                }
            model.shapes shouldHaveSize 18
            model.parameters shouldHaveSize 8
        }

        "the ninth part with parameters is refused".config(enabled = available, timeout = limit) {
            val error =
                shouldThrow<PartException> {
                    stepFile("x.step") {
                        for (i in 1..9) {
                            part("Q$i", "q") {
                                val w by param(1.0)
                                result(OcctKernel.makeBox(w, 1.0, 1.0))
                            }
                        }
                    }
                }
            error.code shouldBe KStepPartCodes.PARAMETER_LIMIT
            error.parameter shouldBe "Q9.w"
        }

        "a failed part leaves no parameters".config(enabled = available, timeout = limit) {
            val model =
                stepFile("x.step") {
                    runCatching {
                        part("A", "a") {
                            val w by param(1.0)
                            error("$w")
                        }
                    }
                }
            model.parameters.shouldBeEmpty()
        }

        "a part with parameters fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = limit,
        ) {
            val error =
                KStepScriptHost
                    .eval(plate("80.0", "1"), "plate.kstep.kts", mapOf("PLT-001.width" to 90.0))
                    .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            error.exceptionClass shouldBe "dev.kstep.geometry.OcctUnavailableException"
        }
    })
