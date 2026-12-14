package dev.kstep.desktop.pick

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.cos
import kotlin.math.sin

private fun check(vararg v: Double) = ContourRules.validate(v)

private fun reason(vararg v: Double) = check(*v).shouldBeInstanceOf<ContourCheck.Bad>().reason

private fun circle(n: Int) =
    DoubleArray(n * 2) {
        val angle = 2.0 * Math.PI * (it / 2) / n
        50.0 + 45.0 * if (it % 2 == 0) cos(angle) else sin(angle)
    }

class ContourValidationTest :
    StringSpec({
        "3 to 64 points" {
            reason(10.0, 10.0, 90.0, 10.0) shouldBe ContourRules.BAD_COUNT
            reason() shouldBe ContourRules.BAD_COUNT
            reason(10.0, 10.0, 90.0) shouldBe ContourRules.BAD_COUNT
            check(10.0, 10.0, 90.0, 10.0, 50.0, 90.0).shouldBeInstanceOf<ContourCheck.Ok>()
            ContourRules.validate(circle(64)).shouldBeInstanceOf<ContourCheck.Ok>()
            ContourRules.validate(circle(65)).shouldBeInstanceOf<ContourCheck.Bad>().reason shouldBe
                ContourRules.BAD_COUNT
            // 64 points and a repeated first one
            val closed = circle(64) + circle(64).copyOf(2)
            ContourRules.validate(closed).shouldBeInstanceOf<ContourCheck.Bad>().reason shouldBe ContourRules.BAD_COUNT
        }

        "only finite values from 0 to 100, and no text names the value" {
            listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0, 100.0001).forEach {
                val text = reason(it, 10.0, 90.0, 10.0, 50.0, 90.0)
                text shouldBe ContourRules.BAD_VALUE
                text shouldNotContain it.toString()
            }
            check(0.0, 0.0, 100.0, 0.0, 50.0, 100.0).shouldBeInstanceOf<ContourCheck.Ok>()
        }

        "neighbours keep their distance, the last and the first too" {
            reason(10.0, 10.0, 10.49, 10.0, 90.0, 10.0, 50.0, 90.0) shouldBe ContourRules.BAD_NEIGHBOURS
            check(10.0, 10.0, 10.5, 10.0, 90.0, 10.0, 50.0, 90.0).shouldBeInstanceOf<ContourCheck.Ok>()
        }

        "a repeated closing point is dropped and the given order stays" {
            val clockwise = doubleArrayOf(10.0, 10.0, 50.0, 90.0, 90.0, 10.0, 10.3, 10.0)
            val ok = ContourRules.validate(clockwise).shouldBeInstanceOf<ContourCheck.Ok>()
            ok.points.toList() shouldBe clockwise.take(6)
            ok.areaPercent shouldBe (32.0 plusOrMinus 1e-9)
        }

        "no crossing, touching or running back" {
            // figure of eight
            reason(10.0, 10.0, 90.0, 90.0, 90.0, 10.0, 10.0, 90.0) shouldBe ContourRules.BAD_CROSSING
            // a point on an edge that is not its neighbour
            reason(10.0, 10.0, 90.0, 10.0, 90.0, 90.0, 50.0, 10.0, 10.0, 90.0) shouldBe ContourRules.BAD_CROSSING
            // back along the edge before
            reason(10.0, 10.0, 90.0, 10.0, 50.0, 10.0, 50.0, 90.0) shouldBe ContourRules.BAD_CROSSING
            // flat
            reason(10.0, 10.0, 50.0, 10.0, 90.0, 10.0) shouldBe ContourRules.BAD_CROSSING
        }

        "at least 1 percent of the face" {
            reason(0.0, 0.0, 10.0, 0.0, 10.0, 9.9, 0.0, 9.9) shouldBe ContourRules.BAD_AREA
            check(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0).shouldBeInstanceOf<ContourCheck.Ok>()
        }

        "the state copies the points and the machine keeps them over an axis change" {
            val points = doubleArrayOf(10.0, 10.0, 90.0, 10.0, 50.0, 90.0)
            val state = SectionMachine.applyContour(SectionState.OFF, points = points)
            points[0] = 99.0
            state.contourPoints[0] shouldBe 10.0
            state.cuts shouldBe true
            val turned = SectionMachine.applyContour(state, axis = 0)
            turned.contourPoints.toList() shouldBe state.contourPoints.toList()
            SectionMachine.flipped(turned).contourKeep shouldBe ContourKeep.Inside
            SectionMachine.flipped(turned).keep shouldBe turned.keep
            SectionMachine.cleared(turned).cuts shouldBe false
            SectionMachine.applyContour(state) shouldBe state
            val none = runCatching { SectionMachine.applyContour(SectionState.OFF) }
            none.exceptionOrNull()!!.message shouldBe ContourRules.NEEDED
            SectionMachine.apply(SectionState.OFF, SectionMode.Contour).cuts shouldBe false
        }

        "a face without size cannot hold a contour" {
            val frame = SectionFrame(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(10.0, 0.0, 5.0))
            frame.contourFaceUsable(0) shouldBe false
            frame.contourFaceUsable(1) shouldBe true
            frame.contourFaceUsable(2) shouldBe false
        }
    })
