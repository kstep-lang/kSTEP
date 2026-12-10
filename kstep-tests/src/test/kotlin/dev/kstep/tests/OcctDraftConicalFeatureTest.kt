package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.EdgeFate
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.FaceIndices
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.tan
import kotlin.time.Duration.Companion.seconds

/**
 * Welle L7 (ADR-0138): draft of conical faces whose axis is parallel to the pull direction. OCCT sets a drafted cone to
 * the ABSOLUTE angle and keeps its radius on the neutral plane (spike K1), so the volume is a frustum with
 * r(z) = r_n - s z tan(angle), s = +1 for an outer cone, -1 for a bore. The class name carries `Occt`.
 */
class OcctDraftConicalFeatureTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val pull = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)

        fun t(deg: Double) = tan(deg * PI / 180.0)

        fun frustum(
            r1: Double,
            r2: Double,
            h: Double,
        ) = PI * h / 3.0 * (r1 * r1 + r1 * r2 + r2 * r2)

        fun mantle(s: OcctShape) = s.faces.filter { it.kind == FaceKind.OTHER }.map { it.index }

        fun countersink(): OcctShape =
            OcctKernel.makeBox(40.0, 40.0, 20.0).use { box ->
                OcctKernel.makeCone(3.0, 8.0, 22.0, 20.0, 20.0, -1.0).use { cone ->
                    OcctKernel.boolean(BooleanOperation.CUT, box, cone)
                }
            }

        "an outer cone drafts to the absolute angle, both signs, hand-computed frusta (spike K1, K3)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { c ->
                for (angle in listOf(2.0, 5.0, 10.0, 20.0, -5.0, -10.0)) {
                    OcctKernel.draft(c, mantle(c), angle, pull).use {
                        it.volume shouldBe (frustum(10.0, 10.0 - 20.0 * t(angle), 20.0) plusOrMinus 1e-5)
                        it.topology.faces shouldBe 3
                    }
                }
                OcctKernel.draft(c, mantle(c), 5.0, pull).use { it.volume shouldBe (5247.8946 plusOrMinus 1e-3) }
            }
            OcctKernel.makeCone(5.0, 10.0, 20.0).use { c ->
                for (angle in listOf(5.0, -5.0)) {
                    OcctKernel.draft(c, mantle(c), angle, pull).use {
                        it.volume shouldBe (frustum(5.0, 5.0 - 20.0 * t(angle), 20.0) plusOrMinus 1e-5)
                    }
                }
            }
        }

        "the radius on the neutral plane is kept: neutral plane in the middle (spike K2)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { c ->
                val middle = NeutralPlane(Point3(0.0, 0.0, 10.0), Direction3.Z)
                OcctKernel.draft(c, mantle(c), 5.0, middle).use {
                    it.volume shouldBe (frustum(7.5 + 10.0 * t(5.0), 7.5 - 10.0 * t(5.0), 20.0) plusOrMinus 1e-5)
                    it.volume shouldBe (3550.3228 plusOrMinus 1e-3)
                }
            }
        }

        "a conical bore (countersink): a positive angle leaves the hole narrower along the pull (spike K4)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            countersink().use { b ->
                val r0 = 3.0 + 5.0 / 22.0
                for (angle in listOf(5.0, -5.0)) {
                    OcctKernel.draft(b, mantle(b), angle, pull).use {
                        it.volume shouldBe (32000.0 - frustum(r0, r0 + 20.0 * t(angle), 20.0) plusOrMinus 1e-5)
                    }
                }
                OcctKernel.draft(b, mantle(b), 5.0, pull).use { it.volume shouldBe (30926.6527 plusOrMinus 1e-3) }
            }
        }

        "a cone that is drafted flat or past its original angle stays valid (spike K8)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { c ->
                // the original semi-angle is 14.04 degrees; the new one is the absolute angle, so 14 and 20 both work
                for (angle in listOf(14.0, 20.0, -20.0)) {
                    OcctKernel.draft(c, mantle(c), angle, pull).use {
                        it.volume shouldBe (frustum(10.0, 10.0 - 20.0 * t(angle), 20.0) plusOrMinus 1e-5)
                    }
                }
            }
        }

        "a cone and its planar faces are drafted together".config(enabled = occt, timeout = 120.seconds) {
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { c ->
                val side = mantle(c)
                val sideWall = c.faces.filter { it.kind == FaceKind.PLANE }.map { it.index }
                // the end discs lie parallel to the neutral plane: OCCT cannot draft them
                shouldThrow<OcctGeometryException> { OcctKernel.draft(c, side + sideWall, 5.0, pull) }
            }
        }

        "cones with an apex, with a tilted axis, spheres and radius loss are refused before OCCT".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            // OCCT crashes the process on a cone with an apex (spike K10): the refusal must come first
            OcctKernel.makeCone(10.0, 0.0, 20.0).use { apex ->
                for (angle in listOf(3.0, -3.0)) {
                    shouldThrow<IllegalArgumentException> { OcctKernel.draft(apex, mantle(apex), angle, pull) }
                        .message!! shouldContain "radius below 1e-3 or across its apex"
                }
            }
            // r_n = 2, 40 degrees over a height of 10: the drafted radius would be negative (spike K9)
            OcctKernel.makeCone(2.0, 30.0, 10.0).use { wide ->
                shouldThrow<IllegalArgumentException> { OcctKernel.draft(wide, mantle(wide), 40.0, pull) }
                    .message!! shouldContain "radius below"
                OcctKernel.draft(wide, mantle(wide), -40.0, pull).use { it.volume shouldNotBe 0.0 }
            }
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { cone ->
                val tilted = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3(0.0, 0.17364818, 0.98480775))
                val message =
                    shouldThrow<IllegalArgumentException> {
                        OcctKernel.draft(
                            cone,
                            mantle(cone),
                            3.0,
                            tilted,
                        )
                    }.message!!
                message shouldContain "a cone with another axis"
                message shouldContain "ADR-0138"
            }
            OcctKernel.makeSphere(10.0).use { ball ->
                shouldThrow<IllegalArgumentException> { OcctKernel.draft(ball, listOf(0), 3.0, pull) }
                    .message!! shouldContain "a sphere"
            }
        }

        "a conical bore close to a wall is refused by the clearance rule (spike K11)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeBox(14.0, 40.0, 20.0).use { box ->
                OcctKernel.makeCone(3.0, 3.5, 22.0, 7.0, 20.0, -1.0).use { cone ->
                    OcctKernel.boolean(BooleanOperation.CUT, box, cone).use { b ->
                        val message =
                            shouldThrow<IllegalArgumentException> {
                                OcctKernel.draft(
                                    b,
                                    mantle(b),
                                    -40.0,
                                    pull,
                                )
                            }.message!!
                        // the radius would also grow without bound: either rule is a refusal before OCCT
                        (message.contains("too close") || message.contains("radius")) shouldBe true
                    }
                }
            }
        }

        "draftWithHistory on a cone records every edge and every face one-to-one (spike H2)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { c ->
                OcctKernel.draftWithHistory(c, mantle(c), 5.0, pull).use { tracked ->
                    tracked.shape.volume shouldBe (frustum(10.0, 10.0 - 20.0 * t(5.0), 20.0) plusOrMinus 1e-5)
                    tracked.history.operands
                        .single()
                        .forEach { it.resultEdges.size shouldBe 1 }
                    val faces = tracked.history.faceOperands!!.single()
                    faces.size shouldBe c.topology.faces
                    faces.forEach { (it is EdgeFate.Kept || it is EdgeFate.Modified) shouldBe true }
                    faces.flatMap { it.resultEdges }.toSet().size shouldBe faces.size
                }
            }
        }

        "a draft feature with a cone rebuilds after the radius changes".config(enabled = occt, timeout = 120.seconds) {
            val side = OcctKernel.makeCone(10.0, 5.0, 20.0).use { mantle(it).single() }
            val h =
                FeatureHistory(
                    FeatureSequence(
                        listOf(ConeFeature(10.0, 5.0, 20.0), DraftFeature(0, FaceIndices(listOf(side)), 5.0, pull)),
                    ),
                )
            h.rebuild().use { it.final.volume shouldBe (frustum(10.0, 10.0 - 20.0 * t(5.0), 20.0) plusOrMinus 1e-5) }
            h.update(0) { (it as ConeFeature).copy(radius1 = 8.0) }
            h.rebuild().use { it.final.volume shouldBe (frustum(8.0, 8.0 - 20.0 * t(5.0), 20.0) plusOrMinus 1e-5) }
        }
    })
