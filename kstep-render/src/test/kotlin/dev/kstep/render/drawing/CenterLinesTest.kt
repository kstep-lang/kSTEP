package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.ViewCenterItem
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.hypot

/** ADR-0180: placing the centre-line items on the sheet, OCCT-free. */
class CenterLinesTest :
    StringSpec({
        fun length(l: DoubleArray) = hypot(l[2] - l[0], l[3] - l[1])

        "the overshoot is 3 mm of paper at every scale" {
            for (f in listOf(0.5, 1.0, 2.0)) {
                val r = CenterLines.build(listOf(ViewCenterItem.Line(0.0, 0.0, 0.0, 40.0)), 100.0, 200.0, f)
                val l = r.segments.single()
                length(l) shouldBe (40.0 * f + 6.0).plusOrMinus(1e-9)
                // view y points up, the sheet down: the line starts 3 mm below the view point (0,0)
                l[1] shouldBe (200.0 + 3.0).plusOrMinus(1e-9)
                l[3] shouldBe (200.0 - 40.0 * f - 3.0).plusOrMinus(1e-9)
                l[0] shouldBe 100.0
            }
        }

        "a line shorter than a millimetre of paper is skipped" {
            CenterLines.build(listOf(ViewCenterItem.Line(0.0, 0.0, 0.0, 0.9)), 0.0, 0.0, 1.0).isEmpty shouldBe true
            CenterLines.build(listOf(ViewCenterItem.Line(0.0, 0.0, 0.0, 1.5)), 0.0, 0.0, 1.0).isEmpty shouldBe false
            CenterLines.build(listOf(ViewCenterItem.Line(0.0, 0.0, 0.0, 1.5)), 0.0, 0.0, 0.5).isEmpty shouldBe true
        }

        "a cross is four half segments that start at the centre" {
            val r = CenterLines.build(listOf(ViewCenterItem.Cross(10.0, 20.0, 10.0)), 0.0, 100.0, 1.0)
            r.solidSegments.size shouldBe 0
            r.segments.size shouldBe 4
            for (s in r.segments) {
                s[0] shouldBe 10.0
                s[1] shouldBe 80.0
                length(s) shouldBe 13.0.plusOrMinus(1e-9)
            }
        }

        "a cross smaller than half a millimetre is skipped, the radius scales with the view" {
            CenterLines.build(listOf(ViewCenterItem.Cross(0.0, 0.0, 0.4)), 0.0, 0.0, 1.0).isEmpty shouldBe true
            CenterLines.build(listOf(ViewCenterItem.Cross(0.0, 0.0, 0.6)), 0.0, 0.0, 0.5).isEmpty shouldBe true
            CenterLines.build(listOf(ViewCenterItem.Cross(0.0, 0.0, 0.6)), 0.0, 0.0, 1.0).isEmpty shouldBe false
        }

        "a small cross has solid arms, a bigger one dashed arms" {
            val small = CenterLines.build(listOf(ViewCenterItem.Cross(0.0, 0.0, 3.0)), 0.0, 0.0, 1.0)
            small.solidSegments.size shouldBe 4
            small.segments.size shouldBe 0
            val edge = CenterLines.build(listOf(ViewCenterItem.Cross(0.0, 0.0, 3.75)), 0.0, 0.0, 1.0)
            edge.solidSegments.size shouldBe 4
            val big = CenterLines.build(listOf(ViewCenterItem.Cross(0.0, 0.0, 4.0)), 0.0, 0.0, 1.0)
            big.segments.size shouldBe 4
            big.solidSegments.size shouldBe 0
        }

        "a line on a cutting-plane chain is dropped, a parallel one 1 mm away is not" {
            val chain = doubleArrayOf(0.0, 50.0, 100.0, 50.0)
            val on = ViewCenterItem.Line(0.0, 0.0, 40.0, 0.0) // sheet y = 50 with offsetY 50
            CenterLines.build(listOf(on), 10.0, 50.0, 1.0, listOf(chain)).isEmpty shouldBe true
            CenterLines.build(listOf(on), 10.0, 51.0, 1.0, listOf(chain)).isEmpty shouldBe false
            val tilted = ViewCenterItem.Line(0.0, 0.0, 40.0, 5.0)
            CenterLines.build(listOf(tilted), 10.0, 50.0, 1.0, listOf(chain)).isEmpty shouldBe false
        }

        "an empty item list and non-finite items give nothing" {
            CenterLines.build(emptyList(), 0.0, 0.0, 1.0).isEmpty shouldBe true
            CenterLines.build(listOf(ViewCenterItem.Cross(Double.NaN, 0.0, 5.0)), 0.0, 0.0, 1.0).isEmpty shouldBe true
        }

        "a spoke whose material run is under six millimetres of paper is dropped" {
            fun spoke(run: Double) = ViewCenterItem.Line(0.0, 0.0, 30.0, 0.0, run)
            CenterLines.build(listOf(spoke(11.9)), 0.0, 0.0, 0.5).isEmpty shouldBe true
            CenterLines.build(listOf(spoke(12.0)), 0.0, 0.0, 0.5).isEmpty shouldBe false
            CenterLines.build(listOf(spoke(12.0)), 0.0, 0.0, 1.0).isEmpty shouldBe false
        }

        "a line that is no spoke candidate is kept however short" {
            CenterLines.build(listOf(ViewCenterItem.Line(0.0, 0.0, 4.0, 0.0)), 0.0, 0.0, 0.5).isEmpty shouldBe false
        }

        "a cross is not touched by the spoke rule" {
            CenterLines.build(listOf(ViewCenterItem.Cross(0.0, 0.0, 10.0)), 0.0, 0.0, 0.5).isEmpty shouldBe false
        }

        "the spoke limit equals the first dash of the chain pattern" {
            CenterLines.MIN_SPOKE_PAPER_MM shouldBe
                CenterLines.DASH_SVG
                    .split(" ")
                    .first()
                    .toDouble()
            CenterLines.MIN_SPOKE_PAPER_MM shouldBe 6.0
        }

        "collinear lines without overlap are kept, an overlap of 2 mm is dropped" {
            // mark on y = 10 from x 0..20 (sheet coordinates); centre line (after its 3 mm overshoot) x 21..41 vs 18..38
            val avoid = listOf(doubleArrayOf(0.0, 10.0, 20.0, 10.0))
            val gap = CenterLines.build(listOf(ViewCenterItem.Line(24.0, 0.0, 44.0, 0.0)), 0.0, 10.0, 1.0, avoid)
            gap.segments.size shouldBe 1
            val over = CenterLines.build(listOf(ViewCenterItem.Line(19.0, 0.0, 44.0, 0.0)), 0.0, 10.0, 1.0, avoid)
            over.segments.size shouldBe 0
        }
    })
