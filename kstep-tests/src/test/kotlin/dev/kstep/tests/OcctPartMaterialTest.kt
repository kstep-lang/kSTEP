package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.select.Point3
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.MassReason
import dev.kstep.script.PartHandle
import dev.kstep.script.PartMass
import dev.kstep.script.stepFile
import dev.kstep.shape.Ap242ShapeExporter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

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

private fun block(): OcctShape = OcctKernel.makeBox(100.0, 50.0, 10.0)

/** The only part of a `stepFile` whose block makes [shape] with a material. */
private fun massOf(shape: () -> OcctShape): PartMass {
    val model =
        stepFile("x.step") {
            part("A", "a") {
                material("Steel S235", 7850.0)
                result(shape())
            }
        }
    return model.parts.single().mass
}

private val widthScript =
    """
    stepFile(fileName = "w.step") {
        part("W", "w") {
            val width by param(100.0, range = 10.0..500.0)
            material("Steel S235", 7850.0)
            result(OcctKernel.makeBox(width, 50.0, 10.0))
        }
    }
    """.trimIndent()

private fun plate(material: Boolean): String {
    val line = if (material) """material("Secret alloy", 7850.0)""" else ""
    return """
        stepFile(fileName = "p.step") {
            part("P", "p") {
                $line
                result(OcctKernel.makeBox(10.0, 10.0, 10.0))
            }
        }
        """.trimIndent()
}

private fun modelOf(
    script: String,
    parameters: Map<String, Double> = emptyMap(),
): KStepModel =
    KStepScriptHost
        .eval(script, "m.kstep.kts", parameters)
        .shouldBeInstanceOf<KStepScriptOutcome.Success>()
        .model

private fun offset(z: Double) = OcctKernel.translate(OcctKernel.makeBox(1.0, 1.0, 1.0), 0.0, 0.0, z)

/** Material and mass of parts (ADR-0194) with real geometry. */
class OcctPartMaterialTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "a box of steel weighs 0.3925 kg".config(enabled = available, timeout = limit) {
            lateinit var handle: PartHandle
            val model =
                stepFile("x.step") {
                    handle =
                        part("A", "a") {
                            material("Steel S235", 7850.0)
                            result(block())
                        }
                }
            handle.massKg!! shouldBe (0.3925 plusOrMinus 1e-9)
            handle.material!!.name shouldBe "Steel S235"
            val part = model.parts.single()
            part.material shouldBe handle.material
            part.mass shouldBe handle.mass
        }

        "a hole lowers the mass".config(enabled = available, timeout = limit) {
            val mass =
                massOf {
                    val blank = OcctKernel.makeBox(80.0, 40.0, 5.0)
                    val drill = OcctKernel.makeCylinder(4.0, 7.0, 40.0, 20.0, -1.0, 0.0, 0.0, 1.0)
                    OcctKernel.cut(blank, drill)
                }
            mass.shouldBeInstanceOf<PartMass.Computed>().kg shouldBe
                ((16_000.0 - PI * 80.0) * 7850e-9 plusOrMinus 1e-9)
        }

        "a parameter override changes the mass".config(enabled = available, timeout = limit) {
            val part = modelOf(widthScript, mapOf("W.width" to 200.0)).parts.single()
            part.mass.shouldBeInstanceOf<PartMass.Computed>().kg shouldBe (0.785 plusOrMinus 1e-9)
        }

        "without a material there is no mass".config(enabled = available, timeout = limit) {
            lateinit var handle: PartHandle
            stepFile("x.step") { handle = part("A", "a") { result(block()) } }
            handle.material shouldBe null
            handle.massKg shouldBe null
            handle.mass shouldBe PartMass.NotSpecified(MassReason.NO_MATERIAL)
        }

        "open bodies have no solid".config(enabled = available, timeout = limit) {
            val grid =
                listOf(
                    listOf(Point3(0.0, 0.0, 0.0), Point3(0.0, 10.0, 0.0)),
                    listOf(Point3(10.0, 0.0, 0.0), Point3(10.0, 10.0, 0.0)),
                )
            massOf { OcctKernel.makeBsplineSurface(grid, 1, 1) } shouldBe PartMass.NotSpecified(MassReason.NO_SOLID)
            massOf { OcctKernel.makeHelix(5.0, 2.0, 10.0) } shouldBe PartMass.NotSpecified(MassReason.NO_SOLID)
        }

        "a compound of two solids has no mass".config(enabled = available, timeout = limit) {
            massOf { OcctKernel.compound(listOf(offset(0.0), offset(5.0))) } shouldBe
                PartMass.NotSpecified(MassReason.MULTIPLE_SOLIDS)
        }

        "a shape closed inside the block cannot be measured".config(enabled = available, timeout = limit) {
            massOf { block().also { it.close() } } shouldBe PartMass.NotSpecified(MassReason.MEASUREMENT_FAILED)
        }

        "only the part with a material has a mass".config(enabled = available, timeout = limit) {
            val model =
                stepFile("x.step") {
                    part("A", "a") {
                        material("Steel", 7850.0)
                        result(block())
                    }
                    part("B", "b") { result(block()) }
                }
            model.parts.map { it.mass is PartMass.Computed } shouldBe listOf(true, false)
        }

        "the STEP file is the same with and without a material".config(enabled = available, timeout = limit) {
            val with = export(modelOf(plate(material = true)))
            with shouldBe export(modelOf(plate(material = false)))
            with shouldNotContain "Secret alloy"
        }

        "a part with a material fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = limit,
        ) {
            shouldThrow<OcctUnavailableException> { massOf { block() } }
        }
    })
