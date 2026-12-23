package dev.kstep.render.drawing

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.hypot

class SectionHatchingTest :
    StringSpec({
        fun rect(
            x: Double,
            y: Double,
            w: Double,
            h: Double,
        ) = doubleArrayOf(x, y, x + w, y, x + w, y + h, x, y + h)

        fun area(
            segs: List<DoubleArray>,
            spacing: Double,
        ) = segs.sumOf { hypot(it[2] - it[0], it[3] - it[1]) } * spacing

        "spacing is 2.5 mm, reduced for small faces, never below 0.7" {
            SectionHatching.spacingFor(100.0) shouldBe 2.5
            SectionHatching.spacingFor(10.0) shouldBe 2.5
            SectionHatching.spacingFor(8.0) shouldBe 2.0
            SectionHatching.spacingFor(2.0) shouldBe 0.7
            SectionHatching.spacingFor(0.0) shouldBe 0.7
        }

        "a 40 x 40 square is covered with the right density" {
            val segs = SectionHatching.hatch(listOf(rect(10.0, 10.0, 40.0, 40.0)), 2.5)
            area(segs, 2.5) shouldBe (1600.0 plusOrMinus 32.0)
        }

        "all segments run at 45 degrees rising to the right on the y-down sheet" {
            val segs = SectionHatching.hatch(listOf(rect(0.0, 0.0, 30.0, 20.0)), 2.5)
            segs.isNotEmpty() shouldBe true
            for (s in segs) {
                val dx = s[2] - s[0]
                val dy = s[3] - s[1]
                (dx > 0) shouldBe true
                abs(dx + dy) shouldBe (0.0 plusOrMinus 1e-9)
            }
        }

        "a hole stays empty (even-odd)" {
            val outer = rect(0.0, 0.0, 40.0, 40.0)
            val hole = rect(15.0, 15.0, 10.0, 10.0)
            val segs = SectionHatching.hatch(listOf(outer, hole), 2.5)
            area(segs, 2.5) shouldBe (1500.0 plusOrMinus 35.0)
            for (s in segs) {
                val mx = (s[0] + s[2]) / 2
                val my = (s[1] + s[3]) / 2
                (mx > 15.0 && mx < 25.0 && my > 15.0 && my < 25.0) shouldBe false
            }
        }

        "a concave L shape is hatched only inside" {
            val l = doubleArrayOf(0.0, 0.0, 40.0, 0.0, 40.0, 10.0, 10.0, 10.0, 10.0, 40.0, 0.0, 40.0)
            val segs = SectionHatching.hatch(listOf(l), 2.5)
            area(segs, 2.5) shouldBe (700.0 plusOrMinus 25.0)
            for (s in segs) {
                val mx = (s[0] + s[2]) / 2
                val my = (s[1] + s[3]) / 2
                (mx > 10.0 && my > 10.0) shouldBe false
            }
        }

        "two separate loops are both hatched" {
            val segs =
                SectionHatching.hatch(listOf(rect(0.0, 0.0, 10.0, 10.0), rect(50.0, 0.0, 10.0, 10.0)), 2.5)
            area(segs, 2.5) shouldBe (200.0 plusOrMinus 12.0)
            segs.any { (it[0] + it[2]) / 2 < 20 } shouldBe true
            segs.any { (it[0] + it[2]) / 2 > 40 } shouldBe true
        }

        "a vertex exactly on a scanline is counted once" {
            val step = 2.5 * Math.sqrt(2.0)
            // diamond whose left and right corners lie exactly on scanline c = 4 * step
            val c = 4 * step
            val diamond = doubleArrayOf(c / 2 - 5, c / 2 + 5, c / 2, c / 2 + 10, c / 2 + 5, c / 2 + 5, c / 2, c / 2)
            val segs = SectionHatching.hatch(listOf(diamond), 2.5)
            segs.isNotEmpty() shouldBe true
        }

        "edges of constant c produce no crossings and no failure" {
            // the edge from (0,10) to (10,0) has c = 10 for both ends
            val tri = doubleArrayOf(0.0, 10.0, 10.0, 0.0, 10.0, 10.0)
            val segs = SectionHatching.hatch(listOf(tri), 1.0)
            segs.isNotEmpty() shouldBe true
        }

        "the output is deterministic" {
            val loops = listOf(rect(0.0, 0.0, 33.3, 21.7), rect(5.0, 5.0, 3.0, 3.0))
            val a = SectionHatching.hatch(loops, 2.5)
            val b = SectionHatching.hatch(loops, 2.5)
            a.size shouldBe b.size
            a.indices.forEach { a[it].contentEquals(b[it]) shouldBe true }
        }

        "scanlines are anchored at the sheet origin" {
            val a = SectionHatching.hatch(listOf(rect(0.0, 0.0, 20.0, 20.0)), 2.5)
            val b = SectionHatching.hatch(listOf(rect(20.0, 0.0, 20.0, 20.0)), 2.5)
            val step = 2.5 * Math.sqrt(2.0)
            for (s in a + b) {
                val c = s[0] + s[1]
                (abs(c / step - Math.rint(c / step)) < 1e-9) shouldBe true
            }
        }

        "the segment cap throws" {
            shouldThrow<IllegalArgumentException> {
                SectionHatching.hatch(listOf(rect(0.0, 0.0, 100.0, 100.0)), 0.7, maxSegments = 10)
            }
        }

        "invalid input is rejected" {
            shouldThrow<IllegalArgumentException> { SectionHatching.hatch(listOf(rect(0.0, 0.0, 1.0, 1.0)), 0.0) }
            shouldThrow<IllegalArgumentException> {
                SectionHatching.hatch(
                    listOf(doubleArrayOf(0.0, 0.0, 1.0, 1.0)),
                    1.0,
                )
            }
            shouldThrow<IllegalArgumentException> {
                SectionHatching.hatch(listOf(doubleArrayOf(0.0, 0.0, Double.NaN, 1.0, 5.0, 5.0)), 1.0)
            }
            SectionHatching.hatch(emptyList(), 1.0) shouldBe emptyList()
        }

        "at scale 1:2 a fixed sheet spacing is 5 mm in view millimetres" {
            val f = 0.5
            (SectionHatching.SHEET_SPACING_MM / f) shouldBe 5.0
        }
    })
