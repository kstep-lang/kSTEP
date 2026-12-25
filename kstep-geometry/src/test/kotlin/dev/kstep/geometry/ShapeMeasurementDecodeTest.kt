package dev.kstep.geometry

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The pure decoder of the native measurement array (ADR-0188), no OCCT needed. */
class ShapeMeasurementDecodeTest :
    StringSpec({
        val box = BoundingBox(0.0, 0.0, 0.0, 1.0, 2.0, 3.0)

        "a wrong array length is rejected" {
            shouldThrow<IllegalStateException> { ShapeMeasurement.decode(DoubleArray(8), box) }
            shouldThrow<IllegalStateException> { ShapeMeasurement.decode(DoubleArray(10), box) }
        }

        "kind 0 yields no centroid even when the values are NaN" {
            val raw = doubleArrayOf(0.0, 0.0, Double.NaN, Double.NaN, Double.NaN, 0.0, 1.0, 0.0, 0.0)
            val m = ShapeMeasurement.decode(raw, null)
            m.centroid shouldBe null
            m.centroidKind shouldBe null
            m.boundingBox shouldBe null
            m.valid shouldBe true
        }

        "kind 1 is a volume centroid" {
            val raw = doubleArrayOf(6000.0, 2200.0, 5.0, 10.0, 15.0, 1.0, 1.0, 1.0, 0.0)
            val m = ShapeMeasurement.decode(raw, box)
            m.centroidKind shouldBe CentroidKind.VOLUME
            m.centroid!!.y shouldBe 10.0
            m.solidCount shouldBe 1
            m.volume shouldBe 6000.0
            m.area shouldBe 2200.0
            m.boundingBox shouldBe box
        }

        "kind 2 is a surface centroid and valid 0 is invalid" {
            val raw = doubleArrayOf(0.0, 4.0, 1.0, 2.0, 3.0, 2.0, 0.0, 0.0, 0.0)
            val m = ShapeMeasurement.decode(raw, box)
            m.centroidKind shouldBe CentroidKind.SURFACE
            m.valid shouldBe false
        }

        "a non-finite centroid with a kind is dropped, never invented" {
            val raw = doubleArrayOf(1.0, 1.0, Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0)
            ShapeMeasurement.decode(raw, box).centroid shouldBe null
        }
    })
