package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.LoftSection
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.FaceSelectionException
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.or
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Welle G5b (ADR-0112): recess, the inward counterpart of thicken. Box 40 x 30 x 20. The class name carries `Occt`. */
class OcctRecessFeatureTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val z = Direction3.Z
        val top = Faces.atMax(z)

        fun box() = OcctKernel.makeBox(40.0, 30.0, 20.0)

        /** The box minus the block [dx] x [dy] x [dz] at (x, y, zz). */
        fun notched(
            dx: Double,
            dy: Double,
            dz: Double,
            x: Double,
            y: Double,
            zz: Double,
        ): OcctShape =
            box().use { b ->
                OcctKernel.makeBox(dx, dy, dz).use { t ->
                    OcctKernel.translate(t, x, y, zz).use { OcctKernel.boolean(BooleanOperation.CUT, b, it) }
                }
            }

        fun planeAt(
            s: OcctShape,
            height: Double,
        ) = s.faces
            .single {
                it.normal != null && it.normal!!.z > 0.9 && kotlin.math.abs(it.centroid.z - height) < 1e-6
            }.index

        "the top, two faces and all six faces move inward: hand-computed volumes".config(enabled = occt) {
            box().use { b ->
                OcctKernel.recess(b, top, 2.0, expected = 1).use {
                    it.volume shouldBe (21600.0 plusOrMinus 1e-6)
                    it.topology.faces shouldBe 6
                    it.boundingBox!!.maxZ shouldBe (18.0 plusOrMinus 1e-6)
                }
                val px = OcctKernel.selectFaces(b, Faces.atMax(Direction3.X), expected = 1)
                val up = OcctKernel.selectFaces(b, top, expected = 1)
                val both =
                    b.faces
                        .map { it.index }
                        .filter { it in px || it in up }
                OcctKernel.recess(b, both, 2.0).use { it.volume shouldBe (20520.0 plusOrMinus 1e-6) }
                OcctKernel.recess(b, b.faces.map { it.index }, 1.0).use {
                    it.volume shouldBe (19152.0 plusOrMinus 1e-6)
                    val bb = it.boundingBox!!
                    listOf(bb.minX, bb.minY, bb.minZ).forEach { v -> v shouldBe (1.0 plusOrMinus 1e-6) }
                    bb.maxX shouldBe (39.0 plusOrMinus 1e-6)
                    bb.maxY shouldBe (29.0 plusOrMinus 1e-6)
                    bb.maxZ shouldBe (19.0 plusOrMinus 1e-6)
                }
            }
        }

        "cylinder cap, pocketed box, stepped body and drafted box".config(enabled = occt) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                OcctKernel.recess(c, top, 2.0).use { it.volume shouldBe (PI * 100.0 * 18.0 plusOrMinus 1e-5) }
            }
            notched(10.0, 10.0, 5.0, 15.0, 10.0, 15.0).use { pocket ->
                OcctKernel.recess(pocket, listOf(planeAt(pocket, 20.0)), 2.0).use {
                    it.volume shouldBe (21300.0 plusOrMinus 1e-6)
                }
            }
            notched(20.0, 30.0, 15.0, 20.0, 0.0, 5.0).use { stepped ->
                OcctKernel.recess(stepped, listOf(planeAt(stepped, 5.0)), 3.0).use {
                    it.volume shouldBe (13200.0 plusOrMinus 1e-6)
                }
                OcctKernel.recess(stepped, listOf(planeAt(stepped, 20.0)), 10.0).use {
                    it.volume shouldBe (9000.0 plusOrMinus 1e-6)
                }
                // Below the neighbouring step OCCT returns a valid but wrong body (spike rc6:17): refused up front.
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.recess(stepped, listOf(planeAt(stepped, 20.0)), 17.0)
                }.message!! shouldContain "reaches through"
            }
            val t = tan(5.0 * PI / 180.0)
            val sides =
                Faces.normal(Direction3.X) or Faces.normal(Direction3.NEG_X) or
                    Faces.normal(Direction3.Y) or Faces.normal(Direction3.NEG_Y)
            box().use { b ->
                OcctKernel.draft(b, sides, 5.0, NeutralPlane(Point3(0.0, 0.0, 0.0), z)).use { drafted ->
                    val area = { h: Double -> (40.0 - 2 * h * t) * (30.0 - 2 * h * t) }
                    OcctKernel.recess(drafted, top, 2.0).use {
                        it.volume shouldBe (3.0 * (area(0.0) + 4 * area(9.0) + area(18.0)) plusOrMinus 1e-5)
                        it.volume shouldBe (19675.2767 plusOrMinus 1e-3)
                    }
                }
            }
        }

        "a recess feature with a selector rebuilds after the box changes".config(enabled = occt) {
            val feature = RecessFeature(0, SelectFaces(top, expected = 1), 2.0)
            val h = FeatureHistory(FeatureSequence(listOf(BoxFeature(40.0, 30.0, 20.0), feature)))
            h.rebuild().use { it.final.volume shouldBe (21600.0 plusOrMinus 1e-6) }
            h.update(0) { (it as BoxFeature).copy(dz = 30.0) }
            h.rebuild().use { it.final.volume shouldBe (33600.0 plusOrMinus 1e-6) }
        }

        "a depth through the body or into a feature below the face is refused".config(enabled = occt) {
            box().use { b ->
                for (depth in listOf(19.9999999, 20.0, 25.0)) {
                    shouldThrow<IllegalArgumentException> { OcctKernel.recess(b, top, depth) }
                        .message!! shouldContain "reaches through"
                }
                // two opposite faces meet in the middle: the native reach rule or the result checks refuse it
                shouldThrow<RuntimeException> { OcctKernel.recess(b, b.faces.map { it.index }, 15.0) }
            }
            notched(10.0, 10.0, 5.0, 15.0, 10.0, 15.0).use { pocket ->
                // 6.0 consumes the pocket completely and is done since Welle M8 (ADR-0148, OcctRecessTopologyFeatureTest)
                for (depth in listOf(5.0)) {
                    shouldThrow<IllegalArgumentException> {
                        OcctKernel.recess(pocket, listOf(planeAt(pocket, 20.0)), depth)
                    }.message!! shouldContain "reaches through"
                }
            }
            // an internal feature under the face that does not touch it
            notched(10.0, 10.0, 17.0, 15.0, 10.0, 0.0).use { below ->
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.recess(below, listOf(planeAt(below, 20.0)), 5.0)
                }.message!! shouldContain "reaches through"
            }
        }

        "free-form faces, ambiguous selections and too many faces are refused".config(enabled = occt) {
            // ADR-0140: a cylinder mantle is recessed now (see OcctRecessCurvedFeatureTest); a free-form face is still refused
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == FaceKind.CYLINDER }.index
                OcctKernel.recess(c, listOf(mantle), 2.0).use { it.volume shouldBe (PI * 64.0 * 20.0 plusOrMinus 1e-6) }
            }
            val section = {
                r: Double,
                zz: Double,
                ->
                LoftSection(ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(0.0, 0.0), r))), zz)
            }
            val square =
                ProfileLoop(
                    listOf(
                        ProfilePoint(-6.0, -6.0),
                        ProfilePoint(6.0, -6.0),
                        ProfilePoint(6.0, 6.0),
                        ProfilePoint(-6.0, 6.0),
                    ).let { p -> p.indices.map { ProfileSegment.Line(p[it], p[(it + 1) % p.size]) } },
                )
            OcctKernel.loft(listOf(LoftSection(square, 0.0), section(4.0, 20.0))).use { lofted ->
                val freeForm = lofted.faces.first { it.kind == FaceKind.OTHER }.index
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(lofted, listOf(freeForm), 0.5) }
                    .message!! shouldContain "ADR-0140"
            }
            box().use { b ->
                shouldThrow<FaceSelectionException> {
                    OcctKernel.recess(b, Faces.normal(z) or Faces.normal(Direction3.X), 1.0, expected = 1)
                }
            }
            val n = OcctKernel.MAX_RECESS_INPUT_FACES - 1
            val ring =
                (0 until n).map { ProfilePoint(100 * cos(2 * PI * it / n), 100 * sin(2 * PI * it / n)) }
            OcctKernel.extrudeProfile(ring, 20.0).use { prism ->
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(prism, top, 2.0) }
                    .message!! shouldContain "more than the limit"
            }
        }
    })
