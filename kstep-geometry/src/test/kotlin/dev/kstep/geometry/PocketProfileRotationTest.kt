package dev.kstep.geometry

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.sqrt

/** Welle G5a (ADR-0111): the corners of a rotated pocket rectangle, without OCCT. */
class PocketProfileRotationTest :
    StringSpec({
        fun bits(a: DoubleArray) = a.map { it.toBits() }

        fun corners(
            deg: Double,
            u: Double = 0.1,
            v: Double = 0.7,
        ) = pocketRectangleCorners(PocketProfile.Rectangle(10.3, 4.2, u, v, deg))

        "0 and -0.0 degrees are bit for bit the unrotated formula" {
            val x0 = 0.1 - 10.3 / 2.0
            val x1 = 0.1 + 10.3 / 2.0
            val y0 = 0.7 - 4.2 / 2.0
            val y1 = 0.7 + 4.2 / 2.0
            val expected = bits(doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))
            bits(corners(0.0)) shouldBe expected
            bits(corners(-0.0)) shouldBe expected
            PocketProfile.Rectangle(10.0, 10.0) shouldBe PocketProfile.Rectangle(10.0, 10.0, 0.0, 0.0, 0.0)
        }

        "90 degrees is exact and turns counter-clockwise from U to V" {
            val c = pocketRectangleCorners(PocketProfile.Rectangle(10.0, 4.0, 0.0, 0.0, 90.0))
            c.toList() shouldBe listOf(2.0, -5.0, 2.0, 5.0, -2.0, 5.0, -2.0, -5.0)
            val negative = pocketRectangleCorners(PocketProfile.Rectangle(10.0, 4.0, 0.0, 0.0, -270.0))
            negative.toList() shouldBe c.toList()
            val full = pocketRectangleCorners(PocketProfile.Rectangle(10.0, 4.0, 0.0, 0.0, 360.0))
            full.toList() shouldBe listOf(-5.0, -2.0, 5.0, -2.0, 5.0, 2.0, -5.0, 2.0)
        }

        "45 degrees: corner 0 of a square is straight below the centre, then counter-clockwise" {
            val h = 5.0 * sqrt(2.0)
            val c = pocketRectangleCorners(PocketProfile.Rectangle(10.0, 10.0, 1.0, 2.0, 45.0))
            val expected = listOf(1.0, 2.0 - h, 1.0 + h, 2.0, 1.0, 2.0 + h, 1.0 - h, 2.0)
            c.forEachIndexed { i, value -> value shouldBe (expected[i] plusOrMinus 1e-12) }
        }
    })
