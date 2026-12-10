package dev.kstep.shape

import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith

class SketchDxfWriterTest :
    StringSpec({
        val v = VectorTestSupport

        fun dxf(vararg sketches: List<SketchCurve>) = SketchDxfWriter.write(sketches.toList())

        fun arcOf(curve: SketchCurve): VectorTestSupport.DxfEntity =
            v.entities(dxf(listOf(curve))).single().also { it.type shouldBe "ARC" }

        "the file is a complete R12 drawing of group code pairs" {
            val text = dxf(listOf(SketchFixtures.line(0.0, 0.0, 10.0, 5.0)))
            text shouldStartWith "0\r\nSECTION\r\n2\r\nHEADER\r\n"
            text shouldEndWith "0\r\nENDSEC\r\n0\r\nEOF\r\n"
            val pairs = v.pairs(text)
            pairs shouldContain (1 to "AC1009")
            pairs shouldContain (9 to "\$ACADVER")
            pairs shouldContain (70 to "4")
            pairs.count { it == (0 to "SECTION") } shouldBe 3
            pairs.count { it == (0 to "ENDSEC") } shouldBe 3
            pairs.count { it == (0 to "ENDTAB") } shouldBe 2
            pairs shouldContain (2 to "LTYPE")
            pairs shouldContain (2 to "CONTINUOUS")
            text.all { it.code in 0..127 } shouldBe true
        }

        "a counter-clockwise quarter arc keeps its angles" {
            val e = arcOf(v.arc(0.0, 0.0, 1.0, 0.0, 90.0, true))
            e.d(50) shouldBe 0.0
            e.d(51) shouldBe 90.0
            e.d(40) shouldBe 1.0
        }

        "a clockwise arc swaps start and end so that the arc stays counter-clockwise" {
            val e = arcOf(v.arc(0.0, 0.0, 1.0, 0.0, 90.0, false))
            e.d(50) shouldBe 90.0
            e.d(51) shouldBe 0.0
        }

        "arcs over zero degrees, in every quadrant, a half circle and an off-origin centre" {
            arcOf(v.arc(0.0, 0.0, 2.0, 350.0, 10.0, true)).let {
                it.d(50) shouldBe 350.0
                it.d(51) shouldBe 10.0
            }
            val quadrants = listOf(20.0 to 70.0, 110.0 to 160.0, 200.0 to 250.0, 290.0 to 340.0)
            for ((a, b) in quadrants) {
                val e = arcOf(v.arc(1.0, 2.0, 3.0, a, b, true))
                e.d(50) shouldBe a
                e.d(51) shouldBe b
                e.d(10) shouldBe 1.0
                e.d(20) shouldBe 2.0
            }
            arcOf(v.arc(0.0, 0.0, 1.0, 0.0, 180.0, true)).let {
                it.d(50) shouldBe 0.0
                it.d(51) shouldBe 180.0
            }
            // negative atan2 results are mapped into [0, 360)
            arcOf(v.arc(0.0, 0.0, 1.0, -60.0, -20.0, true)).let {
                it.d(50) shouldBe 300.0
                it.d(51) shouldBe 340.0
            }
        }

        "entities round-trip: counts, layers and geometry within 1e-6" {
            val curves =
                listOf(
                    SketchFixtures.line(0.0, 0.0, 10.0, 5.0),
                    SketchCurve.Circle(ProfilePoint(3.0, -4.0), 2.5),
                    v.arc(1.0, 1.0, 4.0, 30.0, 200.0, true),
                    v.arc(-2.0, 5.0, 3.0, 10.0, 100.0, false),
                )
            val text = dxf(curves)
            val entities = v.entities(text)
            entities.map { it.type } shouldContainExactly listOf("LINE", "CIRCLE", "ARC", "ARC")
            entities.map { it.layer }.toSet() shouldBe setOf("SKETCH_1")
            v.layerTable(text) shouldContainExactly listOf("0", "SKETCH_1")
            entities[1].d(40) shouldBe 2.5
            // traversal-independent comparison of the end points (the clockwise arc was swapped)
            for (i in curves.indices) {
                if (curves[i] is SketchCurve.Circle) continue
                v.dxfEndpoints(entities[i]) shouldBe v.curveEndpoints(curves[i])
            }
        }

        "z is zero on every point" {
            val e = v.entities(dxf(listOf(SketchFixtures.line(0.0, 0.0, 1.0, 1.0)))).single()
            e.d(30) shouldBe 0.0
            e.d(31) shouldBe 0.0
        }

        "units are millimetres: 25.4 stays 25.4" {
            val e = v.entities(dxf(listOf(SketchFixtures.line(0.0, 0.0, 25.4, 0.0)))).single()
            e.values[11] shouldBe "25.4"
        }

        "several sketches become layers SKETCH_1 and SKETCH_2, each defined in the layer table" {
            val text =
                dxf(
                    listOf(SketchFixtures.line(0.0, 0.0, 1.0, 0.0)),
                    listOf(SketchFixtures.line(0.0, 1.0, 1.0, 1.0), SketchCurve.Circle(ProfilePoint(0.0, 0.0), 1.0)),
                )
            v.entities(text).map { it.layer } shouldContainExactly listOf("SKETCH_1", "SKETCH_2", "SKETCH_2")
            v.layerTable(text) shouldContainExactly listOf("0", "SKETCH_1", "SKETCH_2")
            v.pairs(text) shouldContain (70 to "3")
        }

        "a closed contour of lines and arcs keeps its end points together" {
            // 20 x 10 rectangle with corner radius 2: corners traversed counter-clockwise (arcs ccw) and clockwise mixed
            val r = 2.0
            val curves =
                listOf(
                    SketchFixtures.line(r, 0.0, 20.0 - r, 0.0),
                    v.arc(20.0 - r, r, r, 270.0, 360.0, true),
                    SketchFixtures.line(20.0, r, 20.0, 10.0 - r),
                    v.arc(20.0 - r, 10.0 - r, r, 0.0, 90.0, true),
                    SketchFixtures.line(20.0 - r, 10.0, r, 10.0),
                    v.arc(r, 10.0 - r, r, 90.0, 180.0, false).let {
                        // the same quarter drawn clockwise: from 180 to 90
                        v.arc(r, 10.0 - r, r, 180.0, 90.0, false)
                    },
                    SketchFixtures.line(0.0, 10.0 - r, 0.0, r),
                    v.arc(r, r, r, 180.0, 270.0, true),
                )
            val ends = v.entities(dxf(curves)).map { v.dxfEndpoints(it) }
            // every end point occurs in exactly two entities
            val all = ends.flatMap { it.toList() }.groupingBy { it }.eachCount()
            all.size shouldBe 8
            all.values.all { it == 2 } shouldBe true
        }

        "output is deterministic and never contains user text" {
            val name = "<script>\"evil\"</script>"
            val sketch =
                SketchAssignment(SketchFixtures.pd(), listOf(SketchFixtures.line(0.0, 0.0, 1.0, 1.0)), "x")
            val a = SketchDxfWriter.writeAssignments(listOf(sketch.copy(shapeName = "AAA")))
            val b = SketchDxfWriter.writeAssignments(listOf(sketch.copy(shapeName = "BBB")))
            a shouldBe b
            a shouldNotContain "AAA"
            a shouldNotContain name
            dxf(listOf(SketchFixtures.line(0.0, 0.0, 1.0, 1.0))) shouldBe
                dxf(listOf(SketchFixtures.line(0.0, 0.0, 1.0, 1.0)))
        }

        "hostile numbers and empty input are refused and nothing is produced" {
            shouldThrow<SketchExportException> { SketchDxfWriter.write(emptyList()) }.kind shouldBe
                SketchExportErrorKind.EMPTY
            shouldThrow<SketchExportException> {
                dxf(listOf(SketchFixtures.line(0.0, 0.0, Double.NaN, 0.0)))
            }.kind shouldBe SketchExportErrorKind.NON_FINITE
            shouldThrow<SketchExportException> {
                dxf(listOf(SketchFixtures.line(0.0, 0.0, 2e7, 0.0)))
            }.kind shouldBe SketchExportErrorKind.OUT_OF_RANGE
        }
    })
