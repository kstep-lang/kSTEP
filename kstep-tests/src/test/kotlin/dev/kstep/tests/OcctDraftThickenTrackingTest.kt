package dev.kstep.tests

import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.TrackedShape
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.ThickenFeature
import dev.kstep.geometry.feature.TrackedEdges
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.or
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.tan

private const val DT_TOL = 1e-3

/**
 * Welle G3 (ADR-0109): edges are followed through draft and thicken. Box 40 x 30 x 20; a +5 degree draft of the four
 * sides about z = 0 moves the top corners inward by 20 tan 5 = 1.749773. The class name carries `Occt`.
 */
class OcctDraftThickenTrackingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val z = Direction3.Z
        val pull = NeutralPlane(Point3(0.0, 0.0, 0.0), z)
        val sides =
            Faces.normal(Direction3.X) or Faces.normal(Direction3.NEG_X) or
                Faces.normal(Direction3.Y) or Faces.normal(Direction3.NEG_Y)
        val sideFaces = SelectFaces(sides, expected = 4)
        val top = SelectFaces(Faces.atMax(z), expected = 1)
        val t = { h: Double -> h * tan(5.0 * PI / 180.0) }

        /** Checks that the four tracked vertical edges run from the corners at z = 0 inward by [inset] at [height]. */
        fun checkSlanted(
            shape: OcctShape,
            indices: List<Int>,
            height: Double,
            inset: Double,
        ) {
            indices.size shouldBe 4
            for (i in indices) {
                val e = shape.edges[i]
                val (foot, head) = listOf(e.start, e.end).sortedBy { it.z }
                foot.z shouldBe (0.0 plusOrMinus DT_TOL)
                head.z shouldBe (height plusOrMinus DT_TOL)
                minOf(abs(foot.x), abs(foot.x - 40.0)) shouldBe (0.0 plusOrMinus DT_TOL)
                minOf(abs(foot.y), abs(foot.y - 30.0)) shouldBe (0.0 plusOrMinus DT_TOL)
                abs(head.x - foot.x) shouldBe (inset plusOrMinus DT_TOL)
                abs(head.y - foot.y) shouldBe (inset plusOrMinus DT_TOL)
                head.x shouldBe ((if (foot.x < 20.0) inset else 40.0 - inset) plusOrMinus DT_TOL)
                head.y shouldBe ((if (foot.y < 15.0) inset else 30.0 - inset) plusOrMinus DT_TOL)
            }
        }

        fun images(
            tracked: TrackedShape,
            source: OcctShape,
        ): List<Int> {
            val vertical = source.edges.filter { abs(it.start.z - it.end.z) > 1.0 }.map { it.index }
            return vertical.map {
                tracked.history.operands[0][it]
                    .resultEdges
                    .single()
            }
        }

        "draftWithHistory maps each vertical edge to its slanted image and returns the solid of draft".config(
            enabled = occt,
        ) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val faces = OcctKernel.selectFaces(b, sides, expected = 4)
                OcctKernel.draftWithHistory(b, faces, 5.0, pull).use { tracked ->
                    checkSlanted(tracked.shape, images(tracked, b), 20.0, 1.749773)
                    OcctKernel.draft(b, faces, 5.0, pull).use { plain ->
                        tracked.shape.volume shouldBe plain.volume
                        tracked.shape.edges.map { it.start to it.end } shouldBe plain.edges.map { it.start to it.end }
                    }
                }
            }
        }

        "thickenWithHistory follows the vertical edges to z = 22 and returns the solid of thicken".config(
            enabled = occt,
        ) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val face = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                OcctKernel.thickenWithHistory(b, face, 2.0).use { tracked ->
                    images(tracked, b).forEach {
                        val e = tracked.shape.edges[it]
                        e.length shouldBe (22.0 plusOrMinus DT_TOL)
                        maxOf(e.start.z, e.end.z) shouldBe (22.0 plusOrMinus DT_TOL)
                    }
                    OcctKernel.thicken(b, face, 2.0).use { plain ->
                        tracked.shape.volume shouldBe plain.volume
                        tracked.shape.edges.map { it.start to it.end } shouldBe plain.edges.map { it.start to it.end }
                    }
                }
            }
        }

        fun trackedFillet(middle: Feature) =
            listOf(
                BoxFeature(40.0, 30.0, 20.0),
                middle,
                SelectedFilletFeature(1, TrackedEdges(0, Edges.parallelTo(z), expected = 4), 1.0),
            )

        "a fillet on edges tracked through a draft gives ten faces".config(enabled = occt) {
            val seq = FeatureSequence(trackedFillet(DraftFeature(0, sideFaces, 5.0, pull)))
            FeatureRebuilder.rebuild(seq).use { it.final.topology.faces shouldBe 10 }
        }

        "a fillet on edges tracked through a thicken: hand-computed volumes".config(enabled = occt) {
            val loss = { l: Double -> 4.0 * (1.0 - PI / 4.0) * l }
            val h = FeatureHistory(FeatureSequence(trackedFillet(ThickenFeature(0, top, 2.0))))
            h.rebuild().use {
                it.final.volume shouldBe (26381.115 plusOrMinus DT_TOL)
                it.final.volume shouldBe (26400.0 - loss(22.0) plusOrMinus DT_TOL)
                it.final.topology.faces shouldBe 10
            }
            h.update(1) { (it as ThickenFeature).copy(distance = 5.0) }
            h.rebuild().use { it.final.volume shouldBe (29978.540 plusOrMinus DT_TOL) }
        }

        "a recess is followed one-to-one: the vertical edges end at z = 18".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val face = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                OcctKernel.recessWithHistory(b, face, 2.0).use { tracked ->
                    images(tracked, b).forEach {
                        val e = tracked.shape.edges[it]
                        e.length shouldBe (18.0 plusOrMinus DT_TOL)
                        maxOf(e.start.z, e.end.z) shouldBe (18.0 plusOrMinus DT_TOL)
                    }
                }
            }
            val seq = FeatureSequence(trackedFillet(RecessFeature(0, top, 2.0)))
            FeatureRebuilder.rebuild(seq).use {
                it.final.volume shouldBe (21600.0 - 4.0 * (1.0 - PI / 4.0) * 18.0 plusOrMinus DT_TOL)
            }
        }

        "the circles of a drafted cylinder are followed".config(enabled = occt) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val side = c.faces.single { it.kind == FaceKind.CYLINDER }.index
                OcctKernel.draftWithHistory(c, listOf(side), 5.0, pull).use { tracked ->
                    val upper = c.edges.single { it.circleCenter != null && it.circleCenter!!.z > 19.0 }.index
                    val image =
                        tracked.history.operands[0][upper]
                            .resultEdges
                            .single()
                    val e = tracked.shape.edges[image]
                    e.radius!! shouldBe (8.250227 plusOrMinus 1e-6)
                    e.circleCenter!!.z shouldBe (20.0 plusOrMinus DT_TOL)
                }
            }
        }

        "a recess generates no edges".config(enabled = occt) {
            val seq =
                listOf(
                    ExtrudeFeature(
                        listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0)),
                        20.0,
                    ),
                    RecessFeature(0, top, 2.0),
                    SelectedFilletFeature(
                        1,
                        GeneratedEdges(1, listOf(ProfileVertex(0)), GeneratedRole.SIDE, expected = 1),
                        0.5,
                    ),
                )
            shouldThrow<IllegalArgumentException> { FeatureRebuilder.rebuild(FeatureSequence(seq)) }
                .message!! shouldContain "ADR-0112"
        }

        val outline =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
        val corners = (0..3).map { ProfileVertex(it) }

        "generated corners of an extrusion are followed through a draft and follow the height".config(enabled = occt) {
            for (height in listOf(20.0, 30.0)) {
                OcctKernel.extrudeProfileNamed(outline, height, corners).use { named ->
                    val source = OcctKernel.generatedEdges(named, corners, expected = 4)
                    val faces = OcctKernel.selectFaces(named.shape, sides, expected = 4)
                    OcctKernel.draftWithHistory(named.shape, faces, 5.0, pull).use { tracked ->
                        checkSlanted(
                            tracked.shape,
                            source.map {
                                tracked.history.operands[0][it]
                                    .resultEdges
                                    .single()
                            },
                            height,
                            t(height),
                        )
                    }
                }
            }
            t(30.0) shouldBe (2.624660 plusOrMinus 1e-6)
        }

        "a generated corner stays addressable through a draft or thicken followed by a shell".config(enabled = occt) {
            for (middle in listOf(DraftFeature(0, sideFaces, 5.0, pull), ThickenFeature(0, top, 2.0))) {
                val base = listOf(ExtrudeFeature(outline, 20.0), middle, ShellFeature(1, top, 1.0))
                val fillet =
                    SelectedFilletFeature(
                        2,
                        GeneratedEdges(0, corners, GeneratedRole.SIDE, expected = 4),
                        0.5,
                    )
                FeatureRebuilder.rebuild(FeatureSequence(base)).use { shelled ->
                    FeatureRebuilder.rebuild(FeatureSequence(base + fillet)).use { r ->
                        r.final.topology.faces shouldBe shelled.final.topology.faces + 4
                    }
                }
            }
        }
    })
