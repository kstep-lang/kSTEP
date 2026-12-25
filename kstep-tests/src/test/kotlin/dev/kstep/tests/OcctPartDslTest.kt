package dev.kstep.tests

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nameAttribute
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.ap242.productDefinitionOccurrence
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionOrReference
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.style.StepColours
import dev.kstep.script.FeatureOutcome
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepModelBuilder
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PartException
import dev.kstep.script.PartHandle
import dev.kstep.script.stepFile
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.SketchAssignment
import dev.kstep.shape.Vec3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun resource(name: String): String =
    requireNotNull(OcctPartDslTest::class.java.getResourceAsStream("/$name")) { "fixture $name not found" }
        .bufferedReader()
        .use { it.readText() }

private fun modelOf(
    script: String,
    name: String,
): KStepModel = KStepScriptHost.eval(script, name).shouldBeInstanceOf<KStepScriptOutcome.Success>().model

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

private fun foreignDefinition(id: String): ProductDefinition {
    val application = applicationContext { application = "configuration control" }.getOrThrow()
    val productCtx =
        productContext {
            name = "engineering"
            frameOfReference = application
            disciplineType = "mechanical"
        }.getOrThrow()
    val definitionCtx =
        productDefinitionContext {
            name = "engineering"
            frameOfReference = application
            lifeCycleStage = "design"
        }.getOrThrow()
    val made =
        product(id) {
            name = id
            frameOfReference = setOf(productCtx)
        }.getOrThrow()
    val formation = productDefinitionFormation("$id-F") { ofProduct = made }.getOrThrow()
    return productDefinition("$id-D") {
        this.formation = formation
        frameOfReference = definitionCtx
    }.getOrThrow()
}

private fun usage(
    parent: ProductDefinitionOrReference,
    child: ProductDefinitionOrReference,
): NextAssemblyUsageOccurrence =
    nextAssemblyUsageOccurrence("U") {
        name = "U"
        relatingProductDefinition = parent
        relatedProductDefinition = child
    }.getOrThrow()

// Every way a second product with the number of the part "A" can be registered (ADR-0192).
private val foreignRegistrations: Map<String, KStepModelBuilder.() -> Unit> =
    mapOf(
        "raw product" to { root(foreignDefinition("A").formation.ofProduct) },
        "sketch" to { sketchShape(SketchAssignment(foreignDefinition("A"), emptyList())) },
        "raw formation" to { root(foreignDefinition("A").formation) },
        "raw definition" to { root(foreignDefinition("A")) },
        "usage parent" to { root(usage(foreignDefinition("A"), foreignDefinition("B"))) },
        "usage child" to { root(usage(foreignDefinition("B"), foreignDefinition("A"))) },
        "occurrence" to
            {
                val definitionOfA = foreignDefinition("A")
                root(productDefinitionOccurrence("O") { definition = definitionOfA }.getOrThrow())
            },
        "attribute" to
            {
                val definitionOfA = foreignDefinition("A")
                root(
                    nameAttribute {
                        attributeValue = "n"
                        namedItem = definitionOfA
                    }.getOrThrow(),
                )
            },
        "placement" to { place(usage(foreignDefinition("B"), foreignDefinition("A"))) },
        "instance style" to { styleInstance(usage(foreignDefinition("B"), foreignDefinition("A")), StepColours.RED) },
    )

private fun box(): OcctShape = OcctKernel.makeBox(10.0, 10.0, 10.0)

private fun code(block: () -> Unit): String = shouldThrow<PartException> { block() }.code

/** `part { }` (ADR-0191) with real geometry, plus the behaviour without the native bridge. */
class OcctPartDslTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "the part fixture measures and exports like the raw fixture".config(enabled = available, timeout = limit) {
            val raw = modelOf(resource("export-plate-with-hole.kstep.kts"), "raw.kstep.kts")
            val dsl = modelOf(resource("part-plate-with-hole.kstep.kts"), "part.kstep.kts")

            val expected =
                raw.shapes
                    .single()
                    .shape.measurement
            val actual =
                dsl.shapes
                    .single()
                    .shape.measurement
            actual.volume shouldBe (16_000.0 - 160.0 * PI plusOrMinus 1e-6)
            actual.volume shouldBe (expected.volume plusOrMinus 1e-9)
            actual.area shouldBe (expected.area plusOrMinus 1e-9)
            actual.centroid!!.x shouldBe (expected.centroid!!.x plusOrMinus 1e-9)
            actual.centroid!!.y shouldBe (expected.centroid!!.y plusOrMinus 1e-9)
            actual.centroid!!.z shouldBe (expected.centroid!!.z plusOrMinus 1e-9)

            dsl.roots shouldBe raw.roots
            export(dsl) shouldBe export(raw)
        }

        "the shape line is the line of the part call".config(enabled = available, timeout = limit) {
            val script =
                """
                stepFile(fileName = "x.step") {
                    part( // MARK
                        "A",
                        "a",
                    ) {
                        result(
                            OcctKernel.makeBox(1.0, 1.0, 1.0),
                        )
                    }
                }
                """
            val expected = script.lines().indexOfFirst { "MARK" in it } + 1
            modelOf(script, "line.kstep.kts").shapeSourceLines shouldBe listOf(expected)
        }

        "the history records order, names and failures".config(enabled = available, timeout = limit) {
            lateinit var handle: PartHandle
            val model =
                stepFile("x.step") {
                    handle =
                        part("A", "a") {
                            val blank = feature("blank") { box() }
                            runCatching { feature("broken") { error("x".repeat(600)) } }
                            feature { feature("inner") { } }
                            result(blank, "body")
                        }
                }
            handle.history.map { it.name } shouldBe listOf("blank", "broken", "feature-3", "inner")
            handle.history.map { it.index } shouldBe listOf(1, 2, 3, 4)
            handle.history[0].outcome shouldBe FeatureOutcome.Ok
            handle.history[1]
                .outcome
                .shouldBeInstanceOf<FeatureOutcome.Failed>()
                .message shouldBe "x".repeat(512)
            model.shapes.single().shapeName shouldBe "body"
            model.shapes.single().shape shouldBeSameInstanceAs handle.shape
            model.roots.single() shouldBeSameInstanceAs handle.productDefinition
        }

        "two parts share the contexts".config(enabled = available, timeout = limit) {
            stepFile("x.step") {
                val a = part("A", "a") { result(box()) }
                val b = part("B", "b") { result(box()) }
                a.productDefinition.frameOfReference shouldBeSameInstanceAs b.productDefinition.frameOfReference
                a.productDefinition.formation.ofProduct.frameOfReference
                    .single() shouldBeSameInstanceAs
                    b.productDefinition.formation.ofProduct.frameOfReference
                        .single()
                a.productDefinition.id shouldBe "A-D"
                a.productDefinition.formation.id shouldBe "A-F"
            }
        }

        "a part number is used once".config(enabled = available, timeout = limit) {
            code {
                stepFile("x.step") {
                    part("A", "a") { result(box()) }
                    part("A", "again") { result(box()) }
                }
            } shouldBe KStepPartCodes.DUPLICATE_PART
            val other = stepFile("y.step") { part("A", "a") { result(box()) } }.roots.single()
            code {
                stepFile("x.step") {
                    part("A", "a") { result(box()) }
                    root(other)
                }
            } shouldBe KStepPartCodes.DUPLICATE_PART
            val foreign = stepFile("y.step") { part("A", "a") { result(box()) } }.shapes.single()
            code {
                stepFile("x.step") {
                    part("A", "a") { result(box()) }
                    shape(foreign.productDefinition, foreign.shape)
                }
            } shouldBe KStepPartCodes.DUPLICATE_PART
            code {
                stepFile("x.step") {
                    part("A", "a") { result(box()) }
                    shape(ShapeAssignment(foreign.productDefinition, foreign.shape))
                }
            } shouldBe KStepPartCodes.DUPLICATE_PART
            code {
                stepFile("x.step") {
                    part("A", "a") {
                        root(other)
                        result(box())
                    }
                }
            } shouldBe KStepPartCodes.DUPLICATE_PART
        }

        "a second result and a second shape are refused".config(enabled = available, timeout = limit) {
            code {
                stepFile("x.step") {
                    part("A", "a") {
                        result(box())
                        result(box())
                    }
                }
            } shouldBe KStepPartCodes.SECOND_RESULT
            code {
                stepFile("x.step") {
                    val handle = part("A", "a") { result(box()) }
                    shape(handle.productDefinition, box())
                }
            } shouldBe KStepPartCodes.SECOND_SHAPE
            code {
                stepFile("x.step") {
                    val handle = part("A", "a") { result(box()) }
                    shape(ShapeAssignment(handle.productDefinition, box()))
                }
            } shouldBe KStepPartCodes.SECOND_SHAPE
        }

        "registering the same part again adds no entry and applies the colour".config(
            enabled = available,
            timeout = limit,
        ) {
            val model =
                stepFile("x.step") {
                    val handle = part("A", "a") { result(box()) }
                    root(handle.productDefinition)
                    roots(handle.productDefinition)
                    shape(handle.productDefinition, handle.shape, colour = StepColours.RED)
                    shape(ShapeAssignment(handle.productDefinition, handle.shape))
                }
            model.roots shouldHaveSize 1
            model.shapes shouldHaveSize 1
            model.shapeSourceLines shouldHaveSize 1
            model.shapes
                .single()
                .style.colour shouldBe StepColours.RED
        }

        "the handle works with place, style and pmi up to the export".config(enabled = available, timeout = limit) {
            val model =
                stepFile("x.step") {
                    val base = part("BASE", "base") { result(box()) }
                    val pin = part("PIN", "pin") { result(box()) }
                    val usage =
                        nextAssemblyUsageOccurrence("U1") {
                            name = "U1"
                            relatingProductDefinition = base.productDefinition
                            relatedProductDefinition = pin.productDefinition
                        }.getOrThrow()
                    root(usage)
                    place(usage, translation = Vec3(20.0, 0.0, 0.0))
                    style(base.productDefinition, StepColours.BLUE)
                    pmi(pin.productDefinition) { datum("A", Faces.atMax(Direction3.Z)) }
                }
            model.shapes shouldHaveSize 2
            val text = export(model)
            text shouldContain "NEXT_ASSEMBLY_USAGE_OCCURRENCE"
            text shouldContain "COLOUR"
            text shouldContain "DATUM_FEATURE"
        }

        "a second product with the number of a part is refused however it is registered".config(
            enabled = available,
            timeout = limit,
        ) {
            for ((label, register) in foreignRegistrations) {
                withClue("$label after part") {
                    code {
                        stepFile("x.step") {
                            part("A", "a") { result(box()) }
                            register()
                        }
                    } shouldBe KStepPartCodes.DUPLICATE_PART
                }
                withClue("$label before part") {
                    code {
                        stepFile("x.step") {
                            register()
                            part("A", "a") { result(box()) }
                        }
                    } shouldBe KStepPartCodes.DUPLICATE_PART
                }
            }
        }

        "references to the part's own product are accepted".config(enabled = available, timeout = limit) {
            val model =
                stepFile("x.step") {
                    val a = part("A", "a") { result(box()) }
                    val b = part("B", "b") { result(box()) }
                    val link = usage(a.productDefinition, b.productDefinition)
                    root(link)
                    place(link)
                    styleInstance(link, StepColours.RED)
                    root(a.productDefinition.formation)
                    root(a.productDefinition.formation.ofProduct)
                    root(foreignDefinition("C"))
                    root(
                        nameAttribute {
                            attributeValue = "n"
                            namedItem = a.productDefinition
                        }.getOrThrow(),
                    )
                }
            model.shapes shouldHaveSize 2
        }

        "a part using OCCT fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = limit,
        ) {
            val script =
                """
                stepFile(fileName = "x.step") {
                    part("A", "a") { result(feature("blank") { OcctKernel.makeBox(1.0, 1.0, 1.0) }) }
                }
                """
            val error =
                KStepScriptHost.eval(script, "part.kstep.kts").shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            error.exceptionClass shouldBe "dev.kstep.geometry.OcctUnavailableException"
            error.message shouldContain "feature 'blank' failed: "
        }
    })
