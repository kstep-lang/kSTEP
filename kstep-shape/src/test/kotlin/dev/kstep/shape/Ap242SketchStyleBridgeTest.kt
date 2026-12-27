package dev.kstep.shape

import dev.kstep.geometry.style.StepColour
import dev.kstep.geometry.style.StyleException
import dev.kstep.step21.Part21RawDocument
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

// ADR-0144: instance colours on placed sketch products (curve styles, opaque only).
class Ap242SketchStyleBridgeTest :
    StringSpec({
        val header = SketchFixtures.header()
        val red = StepColour.rgb(1.0, 0.0, 0.0)
        val asm = PlacementFixtures.pd("ASM")
        val skt = PlacementFixtures.pd("SKT")
        val u = PlacementFixtures.usage("U-1", asm, skt)
        val sketches = listOf(SketchAssignment(skt, SketchFixtures.rectangle(20.0, 10.0)))
        val pose = RigidPlacement(Vec3(3.0, 4.0, 5.0), Rotation.IDENTITY)

        fun export(styles: List<UsageStyle>) =
            Ap242SketchExporter.export(header, listOf(u), sketches, listOf(UsagePlacement(u, pose)), styles)

        fun read(text: String): Part21RawDocument = Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT)

        fun count(
            text: String,
            entity: String,
        ) = Regex("=$entity\\(").findAll(text).count()

        "an opaque colour writes one curve style chain and one STYLED_ITEM per curve, the reader returns the colour" {
            val colour = StepColour.rgba(0.25, 0.5, 0.75, 1.0)
            val text = export(listOf(UsageStyle(u, colour)))
            count(text, "CURVE_STYLE") shouldBe 1
            count(text, "DRAUGHTING_PRE_DEFINED_CURVE_FONT") shouldBe 1
            count(text, "STYLED_ITEM") shouldBe 4
            count(text, "MECHANICAL_DESIGN_GEOMETRIC_PRESENTATION_REPRESENTATION") shouldBe 1
            text shouldContain "POSITIVE_LENGTH_MEASURE(0.1)"
            Ap242InstanceStyleReader.read(read(text)) shouldBe mapOf("U-1" to colour)
        }

        "a colour alone, without place(...), places the sketch at the identity and colours it" {
            val text = Ap242SketchExporter.export(header, listOf(u), sketches, emptyList(), listOf(UsageStyle(u, red)))
            count(text, "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION") shouldBe 1
            Ap242InstanceStyleReader.read(read(text)) shouldBe mapOf("U-1" to red)
            Ap242PlacementReader.read(read(text)).getValue("U-1").isIdentity shouldBe true
        }

        "the file without the colour is an entity prefix of the file with it" {
            val base = read(export(emptyList()))
            val styled = read(export(listOf(UsageStyle(u, red))))
            styled.instances.take(base.instances.size) shouldBe base.instances
            (styled.instances.size > base.instances.size) shouldBe true
        }

        "every added entity is on the sketch allow-list and refers only to existing ids" {
            val base = read(export(emptyList()))
            val styled = read(export(listOf(UsageStyle(u, red))))
            val added = styled.instances.drop(base.instances.size)
            added
                .map { (it as Part21SimpleInstance).entityName }
                .toSet()
                .all { it in Ap242InstanceStyleBridge.SKETCH_STYLE_ENTITY_NAMES } shouldBe true
        }

        "verify refuses a foreign entity and a reference to an id that is not allowed" {
            val ok =
                Part21SimpleInstance(
                    10,
                    "COLOUR_RGB",
                    listOf(Part21Value.Str(""), Part21Value.Num("1.0"), Part21Value.Num("0.0"), Part21Value.Num("0.0")),
                )
            Ap242InstanceStyleBridge.verify(listOf(ok), emptySet(), Ap242InstanceStyleBridge.SKETCH_STYLE_ENTITY_NAMES)
            val foreign = Part21SimpleInstance(11, "CARTESIAN_POINT", listOf(Part21Value.Str("")))
            shouldThrow<ShapeExportException> {
                Ap242InstanceStyleBridge.verify(
                    listOf(ok, foreign),
                    emptySet(),
                    Ap242InstanceStyleBridge.SKETCH_STYLE_ENTITY_NAMES,
                )
            }.message shouldContain "allow-list"
            val dangling =
                Part21SimpleInstance(
                    12,
                    "SHAPE_REPRESENTATION",
                    listOf(
                        Part21Value.Str(""),
                        Part21Value.ListValue(listOf(Part21Value.Ref(99))),
                        Part21Value.Ref(98),
                    ),
                )
            shouldThrow<ShapeExportException> {
                Ap242InstanceStyleBridge.verify(
                    listOf(dangling),
                    emptySet(),
                    Ap242InstanceStyleBridge.SKETCH_STYLE_ENTITY_NAMES,
                )
            }.message shouldContain "may not"
        }

        "a translucent colour on a sketch usage is refused with the pinned message" {
            shouldThrow<ShapeExportException> {
                export(listOf(UsageStyle(u, StepColour.rgba(1.0, 0.0, 0.0, 0.5))))
            }.message shouldBe
                "instance colour of usage 'U-1' on a sketch product must be opaque: " +
                "a STEP curve style has no transparency"
        }

        "an invalid alpha never reaches the writer" {
            for (a in listOf(Double.NaN, 1.5, -0.1)) {
                shouldThrow<StyleException> { StepColour.rgba(1.0, 0.0, 0.0, a) }
            }
        }

        "a second colour for one usage is refused" {
            shouldThrow<ShapeExportException> {
                export(listOf(UsageStyle(u, red), UsageStyle(u, StepColour.rgb(0.0, 1.0, 0.0))))
            }.message shouldContain "more than one instance colour"
        }

        "the styled-item bound is enforced" {
            val plan = AssemblyGeometryGraph.plan(listOf(u), listOf(skt), emptyList())
            val planned = Ap242InstanceStyleBridge.plan(listOf(UsageStyle(u, red)), plan, emptyList(), listOf(skt))
            val refs =
                listOf(
                    UsageEntityRefs(
                        usage = u,
                        placementShapeId = 1,
                        placementAxisId = 2,
                        parentRepresentationId = 3,
                        childRepresentationId = 4,
                        childOriginAxisId = 5,
                    ),
                )
            val curves = listOf(10, 11, 12)

            fun build(max: Int) =
                Ap242InstanceStyleBridge.buildSketch(
                    planned,
                    refs,
                    startId = 100,
                    curveIdsOfChild = { curves },
                    contextIdOf = { 7 },
                    childOf = { plan.usages.single().child },
                    maxStyledItems = max,
                )
            build(3).count { (it as Part21SimpleInstance).entityName == "STYLED_ITEM" } shouldBe 3
            shouldThrow<ShapeExportException> { build(2) }.message shouldContain "too many styled items"
        }

        "a sketch without curves in the representation fails closed in buildSketch" {
            val plan = AssemblyGeometryGraph.plan(listOf(u), listOf(skt), emptyList())
            val planned = Ap242InstanceStyleBridge.plan(listOf(UsageStyle(u, red)), plan, emptyList(), listOf(skt))
            val refs = listOf(UsageEntityRefs(u, 1, 2, 3, 4, 5))
            shouldThrow<ShapeExportException> {
                Ap242InstanceStyleBridge.buildSketch(
                    planned,
                    refs,
                    100,
                    curveIdsOfChild = { Ap242InstanceStyleBridge.curveIdsOf(emptyMap(), 4) },
                    contextIdOf = { 7 },
                    childOf = { plan.usages.single().child },
                )
            }.message shouldContain "no curve"
        }

        "a colour on a usage whose child is no registered sketch fails closed" {
            val ghost = PlacementFixtures.pd("GHOST")
            val ug = PlacementFixtures.usage("U-G", asm, ghost)
            shouldThrow<ShapeExportException> {
                Ap242SketchExporter.export(
                    header,
                    listOf(u, ug),
                    sketches,
                    listOf(UsagePlacement(u, pose)),
                    listOf(UsageStyle(ug, red)),
                )
            }.message shouldContain "whose child carries no geometry"
        }

        "a colour on a sub-assembly that holds only a sketch fails closed with the hint" {
            val top = PlacementFixtures.pd("TOP")
            val sub = PlacementFixtures.pd("SUB")
            val s2 = PlacementFixtures.pd("S2")
            val uSub = PlacementFixtures.usage("U-SUB", top, sub)
            val uS = PlacementFixtures.usage("U-S", sub, s2)
            shouldThrow<ShapeExportException> {
                Ap242SketchExporter.export(
                    header,
                    listOf(uSub, uS),
                    listOf(SketchAssignment(s2, SketchFixtures.rectangle(5.0, 5.0))),
                    listOf(UsagePlacement(uS, pose)),
                    listOf(UsageStyle(uSub, red)),
                )
            }.message shouldContain "colour the sketch usage itself"
        }
    })
