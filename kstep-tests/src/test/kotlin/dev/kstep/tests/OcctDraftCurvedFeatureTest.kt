package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.feature.CylinderFeature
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
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.tan

/**
 * Welle G5b (ADR-0112): draft of cylindrical faces whose axis is parallel to the pull direction. A cylinder becomes a
 * cone frustum, V = pi h / 3 (r1^2 + r1 r2 + r2^2). The class name carries `Occt`.
 */
class OcctDraftCurvedFeatureTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val t5 = tan(5.0 * PI / 180.0)
        val pull = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)

        fun frustum(
            r1: Double,
            r2: Double,
        ) = PI * 20.0 / 3.0 * (r1 * r1 + r1 * r2 + r2 * r2)

        fun wall(s: OcctShape) = s.faces.filter { it.kind == FaceKind.CYLINDER }.map { it.index }

        fun holed(vararg centres: Double): OcctShape =
            centres.fold(OcctKernel.makeBox(40.0, 30.0, 20.0)) { body, x ->
                body.use {
                    OcctKernel.makeCylinder(4.0, 30.0).use { c ->
                        OcctKernel.translate(c, x, 15.0, -5.0).use { tool ->
                            OcctKernel.boolean(BooleanOperation.CUT, body, tool)
                        }
                    }
                }
            }

        "a cylinder mantle drafts to the cone frustum, both signs and about a middle plane".config(enabled = occt) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                OcctKernel.draft(c, wall(c), 5.0, pull).use {
                    it.volume shouldBe (frustum(10.0, 10.0 - 20.0 * t5) plusOrMinus 1e-5)
                    it.volume shouldBe (5247.8946 plusOrMinus 1e-3)
                    it.topology.faces shouldBe 3
                }
                OcctKernel.draft(c, wall(c), -5.0, pull).use {
                    it.volume shouldBe (frustum(10.0, 10.0 + 20.0 * t5) plusOrMinus 1e-5)
                    it.volume shouldBe (7446.7245 plusOrMinus 1e-3)
                }
                // neutral plane z = 10: radii 10 +/- 10 tan 5, two frusta mirrored (measured 6299.2164)
                val middle = NeutralPlane(Point3(0.0, 0.0, 10.0), Direction3.Z)
                OcctKernel.draft(c, wall(c), 5.0, middle).use {
                    it.volume shouldBe (frustum(10.0 + 10.0 * t5, 10.0 - 10.0 * t5) plusOrMinus 1e-5)
                }
            }
        }

        "a hole wall drafts with the same sign convention: a positive angle removes material".config(enabled = occt) {
            holed(20.0).use { b ->
                OcctKernel.draft(b, wall(b), 5.0, pull).use {
                    it.volume shouldBe (24000.0 - frustum(4.0, 4.0 + 20.0 * t5) plusOrMinus 1e-5)
                    it.volume shouldBe (22490.8001 plusOrMinus 1e-3)
                }
                OcctKernel.draft(b, wall(b), -5.0, pull).use {
                    it.volume shouldBe (24000.0 - frustum(4.0, 4.0 - 20.0 * t5) plusOrMinus 1e-5)
                    it.volume shouldBe (23370.3321 plusOrMinus 1e-3)
                }
            }
        }

        "a box with rounded vertical edges drafts when the whole tangent chain is selected".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { box ->
                val vertical = box.edges.filter { it.direction != null && kotlin.math.abs(it.direction!!.z) > 0.9 }
                OcctKernel.fillet(box, vertical.map { it.index }, 4.0).use { r ->
                    val sides =
                        r.faces
                            .filter { it.kind == FaceKind.CYLINDER || kotlin.math.abs(it.normal!!.z) < 0.5 }
                            .map { it.index }
                    sides.size shouldBe 8
                    val h = 20.0
                    val expected =
                        40.0 * 30.0 * h - 70.0 * t5 * h * h + 4.0 / 3.0 * t5 * t5 * h * h * h -
                            (4.0 - PI) * (16.0 * h - 4.0 * t5 * h * h + t5 * t5 * h * h * h / 3.0)
                    OcctKernel.draft(r, sides, 5.0, pull).use {
                        it.volume shouldBe (expected plusOrMinus 1e-5)
                        it.volume shouldBe (21459.9128 plusOrMinus 1e-3)
                    }
                    // OCCT would draft the whole chain anyway; kSTEP refuses to widen a selection silently.
                    shouldThrow<IllegalArgumentException> { OcctKernel.draft(r, wall(r), 5.0, pull) }
                        .message!! shouldContain "tangential"
                }
            }
        }

        "a draft feature with a cylinder rebuilds after the radius changes".config(enabled = occt) {
            val side =
                OcctKernel.makeCylinder(10.0, 20.0).use { wall(it).single() }
            val h =
                FeatureHistory(
                    FeatureSequence(
                        listOf(CylinderFeature(10.0, 20.0), DraftFeature(0, FaceIndices(listOf(side)), 5.0, pull)),
                    ),
                )
            h.rebuild().use { it.final.volume shouldBe (frustum(10.0, 10.0 - 20.0 * t5) plusOrMinus 1e-5) }
            h.update(0) { (it as CylinderFeature).copy(radius = 8.0) }
            h.rebuild().use { it.final.volume shouldBe (frustum(8.0, 8.0 - 20.0 * t5) plusOrMinus 1e-5) }
        }

        "tilted cylinders, spheres and other surfaces are refused (cones: see OcctDraftConicalFeatureTest, ADR-0138)"
            .config(
                enabled = occt,
            ) {
                OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                    val tilted = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3(0.0, 0.17364818, 0.98480775))
                    shouldThrow<IllegalArgumentException> { OcctKernel.draft(c, wall(c), 5.0, tilted) }
                        .message!! shouldContain "parallel"
                    for (angle in listOf(30.0, -30.0, 44.0)) {
                        shouldThrow<IllegalArgumentException> { OcctKernel.draft(c, wall(c), angle, pull) }
                            .message!! shouldContain "radius"
                    }
                }
                OcctKernel.makeSphere(10.0).use { ball ->
                    val message =
                        shouldThrow<IllegalArgumentException> {
                            OcctKernel.draft(
                                ball,
                                listOf(0),
                                5.0,
                                pull,
                            )
                        }.message!!
                    message shouldContain "ADR-0138"
                    message shouldContain "a sphere"
                    message shouldContain "parallel to the pull direction"
                }
            }

        "a hole that would grow through a wall or into its neighbour is refused".config(enabled = occt) {
            // OCCT returns a broken solid for both and none of its checkers notices (spikes dc4w, dc4two).
            holed(35.5).use { near ->
                shouldThrow<IllegalArgumentException> { OcctKernel.draft(near, wall(near), -5.0, pull) }
                    .message!! shouldContain "too close"
            }
            holed(15.0, 23.5).use { two ->
                shouldThrow<IllegalArgumentException> { OcctKernel.draft(two, wall(two), -5.0, pull) }
                    .message!! shouldContain "too close"
            }
        }
    })
