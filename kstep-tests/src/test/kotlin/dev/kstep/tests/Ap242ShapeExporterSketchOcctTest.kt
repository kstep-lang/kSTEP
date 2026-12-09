package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.style.StepColour
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.SketchAssignment
import dev.kstep.shape.UsagePlacement
import dev.kstep.shape.UsageStyle
import dev.kstep.shape.Vec3
import dev.kstep.sketch.SketchCurve
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.referencedIds
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Welle L2 (ADR-0132): sketches next to solids in one export, through [Ap242ShapeExporter]. Gated on OCCT like the other
 * end-to-end tests (needs a real box); the checks that need no solid live in `Ap242SketchExporterMultiTest`.
 */
class Ap242ShapeExporterSketchOcctTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val header =
            Part21Header(
                fileName = "mixed.step",
                timestamp = "2026-12-09T00:00:00",
                schemaIdentifiers = listOf("placeholder"),
                description = listOf("sketch and shape mixing test"),
                author = listOf("Author"),
                organization = listOf("kSTEP"),
            )
        val outline =
            listOf<SketchCurve>(
                SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(30.0, 40.0)),
                SketchCurve.Circle(ProfilePoint(10.0, 10.0), 5.0),
            )

        fun count(
            text: String,
            entity: String,
        ) = Regex("=$entity\\(").findAll(text).count()

        "one solid and one sketch are two products in one file".config(enabled = occt) {
            val m = AssemblyTestModel()
            val solid = m.pd("BOX")
            val sketch = m.pd("SK")
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                val text =
                    Ap242ShapeExporter.export(
                        header,
                        listOf<Any>(solid),
                        listOf(ShapeAssignment(solid, box)),
                        sketches = listOf(SketchAssignment(sketch, outline, "outline")),
                    )
                text shouldContain "MANIFOLD_SOLID_BREP"
                text shouldContain "GEOMETRIC_CURVE_SET"
                count(text, "PRODUCT_DEFINITION_SHAPE") shouldBe 2
                count(text, "SHAPE_DEFINITION_REPRESENTATION") shouldBe 2
                count(text, "APPLICATION_PROTOCOL_DEFINITION") shouldBe 1
                count(text, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 0
                text shouldContain "PRODUCT_DEFINITION_SHAPE('outline',"
                val raw = Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT)
                val ids = raw.instances.map { it.id }
                ids.size shouldBe ids.toSet().size
                val known = ids.toSet()
                raw.instances.flatMap { it.referencedIds() }.all { it in known } shouldBe true
            }
        }

        "an empty sketch list gives the same bytes as the call without the parameter".config(enabled = occt) {
            val m = AssemblyTestModel()
            val solid = m.pd("BOX")
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                val assignments = listOf(ShapeAssignment(solid, box))
                Ap242ShapeExporter.export(header, listOf<Any>(solid), assignments, sketches = emptyList()) shouldBe
                    Ap242ShapeExporter.export(header, listOf<Any>(solid), assignments)
            }
        }

        "a leaf sketch root next to a placed assembly leaves the placement chains unchanged".config(enabled = occt) {
            val m = AssemblyTestModel()
            val asm = m.pd("ASM")
            val part = m.pd("PART")
            val sketch = m.pd("SK")
            val nauo = m.usage("NAUO-1", asm, part)
            val placement = UsagePlacement(nauo, RigidPlacement(translation = Vec3(5.0, 0.0, 0.0)))
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                val assignments = listOf(ShapeAssignment(part, box))
                val without = Ap242ShapeExporter.export(header, listOf<Any>(nauo), assignments, listOf(placement))
                val with =
                    Ap242ShapeExporter.export(
                        header,
                        listOf<Any>(nauo),
                        assignments,
                        listOf(placement),
                        sketches = listOf(SketchAssignment(sketch, outline)),
                    )
                count(without, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 1
                count(with, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 1
                count(with, "GEOMETRIC_CURVE_SET") shouldBe 1
                // the file without the sketch is a structural subset: same placed usage, no wireframe
                count(without, "GEOMETRIC_CURVE_SET") shouldBe 0
            }
        }

        "a product definition bound to a shape and a sketch is refused".config(enabled = occt) {
            val m = AssemblyTestModel()
            val solid = m.pd("BOX")
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                val e =
                    shouldThrow<ShapeExportException> {
                        Ap242ShapeExporter.export(
                            header,
                            listOf<Any>(solid),
                            listOf(ShapeAssignment(solid, box)),
                            sketches = listOf(SketchAssignment(solid, outline)),
                        )
                    }
                e.message!! shouldContain "BOX"
            }
        }

        "two sketches with the same product definition are refused beside a shape".config(enabled = occt) {
            val m = AssemblyTestModel()
            val solid = m.pd("BOX")
            val sketch = m.pd("SK")
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                shouldThrow<ShapeExportException> {
                    Ap242ShapeExporter.export(
                        header,
                        listOf<Any>(solid),
                        listOf(ShapeAssignment(solid, box)),
                        sketches = listOf(SketchAssignment(sketch, outline), SketchAssignment(sketch, outline)),
                    )
                }.message!! shouldContain "SK"
            }
        }

        "placing a sketch product fails closed".config(enabled = occt) {
            val m = AssemblyTestModel()
            val asm = m.pd("ASM")
            val part = m.pd("PART")
            val sketch = m.pd("SK")
            val nPart = m.usage("NAUO-P", asm, part)
            val nSketch = m.usage("NAUO-S", asm, sketch)
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                shouldThrow<ShapeExportException> {
                    Ap242ShapeExporter.export(
                        header,
                        listOf<Any>(nPart, nSketch),
                        listOf(ShapeAssignment(part, box)),
                        listOf(UsagePlacement(nSketch, RigidPlacement())),
                        sketches = listOf(SketchAssignment(sketch, outline)),
                    )
                }
            }
        }

        "an instance colour on a sketch product fails closed".config(enabled = occt) {
            val m = AssemblyTestModel()
            val asm = m.pd("ASM")
            val part = m.pd("PART")
            val sketch = m.pd("SK")
            val nPart = m.usage("NAUO-P", asm, part)
            val nSketch = m.usage("NAUO-S", asm, sketch)
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                shouldThrow<ShapeExportException> {
                    Ap242ShapeExporter.export(
                        header,
                        listOf<Any>(nPart, nSketch),
                        listOf(ShapeAssignment(part, box)),
                        usageStyles = listOf(UsageStyle(nSketch, StepColour(1.0, 0.0, 0.0))),
                        sketches = listOf(SketchAssignment(sketch, outline)),
                    )
                }
            }
        }
    })
