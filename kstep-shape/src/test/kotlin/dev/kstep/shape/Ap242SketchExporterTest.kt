package dev.kstep.shape

import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import dev.kstep.step21.Part21EncodingException
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import dev.kstep.step21.referencedIds
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.util.Locale

class Ap242SketchExporterTest :
    StringSpec({
        val header = SketchFixtures.header()

        fun export(
            curves: List<SketchCurve>,
            shapeName: String = "",
        ): String = Ap242SketchExporter.export(header, SketchAssignment(SketchFixtures.pd(), curves, shapeName))

        fun refuse(curves: List<SketchCurve>): SketchExportException =
            shouldThrow<SketchExportException> { export(curves) }

        val quarterArc =
            SketchCurve.Arc(
                center = ProfilePoint(0.0, 0.0),
                start = ProfilePoint(10.0, 0.0),
                end = ProfilePoint(0.0, 10.0),
                radius = 10.0,
                ccw = true,
            )

        "a line is written with a unit direction, a unit vector and its length as trim parameter" {
            val text = export(listOf(SketchFixtures.line(0.0, 0.0, 30.0, 40.0)))
            text shouldContain "CARTESIAN_POINT('',(0.,0.,0.))"
            text shouldContain "DIRECTION('',(0.6,0.8,0.))"
            text shouldContain "VECTOR('',#"
            text shouldContain ",1.);"
            text shouldContain "(PARAMETER_VALUE(0.)),(PARAMETER_VALUE(50.)),.T.,.PARAMETER.)"
            text shouldContain "GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION"
            text shouldContain "FILE_SCHEMA(('${Ap242SketchExporter.AP242_SCHEMA_IDENTIFIER}'))"
        }

        "a circle is written untrimmed around its centre in the z = 0 plane" {
            val text = export(listOf(SketchCurve.Circle(ProfilePoint(10.0, 20.0), 5.0)))
            text shouldContain "CARTESIAN_POINT('',(10.,20.,0.))"
            text shouldContain "CIRCLE('',#"
            text shouldContain ",5.);"
            text shouldNotContain "TRIMMED_CURVE"
        }

        "counter-clockwise and clockwise arcs differ in the sense flag only" {
            val ccw = export(listOf(quarterArc))
            val cw = export(listOf(quarterArc.copy(ccw = false)))
            ccw shouldContain "(#"
            ccw shouldContain ".T.,.CARTESIAN.)"
            cw shouldContain ".F.,.CARTESIAN.)"
            ccw shouldContain "CARTESIAN_POINT('',(10.,0.,0.))"
            ccw shouldContain "CARTESIAN_POINT('',(0.,10.,0.))"
            ccw.replace(".T.,.CARTESIAN.", "X") shouldBe cw.replace(".F.,.CARTESIAN.", "X")
        }

        "a rectangle becomes four trimmed curves in builder order inside one curve set" {
            val text = export(SketchFixtures.rectangle(20.0, 10.0))
            Regex("TRIMMED_CURVE").findAll(text).count() shouldBe 4
            Regex("GEOMETRIC_CURVE_SET").findAll(text).count() shouldBe 1
            val set = Regex("GEOMETRIC_CURVE_SET\\('',\\(([^)]*)\\)\\)").find(text)!!.groupValues[1]
            val ids = set.split(",").map { it.removePrefix("#").toInt() }
            ids shouldBe ids.sorted()
            ids.size shouldBe 4
        }

        "the file reads back, every reference resolves, ids are contiguous and the product definition is linked" {
            val pd = SketchFixtures.pd()
            val curves =
                SketchFixtures.rectangle(20.0, 10.0) + quarterArc + SketchCurve.Circle(ProfilePoint(5.0, 5.0), 2.0)
            val text = Ap242SketchExporter.export(header, SketchAssignment(pd, curves, "outline"))
            val raw = Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT)
            val ids = raw.instances.map { it.id }
            ids shouldBe (1..ids.max()).toList()
            val known = ids.toSet()
            raw.instances.flatMap { it.referencedIds() }.all { it in known } shouldBe true
            raw.header.schemaIdentifiers shouldBe listOf(Ap242SketchExporter.AP242_SCHEMA_IDENTIFIER)

            val pds =
                raw.instances.filterIsInstance<Part21SimpleInstance>().single {
                    it.entityName ==
                        "PRODUCT_DEFINITION_SHAPE"
                }
            pds.args[0] shouldBe Part21Value.Str("outline")
            val pdRef = (pds.args[2] as Part21Value.Ref).id
            raw.instances.first { it.id == pdRef }.let { (it as Part21SimpleInstance).entityName } shouldBe
                "PRODUCT_DEFINITION"
            val sdr =
                raw.instances.filterIsInstance<Part21SimpleInstance>().single {
                    it.entityName ==
                        "SHAPE_DEFINITION_REPRESENTATION"
                }
            (sdr.args[0] as Part21Value.Ref).id shouldBe pds.id
            val rep = raw.instances.first { it.id == (sdr.args[1] as Part21Value.Ref).id } as Part21SimpleInstance
            rep.entityName shouldBe "GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION"
        }

        "the numbers read back unchanged" {
            val curves =
                listOf(
                    SketchFixtures.line(1.25, -2.5, 31.25, 37.5),
                    SketchCurve.Circle(ProfilePoint(-7.5, 3.125), 0.75),
                )
            val raw = Part21Reader.readRawDocument(export(curves), Part21ReadMode.TOLERANT)
            val points =
                raw.instances
                    .filterIsInstance<Part21SimpleInstance>()
                    .filter { it.entityName == "CARTESIAN_POINT" }
                    .map { p ->
                        (p.args[1] as Part21Value.ListValue).items.map { (it as Part21Value.Num).lexeme.toDouble() }
                    }
            points shouldBe
                listOf(
                    listOf(0.0, 0.0, 0.0),
                    listOf(1.25, -2.5, 0.0),
                    listOf(-7.5, 3.125, 0.0),
                )
        }

        "exporting twice gives identical text, whatever the default locale" {
            val curves = SketchFixtures.rectangle(20.5, 10.25) + quarterArc
            val first = export(curves)
            val saved = Locale.getDefault()
            try {
                Locale.setDefault(Locale.GERMANY)
                export(curves) shouldBe first
            } finally {
                Locale.setDefault(saved)
            }
        }

        "arcs of more than 180 degrees keep their orientation" {
            val threeQuarters =
                SketchCurve.Arc(
                    ProfilePoint(0.0, 0.0),
                    ProfilePoint(10.0, 0.0),
                    ProfilePoint(0.0, 10.0),
                    10.0,
                    ccw = false,
                )
            val text = export(listOf(threeQuarters))
            text shouldContain ".F.,.CARTESIAN.)"
        }

        "the shape name is written through the Part-21 string encoding" {
            export(listOf(quarterArc), "it's a part") shouldContain "PRODUCT_DEFINITION_SHAPE('it''s a part',"
            // ADR-0185: backslash and non-ASCII are escaped, control characters are still refused.
            export(listOf(quarterArc), "back\\slash") shouldContain "PRODUCT_DEFINITION_SHAPE('back\\\\slash',"
            export(listOf(quarterArc), "umlaut ä") shouldContain "PRODUCT_DEFINITION_SHAPE('umlaut \\X\\E4',"
            shouldThrow<Part21EncodingException> { export(listOf(quarterArc), "esc\u001Bseq") }
        }

        "non-finite numbers are refused" {
            refuse(listOf(SketchFixtures.line(Double.NaN, 0.0, 1.0, 1.0))).kind shouldBe
                SketchExportErrorKind.NON_FINITE
            refuse(listOf(SketchFixtures.line(0.0, 0.0, 1.0, Double.POSITIVE_INFINITY))).kind shouldBe
                SketchExportErrorKind.NON_FINITE
            refuse(listOf(SketchCurve.Circle(ProfilePoint(0.0, 0.0), Double.NaN))).kind shouldBe
                SketchExportErrorKind.NON_FINITE
        }

        "a radius that is not positive is out of range" {
            refuse(listOf(SketchCurve.Circle(ProfilePoint(0.0, 0.0), 0.0))).kind shouldBe
                SketchExportErrorKind.OUT_OF_RANGE
            refuse(listOf(SketchCurve.Circle(ProfilePoint(0.0, 0.0), -1.0))).kind shouldBe
                SketchExportErrorKind.OUT_OF_RANGE
        }

        "a coordinate above the magnitude cap is out of range" {
            refuse(listOf(SketchFixtures.line(0.0, 0.0, 1e8, 0.0))).kind shouldBe SketchExportErrorKind.OUT_OF_RANGE
        }

        "zero-length lines are degenerate and the message names the curve" {
            val e = refuse(SketchFixtures.rectangle(1.0, 1.0) + SketchFixtures.line(3.0, 3.0, 3.0, 3.0))
            e.kind shouldBe SketchExportErrorKind.DEGENERATE
            e.message!! shouldContain "curve 4 (line)"
            refuse(listOf(SketchFixtures.line(0.0, 0.0, 1e-12, 0.0))).kind shouldBe SketchExportErrorKind.DEGENERATE
        }

        "an arc end point off its circle is degenerate" {
            val e = refuse(listOf(quarterArc.copy(end = ProfilePoint(0.0, 10.001))))
            e.kind shouldBe SketchExportErrorKind.DEGENERATE
            e.message!! shouldContain "curve 0 (arc)"
            refuse(listOf(quarterArc.copy(start = ProfilePoint(10.001, 0.0)))).kind shouldBe
                SketchExportErrorKind.DEGENERATE
        }

        "an arc whose end points coincide is degenerate" {
            refuse(listOf(quarterArc.copy(end = quarterArc.start))).kind shouldBe SketchExportErrorKind.DEGENERATE
        }

        "an empty sketch and too many curves are refused" {
            refuse(emptyList()).kind shouldBe SketchExportErrorKind.EMPTY
            val many = List(Ap242SketchExporter.MAX_CURVES + 1) { SketchFixtures.line(0.0, 0.0, 1.0, 0.0) }
            refuse(many).kind shouldBe SketchExportErrorKind.LIMIT_EXCEEDED
            export(many.dropLast(1)).isNotEmpty() shouldBe true
        }

        "exportToFile creates missing directories and writes nothing when the export fails" {
            val dir = Files.createTempDirectory("kstep-sketch-export-")
            try {
                val target = dir.resolve("a/b/sketch.step")
                val written =
                    Ap242SketchExporter.exportToFile(
                        header,
                        SketchAssignment(SketchFixtures.pd(), listOf(quarterArc)),
                        target,
                    )
                Files.readString(written) shouldBe export(listOf(quarterArc))

                val failing = dir.resolve("never/sketch.step")
                shouldThrow<SketchExportException> {
                    Ap242SketchExporter.exportToFile(
                        header,
                        SketchAssignment(SketchFixtures.pd(), emptyList()),
                        failing,
                    )
                }
                Files.exists(failing) shouldBe false
                Files.exists(failing.parent) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "exportToFile into an unwritable location keeps an existing file and leaves no temporary file" {
            val dir = Files.createTempDirectory("kstep-sketch-export-")
            try {
                val blocker = dir.resolve("blocker")
                Files.writeString(blocker, "keep")
                shouldThrow<java.io.IOException> {
                    Ap242SketchExporter.exportToFile(
                        header,
                        SketchAssignment(SketchFixtures.pd(), listOf(quarterArc)),
                        blocker.resolve("sketch.step"),
                    )
                }
                Files.readString(blocker) shouldBe "keep"

                val existing = dir.resolve("existing.step")
                Files.writeString(existing, "old")
                Files.createDirectory(dir.resolve("asdir.step"))
                shouldThrow<java.io.IOException> {
                    Ap242SketchExporter.exportToFile(
                        header,
                        SketchAssignment(SketchFixtures.pd(), listOf(quarterArc)),
                        dir.resolve("asdir.step"),
                    )
                }
                Files.readString(existing) shouldBe "old"
                val names = Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.toList() }
                names.none { it.startsWith(".kstep-") } shouldBe true
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
