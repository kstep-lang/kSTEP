package dev.kstep.tests

import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.PocketWall
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Faces
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.sqrt

/**
 * Welle G5a (ADR-0111): rotated pocket rectangles on a 40 x 30 x 20 box (top face centroid (20, 15, 20)).
 * The class name carries `Occt`: the CI skip gate covers it.
 */
class OcctPocketRotatedTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val top = Faces.atMax(Direction3.Z)
        val blind = PocketDepth.Blind(5.0)
        val square45 = PocketProfile.Rectangle(10.0, 10.0, rotationDegrees = 45.0)

        fun box() = OcctKernel.makeBox(40.0, 30.0, 20.0)

        "a square turned by 45 degrees: 23500, 11 faces, unchanged bounding box".config(enabled = occt) {
            box().use { b ->
                OcctKernel.pocket(b, top, square45, blind).use { s ->
                    s.volume shouldBe (23500.0 plusOrMinus 1e-6)
                    s.topology.faces shouldBe 11
                    val bb = s.boundingBox!!
                    bb.maxX shouldBe (40.0 plusOrMinus 1e-6)
                    bb.maxZ shouldBe (20.0 plusOrMinus 1e-6)
                }
            }
        }

        "corner and wall names turn with the rectangle".config(enabled = occt) {
            val h = 5.0 * sqrt(2.0)
            box().use { b ->
                val sources = (0..3).map { PocketCorner(it) } + PocketWall(0)
                val corners = sources.filterIsInstance<PocketCorner>()
                OcctKernel.pocketNamed(b, top, square45, blind, corners).use { n ->
                    val expected = listOf(20.0 to 15.0 - h, 20.0 + h to 15.0, 20.0 to 15.0 + h, 20.0 - h to 15.0)
                    expected.forEachIndexed { i, (x, y) ->
                        val index = OcctKernel.generatedEdges(n, listOf(PocketCorner(i)), GeneratedRole.SIDE).single()
                        val e = n.shape.edges[index]
                        e.mid.x shouldBe (x plusOrMinus 1e-6)
                        e.mid.y shouldBe (y plusOrMinus 1e-6)
                        e.mid.z shouldBe (17.5 plusOrMinus 1e-6)
                    }
                }
                OcctKernel.pocketNamed(b, top, square45, blind, listOf(PocketWall(0))).use { n ->
                    for ((role, z) in listOf(GeneratedRole.RIM_ENTRY to 20.0, GeneratedRole.FLOOR to 15.0)) {
                        val index = OcctKernel.generatedEdges(n, listOf(PocketWall(0)), role).single()
                        n.shape.edges[index]
                            .mid.z shouldBe (z plusOrMinus 1e-6)
                        n.shape.edges[index].length shouldBe (10.0 plusOrMinus 1e-6)
                    }
                }
            }
        }

        "inside rules apply to the turned contour".config(enabled = occt) {
            box().use { b ->
                OcctKernel
                    .pocket(b, top, PocketProfile.Rectangle(20.0, 20.0, rotationDegrees = 45.0), blind)
                    .use { it.volume shouldBe (22000.0 plusOrMinus 1e-6) }
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.pocket(b, top, PocketProfile.Rectangle(22.0, 22.0, rotationDegrees = 45.0), blind)
                }.message!! shouldContain "inside"
            }
        }

        "rotation 0 and -0.0 give the same solid with the same edge order".config(enabled = occt) {
            box().use { b ->
                OcctKernel.pocket(b, top, PocketProfile.Rectangle(10.0, 8.0), blind).use { a ->
                    OcctKernel
                        .pocket(b, top, PocketProfile.Rectangle(10.0, 8.0, rotationDegrees = -0.0), blind)
                        .use { z ->
                            z.volume shouldBe a.volume
                            z.topology shouldBe a.topology
                            z.edges.map { it.mid } shouldBe a.edges.map { it.mid }
                        }
                }
            }
        }
    })
