package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.style.StepColour
import dev.kstep.shape.Ap242InstanceStyleReader
import dev.kstep.shape.Ap242PlacementReader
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
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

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

        "a placed sketch product beside a placed solid gets its own chain, the solid is unchanged (ADR-0144)"
            .config(enabled = occt, timeout = 120.seconds) {
                val m = AssemblyTestModel()
                val asm = m.pd("ASM")
                val part = m.pd("PART")
                val sketch = m.pd("SK")
                val nPart = m.usage("NAUO-P", asm, part)
                val nSketch = m.usage("NAUO-S", asm, sketch)
                val partPose = UsagePlacement(nPart, RigidPlacement(translation = Vec3(5.0, 0.0, 0.0)))
                val sketchPose = UsagePlacement(nSketch, RigidPlacement(translation = Vec3(0.0, 7.0, 2.0)))
                OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                    val assignments = listOf(ShapeAssignment(part, box))
                    val text =
                        Ap242ShapeExporter.export(
                            header,
                            listOf<Any>(nPart, nSketch),
                            assignments,
                            listOf(partPose, sketchPose),
                            sketches = listOf(SketchAssignment(sketch, outline)),
                        )
                    count(text, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 2
                    val raw = Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT)
                    val read = Ap242PlacementReader.read(raw)
                    read.getValue("NAUO-P").translation.x shouldBe 5.0
                    read.getValue("NAUO-S").translation.y shouldBe 7.0
                    read.getValue("NAUO-S").translation.z shouldBe 2.0
                    val ids = raw.instances.map { it.id }
                    ids.size shouldBe ids.toSet().size
                    val known = ids.toSet()
                    raw.instances.flatMap { it.referencedIds() }.all { it in known } shouldBe true
                }
            }

        "a coloured sketch and a coloured solid: the solid block comes first, the sketch block last (ADR-0144)"
            .config(enabled = occt, timeout = 120.seconds) {
                val m = AssemblyTestModel()
                val asm = m.pd("ASM")
                val part = m.pd("PART")
                val sketch = m.pd("SK")
                val nPart = m.usage("NAUO-P", asm, part)
                val nSketch = m.usage("NAUO-S", asm, sketch)
                val blue = StepColour(0.0, 0.0, 1.0)
                val red = StepColour(1.0, 0.0, 0.0)
                OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                    val assignments = listOf(ShapeAssignment(part, box))
                    val solidOnly =
                        Ap242ShapeExporter.export(
                            header,
                            listOf<Any>(nPart, nSketch),
                            assignments,
                            usageStyles = listOf(UsageStyle(nPart, blue)),
                            sketches = listOf(SketchAssignment(sketch, outline)),
                        )
                    // a sketch usage needs a placement or colour to be "placed"; without it the solid file stays legacy
                    count(solidOnly, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 1
                    val both =
                        Ap242ShapeExporter.export(
                            header,
                            listOf<Any>(nPart, nSketch),
                            assignments,
                            usageStyles = listOf(UsageStyle(nPart, blue), UsageStyle(nSketch, red)),
                            sketches = listOf(SketchAssignment(sketch, outline)),
                        )
                    val colours =
                        Ap242InstanceStyleReader.read(
                            Part21Reader.readRawDocument(both, Part21ReadMode.TOLERANT),
                        )
                    colours shouldBe mapOf("NAUO-P" to blue, "NAUO-S" to red)
                    count(both, "CURVE_STYLE") shouldBe 1
                    // the curve style block is the last one: no surface style entity follows it
                    both.lastIndexOf("=CURVE_STYLE(") shouldBeGreaterThan both.lastIndexOf("=SURFACE_STYLE_USAGE(")
                }
            }

        "a translucent colour on a sketch product is refused beside solids".config(enabled = occt) {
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
                        usageStyles = listOf(UsageStyle(nSketch, StepColour.rgba(1.0, 0.0, 0.0, 0.5))),
                        sketches = listOf(SketchAssignment(sketch, outline)),
                    )
                }.message!! shouldContain "must be opaque"
            }
        }

        "a placement on a usage whose child is no shape and no sketch is refused".config(enabled = occt) {
            val m = AssemblyTestModel()
            val asm = m.pd("ASM")
            val part = m.pd("PART")
            val ghost = m.pd("GHOST")
            val nPart = m.usage("NAUO-P", asm, part)
            val nGhost = m.usage("NAUO-G", asm, ghost)
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                shouldThrow<ShapeExportException> {
                    Ap242ShapeExporter.export(
                        header,
                        listOf<Any>(nPart, nGhost),
                        listOf(ShapeAssignment(part, box)),
                        listOf(UsagePlacement(nGhost, RigidPlacement())),
                    )
                }.message!! shouldContain "no shape or sketch is bound"
            }
        }
    })
