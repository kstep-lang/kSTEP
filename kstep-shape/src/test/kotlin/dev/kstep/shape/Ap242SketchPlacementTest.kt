package dev.kstep.shape

import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

// ADR-0144: placing sketch products in an assembly (sketch-only export, pure Kotlin).
class Ap242SketchPlacementTest :
    StringSpec({
        val header = SketchFixtures.header()

        fun count(
            text: String,
            entity: String,
        ) = Regex("=$entity\\(").findAll(text).count()

        fun read(text: String) = Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT)

        val pose = RigidPlacement(Vec3(30.0, 5.0, 10.0), Rotation.about(Vec3.Z, 90.0))

        "a placed sketch gets a CDSR chain and the reader returns the written placement" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val u = PlacementFixtures.usage("U-1", asm, skt)
            val text =
                Ap242SketchExporter.export(
                    header,
                    listOf(u),
                    listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0))),
                    listOf(UsagePlacement(u, pose)),
                )
            count(text, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 1
            val placements = Ap242PlacementReader.read(read(text))
            placements.keys shouldBe setOf("U-1")
            val p = placements.getValue("U-1")
            p.translation.x shouldBe (30.0 plusOrMinus 1e-12)
            p.translation.y shouldBe (5.0 plusOrMinus 1e-12)
            p.translation.z shouldBe (10.0 plusOrMinus 1e-12)
            p.rotation.axis.z shouldBe (1.0 plusOrMinus 1e-9)
            p.rotation.refDirection.y shouldBe (1.0 plusOrMinus 1e-9)
        }

        "the wireframe keeps its id and gains the origin axis, the parent gets the placement axis" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val u = PlacementFixtures.usage("U-1", asm, skt)
            val sketches = listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0)))
            val plain = read(Ap242SketchExporter.export(header, listOf(u), sketches))
            val placed =
                read(Ap242SketchExporter.export(header, listOf(u), sketches, listOf(UsagePlacement(u, pose))))

            fun wire(doc: dev.kstep.step21.Part21RawDocument) =
                doc.instances
                    .filterIsInstance<Part21SimpleInstance>()
                    .single { it.entityName == "GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION" }
            val before = wire(plain)
            val after = wire(placed)
            after.id shouldBe before.id
            (before.args[1] as Part21Value.ListValue).items.size shouldBe 2
            (after.args[1] as Part21Value.ListValue).items.size shouldBe 3
            count(
                Ap242SketchExporter.export(header, listOf(u), sketches, listOf(UsagePlacement(u, pose))),
                "SHAPE_REPRESENTATION",
            ) shouldBe
                1
            after.args[2] shouldBe before.args[2]
        }

        "a nested assembly places both usages" {
            val top = PlacementFixtures.pd("TOP")
            val sub = PlacementFixtures.pd("SUB")
            val skt = PlacementFixtures.pd("SKT")
            val u1 = PlacementFixtures.usage("U-SUB", top, sub)
            val u2 = PlacementFixtures.usage("U-SKT", sub, skt)
            val p1 = RigidPlacement(Vec3(100.0, 0.0, 0.0), Rotation.IDENTITY)
            val text =
                Ap242SketchExporter.export(
                    header,
                    listOf(u1, u2),
                    listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0))),
                    listOf(UsagePlacement(u1, p1), UsagePlacement(u2, pose)),
                )
            count(text, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 2
            val read = Ap242PlacementReader.read(read(text))
            read.getValue("U-SUB").translation.x shouldBe (100.0 plusOrMinus 1e-12)
            read.getValue("U-SKT").translation.z shouldBe (10.0 plusOrMinus 1e-12)
        }

        "one sketch product under two usages is two distinct instances" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val u1 = PlacementFixtures.usage("U-1", asm, skt)
            val u2 = PlacementFixtures.usage("U-2", asm, skt)
            val other = RigidPlacement(Vec3(-7.0, 0.0, 0.0), Rotation.IDENTITY)
            val text =
                Ap242SketchExporter.export(
                    header,
                    listOf(u1, u2),
                    listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0))),
                    listOf(UsagePlacement(u1, pose), UsagePlacement(u2, other)),
                )
            count(text, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 2
            count(text, "GEOMETRIC_CURVE_SET") shouldBe 1
            val read = Ap242PlacementReader.read(read(text))
            read.getValue("U-2").translation.x shouldBe (-7.0 plusOrMinus 1e-12)
        }

        "placing one usage twice fails closed" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val u = PlacementFixtures.usage("U-1", asm, skt)
            shouldThrow<ShapeExportException> {
                Ap242SketchExporter.export(
                    header,
                    listOf(u),
                    listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0))),
                    listOf(UsagePlacement(u, pose), UsagePlacement(u, pose)),
                )
            }.message shouldContain "assembly usage 'U-1' is placed more than once"
        }

        "a placement on a usage whose child is no registered sketch fails closed once a sketch is placed" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val ghost = PlacementFixtures.pd("GHOST")
            val u = PlacementFixtures.usage("U-1", asm, skt)
            val ug = PlacementFixtures.usage("U-G", asm, ghost)
            shouldThrow<ShapeExportException> {
                Ap242SketchExporter.export(
                    header,
                    listOf(u, ug),
                    listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0))),
                    listOf(UsagePlacement(u, pose), UsagePlacement(ug, pose)),
                )
            }.message shouldContain "no shape or sketch is bound to it"
        }

        "a placed sketch with no curves writes nothing" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val u = PlacementFixtures.usage("U-1", asm, skt)
            val e =
                shouldThrow<SketchExportException> {
                    Ap242SketchExporter.export(
                        header,
                        listOf(u),
                        listOf(SketchAssignment(skt, emptyList())),
                        listOf(UsagePlacement(u, pose)),
                    )
                }
            e.kind shouldBe SketchExportErrorKind.EMPTY
        }

        "non-finite or out-of-range placement numbers are refused before the export" {
            shouldThrow<IllegalArgumentException> { RigidPlacement(Vec3(Double.NaN, 0.0, 0.0), Rotation.IDENTITY) }
            shouldThrow<IllegalArgumentException> { RigidPlacement(Vec3(1e300, 0.0, 0.0), Rotation.IDENTITY) }
            shouldThrow<IllegalArgumentException> { Rotation.about(Vec3(0.0, 0.0, Double.POSITIVE_INFINITY), 10.0) }
            shouldThrow<IllegalArgumentException> { Rotation.about(Vec3.Z, Double.NaN) }
        }

        "without a placement or colour on a sketch the bytes equal the export without them" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val other = PlacementFixtures.pd("OTHER")
            val u = PlacementFixtures.usage("U-1", asm, skt)
            val uo = PlacementFixtures.usage("U-O", asm, other)
            val sketches = listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0)))
            val plain = Ap242SketchExporter.export(header, listOf(u, uo), sketches)
            Ap242SketchExporter.export(header, listOf(u, uo), sketches, emptyList(), emptyList()) shouldBe plain
            // legacy leniency: an unrelated placement/colour is ignored while no sketch is targeted
            Ap242SketchExporter.export(
                header,
                listOf(u, uo),
                sketches,
                listOf(UsagePlacement(uo, pose)),
                listOf(UsageStyle(uo, dev.kstep.geometry.style.StepColours.RED)),
            ) shouldBe plain
        }

        "a sketch that is the parent of a usage but is not placed keeps the legacy bytes" {
            val skt = PlacementFixtures.pd("SKT")
            val child = PlacementFixtures.pd("CHILD")
            val u = PlacementFixtures.usage("U-1", skt, child)
            val sketches = listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0)))
            Ap242SketchExporter.export(header, listOf(u), sketches, emptyList(), emptyList()) shouldBe
                Ap242SketchExporter.export(header, listOf(u), sketches)
        }

        "the output survives a raw read and re-render byte for byte" {
            val asm = PlacementFixtures.pd("ASM")
            val skt = PlacementFixtures.pd("SKT")
            val u = PlacementFixtures.usage("U-1", asm, skt)
            val text =
                Ap242SketchExporter.export(
                    header,
                    listOf(u),
                    listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0))),
                    listOf(UsagePlacement(u, pose)),
                )
            val raw = read(text)
            Part21Document(raw.header, raw.instances).render() shouldBe text
        }
    })
