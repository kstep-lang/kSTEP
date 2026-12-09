package dev.kstep.shape

import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.referencedIds
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files

// Welle L2 (ADR-0132): several sketches in one file, byte identity of the single-sketch export with v0.8.0.
class Ap242SketchExporterMultiTest :
    StringSpec({
        val header = SketchFixtures.header()

        fun goldenCurves() =
            listOf(
                SketchFixtures.line(0.0, 0.0, 30.0, 40.0),
                SketchFixtures.line(30.0, 40.0, 0.0, 40.0),
                SketchCurve.Circle(ProfilePoint(10.0, 20.0), 5.0),
                SketchCurve.Arc(ProfilePoint(0.0, 0.0), ProfilePoint(10.0, 0.0), ProfilePoint(0.0, 10.0), 10.0, true),
            )

        fun golden(name: String): String =
            Ap242SketchExporterMultiTest::class.java
                .getResourceAsStream("/golden/sketch-single-v0.8.0-$name.step")!!
                .use { String(it.readBytes(), Charsets.UTF_8) }

        fun count(
            text: String,
            entity: String,
        ) = Regex("=$entity\\(").findAll(text).count()

        "the single-sketch export is byte-identical to the v0.8.0 golden (shape name w)" {
            Ap242SketchExporter.export(header, SketchAssignment(SketchFixtures.pd(), goldenCurves(), "w")) shouldBe
                golden("w")
        }

        "the single-sketch export is byte-identical to the v0.8.0 golden (empty shape name)" {
            Ap242SketchExporter.export(header, SketchAssignment(SketchFixtures.pd(), goldenCurves())) shouldBe
                golden("empty")
        }

        "the multi-sketch entry point with one sketch and no roots gives the same bytes as the golden" {
            val pd = SketchFixtures.pd()
            Ap242SketchExporter.export(header, emptyList(), listOf(SketchAssignment(pd, goldenCurves(), "w"))) shouldBe
                golden("w")
        }

        "two sketches become two products with one application protocol definition and one category" {
            val a = SketchAssignment(PlacementFixtures.pd("A"), SketchFixtures.rectangle(20.0, 10.0), "first")
            val b =
                SketchAssignment(
                    PlacementFixtures.pd("B"),
                    listOf(SketchCurve.Circle(ProfilePoint(1.0, 2.0), 3.0)),
                    "second",
                )
            val text = Ap242SketchExporter.export(header, emptyList(), listOf(a, b))
            count(text, "GEOMETRIC_CURVE_SET") shouldBe 2
            count(text, "PRODUCT_DEFINITION_SHAPE") shouldBe 2
            count(text, "SHAPE_DEFINITION_REPRESENTATION") shouldBe 2
            count(text, "APPLICATION_PROTOCOL_DEFINITION") shouldBe 1
            count(text, "PRODUCT_RELATED_PRODUCT_CATEGORY") shouldBe 1
            count(text, "PRODUCT_DEFINITION") shouldBe 2
            text shouldContain "PRODUCT_DEFINITION_SHAPE('first',"
            text shouldContain "PRODUCT_DEFINITION_SHAPE('second',"
            text shouldContain "FILE_SCHEMA(('${Ap242SketchExporter.AP242_SCHEMA_IDENTIFIER}'))"
        }

        "ids are contiguous and unique, every reference resolves, the file reads back" {
            val a = SketchAssignment(PlacementFixtures.pd("A"), SketchFixtures.rectangle(20.0, 10.0))
            val b = SketchAssignment(PlacementFixtures.pd("B"), SketchFixtures.rectangle(5.0, 5.0))
            val text = Ap242SketchExporter.export(header, emptyList(), listOf(a, b))
            val raw = Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT)
            // file order is structure, geometry, bridge, so the ids are contiguous as a set, not in sequence
            val ids = raw.instances.map { it.id }
            ids.sorted() shouldBe (1..ids.max()).toList()
            val known = ids.toSet()
            raw.instances.flatMap { it.referencedIds() }.all { it in known } shouldBe true
            raw.instances.filterIsInstance<Part21SimpleInstance>().count {
                it.entityName == "GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION"
            } shouldBe 2
        }

        "a sketch product that is also a root is emitted once, extra sketch products come after the roots" {
            val rootPd = PlacementFixtures.pd("ROOT")
            val other = PlacementFixtures.pd("OTHER")
            val text =
                Ap242SketchExporter.export(
                    header,
                    listOf<Any>(rootPd),
                    listOf(
                        SketchAssignment(rootPd, SketchFixtures.rectangle(2.0, 2.0)),
                        SketchAssignment(other, SketchFixtures.rectangle(3.0, 3.0)),
                    ),
                )
            count(text, "PRODUCT_DEFINITION") shouldBe 2
            text.indexOf("'ROOT-D'") shouldBe text.lastIndexOf("'ROOT-D'")
            (text.indexOf("PRODUCT_DEFINITION('ROOT-D'") < text.indexOf("PRODUCT_DEFINITION('OTHER-D'")) shouldBe true
        }

        "roots without any sketch product structure are emitted next to the sketches" {
            val rootPd = PlacementFixtures.pd("ROOT")
            val text =
                Ap242SketchExporter.export(
                    header,
                    listOf<Any>(rootPd),
                    listOf(SketchAssignment(PlacementFixtures.pd("S"), SketchFixtures.rectangle(2.0, 2.0))),
                )
            text shouldContain "PRODUCT_DEFINITION('ROOT-D'"
            text shouldContain "PRODUCT_DEFINITION('S-D'"
            count(text, "PRODUCT_DEFINITION_SHAPE") shouldBe 1
        }

        "the same product definition in two sketches is refused as a duplicate product" {
            val pd = PlacementFixtures.pd("DUP")
            val e =
                shouldThrow<SketchExportException> {
                    Ap242SketchExporter.export(
                        header,
                        emptyList(),
                        listOf(
                            SketchAssignment(pd, SketchFixtures.rectangle(2.0, 2.0)),
                            SketchAssignment(pd, SketchFixtures.rectangle(3.0, 3.0)),
                        ),
                    )
                }
            e.kind shouldBe SketchExportErrorKind.DUPLICATE_PRODUCT
            e.message!! shouldContain "DUP-D"
        }

        "no sketch at all is refused as empty" {
            shouldThrow<SketchExportException> {
                Ap242SketchExporter.export(
                    header,
                    emptyList(),
                    emptyList(),
                )
            }.kind shouldBe
                SketchExportErrorKind.EMPTY
        }

        "more than 256 sketches are refused" {
            val sketches =
                (0..Ap242SketchExporter.MAX_SKETCHES).map {
                    SketchAssignment(PlacementFixtures.pd("S$it"), SketchFixtures.rectangle(1.0, 1.0))
                }
            val e = shouldThrow<SketchExportException> { Ap242SketchExporter.export(header, emptyList(), sketches) }
            e.kind shouldBe SketchExportErrorKind.LIMIT_EXCEEDED
            e.message!! shouldContain "too many sketches"
        }

        "more than 50000 curves in total are refused although every sketch is within its own limit" {
            val many = List(Ap242SketchExporter.MAX_CURVES) { SketchFixtures.line(0.0, 0.0, 1.0, it + 1.0) }
            val sketches = (0 until 6).map { SketchAssignment(PlacementFixtures.pd("S$it"), many) }
            val e = shouldThrow<SketchExportException> { Ap242SketchExporter.export(header, emptyList(), sketches) }
            e.kind shouldBe SketchExportErrorKind.LIMIT_EXCEEDED
            e.message!! shouldContain "over all sketches"
        }

        "errors carry a sketch prefix when there are several sketches and none for a single sketch" {
            val good = SketchAssignment(PlacementFixtures.pd("G"), SketchFixtures.rectangle(1.0, 1.0))
            val bad =
                SketchAssignment(PlacementFixtures.pd("B"), listOf(SketchFixtures.line(0.0, 0.0, Double.NaN, 1.0)))
            val multi =
                shouldThrow<SketchExportException> {
                    Ap242SketchExporter.export(
                        header,
                        emptyList(),
                        listOf(good, bad),
                    )
                }
            multi.kind shouldBe SketchExportErrorKind.NON_FINITE
            multi.message!! shouldContain "sketch 2: curve 0 (line)"
            val single = shouldThrow<SketchExportException> { Ap242SketchExporter.export(header, bad) }
            single.message!! shouldContain "curve 0 (line)"
            single.message!! shouldNotContain "sketch"
        }

        "an empty sketch among several is refused with its number" {
            val good = SketchAssignment(PlacementFixtures.pd("G"), SketchFixtures.rectangle(1.0, 1.0))
            val empty = SketchAssignment(PlacementFixtures.pd("E"), emptyList())
            val e =
                shouldThrow<SketchExportException> {
                    Ap242SketchExporter.export(
                        header,
                        emptyList(),
                        listOf(good, empty),
                    )
                }
            e.kind shouldBe SketchExportErrorKind.EMPTY
            e.message!! shouldContain "sketch 2: "
        }

        "exportToFile with several sketches writes nothing when the export fails" {
            val dir = Files.createTempDirectory("kstep-multi-sketch-")
            val target = dir.resolve("out.step")
            val pd = PlacementFixtures.pd("DUP")
            shouldThrow<SketchExportException> {
                Ap242SketchExporter.exportToFile(
                    header,
                    emptyList(),
                    listOf(
                        SketchAssignment(pd, SketchFixtures.rectangle(2.0, 2.0)),
                        SketchAssignment(pd, SketchFixtures.rectangle(3.0, 3.0)),
                    ),
                    target,
                )
            }
            Files.exists(target) shouldBe false
        }
    })
