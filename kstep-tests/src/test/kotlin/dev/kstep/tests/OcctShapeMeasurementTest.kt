package dev.kstep.tests

import dev.kstep.geometry.CentroidKind
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

/** ADR-0188: mass properties of real OCCT shapes. */
class OcctShapeMeasurementTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds

        "a box measures volume, area, centroid, validity and one solid".config(enabled = available, timeout = limit) {
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                val m = box.measurement
                m.volume shouldBe (6000.0 plusOrMinus 1e-6)
                m.area shouldBe (2200.0 plusOrMinus 1e-6)
                m.centroidKind shouldBe CentroidKind.VOLUME
                m.centroid!!.x shouldBe (5.0 plusOrMinus 1e-6)
                m.centroid!!.y shouldBe (10.0 plusOrMinus 1e-6)
                m.centroid!!.z shouldBe (15.0 plusOrMinus 1e-6)
                m.valid shouldBe true
                m.solidCount shouldBe 1
                m.boundingBox!!.maxZ shouldBe (30.0 plusOrMinus 1e-6)
            }
        }

        "a cylinder has volume pi r2 h".config(enabled = available, timeout = limit) {
            OcctKernel.makeCylinder(5.0, 10.0).use { cyl ->
                val expected = 250.0 * PI
                cyl.measurement.volume shouldBe (expected plusOrMinus expected * 1e-9)
            }
        }

        "a compound of two separate solids has two solids".config(enabled = available, timeout = limit) {
            val a = OcctKernel.makeBox(1.0, 1.0, 1.0)
            val b = OcctKernel.makeCylinder(1.0, 1.0, x = 100.0)
            OcctKernel.compound(listOf(a, b)).use { c ->
                c.measurement.solidCount shouldBe 2
            }
        }

        "a single face has no volume and a surface centroid".config(enabled = available, timeout = limit) {
            val grid =
                listOf(
                    listOf(Point3(0.0, 0.0, 0.0), Point3(0.0, 2.0, 0.0)),
                    listOf(Point3(2.0, 0.0, 0.0), Point3(2.0, 2.0, 0.0)),
                )
            OcctKernel.makeBsplineSurface(grid, 1, 1).use { face ->
                val m = face.measurement
                m.volume shouldBe (0.0 plusOrMinus 1e-9)
                m.area shouldBe (4.0 plusOrMinus 1e-6)
                m.centroidKind shouldBe CentroidKind.SURFACE
                m.centroid!!.x shouldBe (1.0 plusOrMinus 1e-6)
                m.solidCount shouldBe 0
            }
        }

        "measuring after close fails".config(enabled = available, timeout = limit) {
            val box = OcctKernel.makeBox(1.0, 1.0, 1.0)
            box.close()
            shouldThrow<IllegalStateException> { box.measurement }
        }
    })
