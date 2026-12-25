package dev.kstep.tests

import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.MassReason
import dev.kstep.script.Material
import dev.kstep.script.PartException
import dev.kstep.script.PartMass
import dev.kstep.script.PartScope
import dev.kstep.script.stepFile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds
private val steel = Material("Steel S235", 7850.0)

private fun measurement(
    volume: Double,
    valid: Boolean = true,
    solidCount: Int = 1,
) = ShapeMeasurement(volume, 1.0, null, null, null, valid, solidCount)

private fun reason(
    volume: Double = 1000.0,
    valid: Boolean = true,
    solidCount: Int = 1,
    material: Material = steel,
): MassReason =
    PartMass
        .of(material) { measurement(volume, valid, solidCount) }
        .shouldBeInstanceOf<PartMass.NotSpecified>()
        .reason

/** A block that only declares: without `result(...)` it ends in `KSTEP-P-013`, so material errors come first. */
private fun codeOf(block: PartScope.() -> Unit): PartException =
    shouldThrow<PartException> { stepFile(fileName = "x.step") { part("A", "a", block) } }

private fun name(value: String) = codeOf { material(value, 7850.0) }

private fun density(value: Double) = codeOf { material("Steel", value) }

/** Material and mass of parts (ADR-0194) without native geometry. */
class PartMaterialTest :
    StringSpec({
        "density times volume, in kg for a model in mm".config(timeout = limit) {
            // 100 * 50 * 10 mm = 50 000 mm3 = 5e-5 m3; times 7850 kg/m3 = 0.3925 kg.
            val mass = PartMass.of(steel) { measurement(50_000.0) }.shouldBeInstanceOf<PartMass.Computed>()
            mass.kg shouldBe (0.3925 plusOrMinus 1e-12)
            mass.volumeMm3 shouldBe 50_000.0
            // 1e9 mm3 = 1 m3 of water.
            PartMass
                .of(Material("water", 1000.0)) { measurement(1e9) }
                .shouldBeInstanceOf<PartMass.Computed>()
                .kg shouldBe (1000.0 plusOrMinus 1e-9)
        }

        "every reason for no mass".config(timeout = limit) {
            reason(valid = false) shouldBe MassReason.INVALID_SHAPE
            reason(solidCount = 0) shouldBe MassReason.NO_SOLID
            reason(solidCount = 2) shouldBe MassReason.MULTIPLE_SOLIDS
            for (volume in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
                withClue(volume) { reason(volume = volume) shouldBe MassReason.NO_VOLUME }
            }
            PartMass.of(steel) { throw IllegalStateException("closed") } shouldBe
                PartMass.NotSpecified(MassReason.MEASUREMENT_FAILED)
            reason(volume = Double.MAX_VALUE, material = Material("x", Double.MAX_VALUE)) shouldBe
                MassReason.OUT_OF_RANGE
            reason(volume = Double.MIN_VALUE, material = Material("x", 1.0)) shouldBe MassReason.OUT_OF_RANGE
        }

        "without a material nothing is measured".config(timeout = limit) {
            var measured = false
            PartMass.of(null) {
                measured = true
                measurement(1.0)
            } shouldBe PartMass.NotSpecified(MassReason.NO_MATERIAL)
            measured shouldBe false
        }

        "a bad density is KSTEP-P-019".config(timeout = limit) {
            val bad =
                listOf(
                    Double.NaN,
                    Double.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY,
                    0.0,
                    -1.0,
                    0.999,
                    25_000.001,
                    Double.MAX_VALUE,
                )
            for (value in bad) {
                withClue(value) {
                    val failure = density(value)
                    failure.code shouldBe KStepPartCodes.INVALID_MATERIAL
                    failure.message!! shouldContain "kg/m3"
                }
            }
        }

        "a bad name is KSTEP-P-019 and is echoed only as printable ASCII".config(timeout = limit) {
            val bad =
                listOf(
                    "",
                    "   ",
                    "n".repeat(129),
                    "a\nb",
                    "a\u0000b",
                    "a\u202eb",
                    "a\u2028b",
                    "a\u2029b",
                    "a\ud800b",
                    "a\udb40\udc01b",
                )
            for (value in bad) {
                withClue(value.map { it.code }) {
                    val failure = name(value)
                    failure.code shouldBe KStepPartCodes.INVALID_MATERIAL
                    failure.message!!.all { it in ' '..'~' } shouldBe true
                    (failure.message!!.length < 300) shouldBe true
                }
            }
        }

        "the limits themselves are accepted".config(timeout = limit) {
            // Accepted: the block then fails only because it has no result.
            density(1.0).code shouldBe KStepPartCodes.MISSING_RESULT
            density(25_000.0).code shouldBe KStepPartCodes.MISSING_RESULT
            name("n".repeat(128)).code shouldBe KStepPartCodes.MISSING_RESULT
            name("Stahl ä ö ü \ud83d\ude00").code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "a second material is KSTEP-P-020".config(timeout = limit) {
            codeOf {
                material("a", 7850.0)
                material("b", 2700.0)
            }.code shouldBe KStepPartCodes.SECOND_MATERIAL
        }

        "a failed call leaves the part without material".config(timeout = limit) {
            codeOf {
                runCatching { material("", 7850.0) }
                runCatching { material("Steel", -1.0) }
                material("Steel", 7850.0)
            }.code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "a scope that escaped its block refuses material".config(timeout = limit) {
            var escaped: PartScope? = null
            codeOf { escaped = this }
            shouldThrow<PartException> { escaped!!.material("a", 7850.0) }.code shouldBe KStepPartCodes.SCOPE_CLOSED
        }

        "the script host reports the code".config(timeout = limit) {
            for ((call, code) in listOf(
                """material("Steel", 0.5)""" to KStepPartCodes.INVALID_MATERIAL,
                """material("a", 7850.0); material("b", 7850.0)""" to KStepPartCodes.SECOND_MATERIAL,
            )) {
                val script = """stepFile(fileName = "x.step") { part("A", "a") { $call } }"""
                val error =
                    KStepScriptHost
                        .eval(script, "m.kstep.kts")
                        .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                error.code shouldBe code
                error.message shouldContain "[$code]"
            }
        }
    })
