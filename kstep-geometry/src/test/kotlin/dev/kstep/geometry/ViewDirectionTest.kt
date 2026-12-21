package dev.kstep.geometry

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.sqrt

/** ADR-0166 D3/D4: axes are unit, orthogonal and keep Z up; SIDE swaps with the projection method. */
class ViewDirectionTest :
    StringSpec({
        fun dot(
            a: DoubleArray,
            b: DoubleArray,
        ) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        "every axis pair is a unit, orthogonal pair" {
            for (d in ViewDirection.entries) {
                sqrt(dot(d.normal, d.normal)) shouldBe (1.0.plusOrMinus(1e-12))
                sqrt(dot(d.xAxis, d.xAxis)) shouldBe (1.0.plusOrMinus(1e-12))
                dot(d.normal, d.xAxis) shouldBe (0.0.plusOrMinus(1e-12))
            }
        }

        "the sheet's vertical axis points up for all views" {
            for (d in ViewDirection.entries) {
                val y = d.yAxis()
                if (d == ViewDirection.TOP) {
                    y[1] shouldBe (1.0.plusOrMinus(1e-12))
                } else {
                    (y[2] > 0.0) shouldBe true
                }
            }
            for (d in listOf(ViewDirection.FRONT, ViewDirection.LEFT, ViewDirection.RIGHT)) {
                d.yAxis()[2] shouldBe (1.0.plusOrMinus(1e-12))
            }
        }

        "SIDE is the view from the left for first angle and from the right for third angle" {
            DrawingView.SIDE.direction(ProjectionMethod.FIRST_ANGLE) shouldBe ViewDirection.LEFT
            DrawingView.SIDE.direction(ProjectionMethod.THIRD_ANGLE) shouldBe ViewDirection.RIGHT
            DrawingView.FRONT.direction(ProjectionMethod.THIRD_ANGLE) shouldBe ViewDirection.FRONT
            DrawingView.ISOMETRIC.direction(ProjectionMethod.FIRST_ANGLE) shouldBe ViewDirection.ISOMETRIC
        }

        "the isometric normal is the (1,-1,1) diagonal" {
            val n = ViewDirection.ISOMETRIC.normal
            (n[0] > 0 && n[1] < 0 && n[2] > 0) shouldBe true
            n[0] shouldBe (-n[1]).plusOrMinus(1e-12)
            n[0] shouldBe n[2].plusOrMinus(1e-12)
        }

        "views parse case-insensitively" {
            DrawingView.parse(" Front ") shouldBe DrawingView.FRONT
            DrawingView.parse("iso") shouldBe null
        }
    })
