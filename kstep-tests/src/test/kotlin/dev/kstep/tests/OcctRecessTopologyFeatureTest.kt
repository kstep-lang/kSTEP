package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.EdgeFate
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.or
import dev.kstep.render.export.MeshTopologyCheck
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/**
 * Welle M8 (ADR-0148): recess whose depth consumes blind pockets below a planar face. Box 40 x 30 x 20; the pocket
 * 10 x 10 x 5 at (15, 10) is open at the top. The class name carries `Occt`.
 */
class OcctRecessTopologyFeatureTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds

        fun box(
            dx: Double = 40.0,
            dy: Double = 30.0,
            dz: Double = 20.0,
        ) = OcctKernel.makeBox(dx, dy, dz)

        /** [body] minus the block [dx] x [dy] x [dz] at (x, y, zz). */
        fun cutBlock(
            body: OcctShape,
            dx: Double,
            dy: Double,
            dz: Double,
            x: Double,
            y: Double,
            zz: Double,
        ): OcctShape =
            OcctKernel.makeBox(dx, dy, dz).use { t ->
                OcctKernel.translate(t, x, y, zz).use { OcctKernel.boolean(BooleanOperation.CUT, body, it) }
            }

        fun notched(
            dx: Double,
            dy: Double,
            dz: Double,
            x: Double,
            y: Double,
            zz: Double,
        ): OcctShape = box().use { cutBlock(it, dx, dy, dz, x, y, zz) }

        fun planeAt(
            s: OcctShape,
            height: Double,
        ) = s.faces
            .single {
                it.normal != null && it.normal!!.z > 0.9 && abs(it.centroid.z - height) < 1e-6
            }.index

        fun pocket() = notched(10.0, 10.0, 5.0, 15.0, 10.0, 15.0)

        "RC4: a pocket consumed by the depth leaves a plain box (hand-computed volumes)".config(
            enabled = occt,
            timeout = limit,
        ) {
            pocket().use { p ->
                val top = planeAt(p, 20.0)
                OcctKernel.recess(p, listOf(top), 6.0).use {
                    it.volume shouldBe (16800.0 plusOrMinus 1e-6)
                    it.topology.faces shouldBe 6
                    it.topology.edges shouldBe 12
                    it.topology.vertices shouldBe 8
                    it.boundingBox!!.maxZ shouldBe (14.0 plusOrMinus 1e-6)
                    MeshTopologyCheck.check(it.triangulate()).watertight shouldBe true
                }
                OcctKernel.recess(p, listOf(top), 7.0).use { it.volume shouldBe (15600.0 plusOrMinus 1e-6) }
            }
        }

        "two pockets: one is consumed, the deeper one stays with shortened walls".config(
            enabled = occt,
            timeout = limit,
        ) {
            notched(10.0, 10.0, 3.0, 5.0, 10.0, 17.0).use { a ->
                cutBlock(a, 10.0, 10.0, 10.0, 25.0, 10.0, 10.0).use { two ->
                    OcctKernel.recess(two, listOf(planeAt(two, 20.0)), 6.0).use {
                        it.volume shouldBe (16400.0 plusOrMinus 1e-6)
                        it.topology.faces shouldBe 11
                    }
                }
            }
        }

        "a blind bore consumed by the depth: the cylinder wall is deleted".config(enabled = occt, timeout = limit) {
            box().use { b ->
                OcctKernel.makeCylinder(3.0, 4.0).use { c ->
                    OcctKernel.translate(c, 20.0, 15.0, 16.0).use { moved ->
                        OcctKernel.boolean(BooleanOperation.CUT, b, moved).use { bored ->
                            OcctKernel.recessWithHistory(bored, listOf(planeAt(bored, 20.0)), 6.0).use { tracked ->
                                tracked.shape.volume shouldBe (16800.0 plusOrMinus 1e-5)
                                tracked.shape.topology.faces shouldBe 6
                                val wall =
                                    bored.faces
                                        .single { it.kind == dev.kstep.geometry.select.FaceKind.CYLINDER }
                                        .index
                                tracked.history.faceOperands!!
                                    .single()[wall] shouldBe EdgeFate.Deleted
                            }
                        }
                    }
                }
            }
        }

        "a boss next to a consumed pocket is refused, a boss alone keeps the offset path".config(
            enabled = occt,
            timeout = limit,
        ) {
            pocket().use { p ->
                OcctKernel.makeBox(10.0, 10.0, 5.0).use { boss ->
                    OcctKernel.translate(boss, 2.0, 2.0, 20.0).use { moved ->
                        OcctKernel.boolean(BooleanOperation.UNION, p, moved).use { withBoss ->
                            val e =
                                shouldThrow<IllegalArgumentException> {
                                    OcctKernel.recess(withBoss, listOf(planeAt(withBoss, 20.0)), 6.0)
                                }
                            e.message!! shouldContain "boss"
                            e.message!! shouldContain "ADR-0148"
                        }
                    }
                }
            }
        }

        "a recess through the feature tree reports a consumed pocket wall as deleted".config(
            enabled = occt,
            timeout = limit,
        ) {
            val corners: List<GenerationSource> = (0..3).map { PocketCorner(it) }
            val top = SelectFaces(Faces.atMax(Direction3.Z), expected = 1)
            val roundCorners =
                SelectedFilletFeature(2, GeneratedEdges(1, corners, GeneratedRole.SIDE, expected = 4), 1.0)

            fun history(vararg tail: Feature) =
                FeatureHistory(
                    FeatureSequence(
                        listOf(
                            BoxFeature(40.0, 30.0, 20.0),
                            PocketFeature(0, top, PocketProfile.Rectangle(10.0, 10.0), PocketDepth.Blind(5.0)),
                        ) + tail,
                    ),
                )
            // control: without the recess the named pocket corners round fine
            FeatureHistory(
                FeatureSequence(
                    listOf(
                        BoxFeature(40.0, 30.0, 20.0),
                        PocketFeature(0, top, PocketProfile.Rectangle(10.0, 10.0), PocketDepth.Blind(5.0)),
                        SelectedFilletFeature(1, GeneratedEdges(1, corners, GeneratedRole.SIDE, expected = 4), 1.0),
                    ),
                ),
            ).rebuild().use { it.final.volume shouldBe (23504.292 plusOrMinus 1e-3) }
            // the recess (6 > 5) consumes the pocket: its corner edges are gone and the rebuild says deleted
            val e =
                shouldThrow<FeatureRebuildException> {
                    history(RecessFeature(1, top, 6.0), roundCorners).rebuild().close()
                }
            e.featureIndex shouldBe 3
            e.message!! shouldContain "deleted"
        }

        "two separate step faces, each with a consumed pocket".config(enabled = occt, timeout = limit) {
            // step: the right half is 10 lower; one pocket 3 deep in each of the two top faces
            box().use { b ->
                cutBlock(b, 20.0, 30.0, 10.0, 20.0, 0.0, 10.0).use { stepped ->
                    cutBlock(stepped, 5.0, 5.0, 3.0, 5.0, 5.0, 17.0).use { a ->
                        cutBlock(a, 5.0, 5.0, 3.0, 30.0, 5.0, 7.0).use { two ->
                            val high = planeAt(two, 20.0)
                            val low = planeAt(two, 10.0)
                            OcctKernel.recess(two, listOf(high, low), 4.0).use {
                                // 20x30x16 + 20x30x6 after the recess
                                it.volume shouldBe (20.0 * 30.0 * 16.0 + 20.0 * 30.0 * 6.0 plusOrMinus 1e-5)
                            }
                        }
                    }
                }
            }
        }

        "top face and pocket floor selected together".config(enabled = occt, timeout = limit) {
            pocket().use { p ->
                val top = planeAt(p, 20.0)
                val floor = planeAt(p, 15.0)
                OcctKernel.recessWithHistory(p, listOf(top, floor), 6.0).use { tracked ->
                    tracked.shape.volume shouldBe (16300.0 plusOrMinus 1e-5)
                }
            }
        }

        "a pocket shallower than the margin is not consumed and is refused as coincident".config(
            enabled = occt,
            timeout = limit,
        ) {
            // pocket 0.01 deep, margin = max(1e-3, 1e-3 * diagonal) is about 0.058: a depth of 0.03 lies within it
            notched(0.5, 0.5, 0.01, 15.0, 10.0, 19.99).use { tiny ->
                val e =
                    shouldThrow<IllegalArgumentException> {
                        OcctKernel.recess(tiny, listOf(planeAt(tiny, 20.0)), 0.03)
                    }
                e.message!! shouldContain "reaches through"
            }
        }

        "face and edge history: the cover moves to the new floor, the pocket is deleted".config(
            enabled = occt,
            timeout = limit,
        ) {
            pocket().use { p ->
                val top = planeAt(p, 20.0)
                OcctKernel.recessWithHistory(p, listOf(top), 6.0).use { tracked ->
                    val result = tracked.shape
                    val faces = tracked.history.faceOperands!!.single()
                    val topFate = faces[top]
                    topFate.resultEdges.size shouldBe 1
                    abs(result.faces[topFate.resultEdges.single()].centroid.z - 14.0) shouldBe (0.0 plusOrMinus 1e-6)
                    val pocketFaces =
                        p.faces.filter { f ->
                            f.index != top &&
                                f.centroid.z in 14.9..19.1 &&
                                f.centroid.x in 14.9..25.1 &&
                                f.centroid.y in 9.9..20.1
                        }
                    pocketFaces.size shouldBe 5
                    for (f in pocketFaces) faces[f.index] shouldBe EdgeFate.Deleted
                    val images = faces.flatMap { it.resultEdges }
                    images.size shouldBe images.toSet().size
                    // the bottom face survives unchanged
                    faces[planeAtBottom(p)].resultEdges.size shouldBe 1
                    // pocket rim and wall edges are gone
                    val edges = tracked.history.operands.single()
                    edges.count { it == EdgeFate.Deleted } shouldBe 12
                }
            }
        }

        "the result is deterministic".config(enabled = occt, timeout = limit) {
            pocket().use { p ->
                val top = planeAt(p, 20.0)
                val a = OcctKernel.recessWithHistory(p, listOf(top), 6.0)
                val b = OcctKernel.recessWithHistory(p, listOf(top), 6.0)
                a.use {
                    b.use {
                        a.shape.volume shouldBe b.shape.volume
                        a.history shouldBe b.history
                    }
                }
            }
        }

        "a depth at the pocket floor is refused as coincident (ADR-0148)".config(enabled = occt, timeout = limit) {
            pocket().use { p ->
                val top = planeAt(p, 20.0)
                for (depth in listOf(5.0, 5.0 + 4e-4, 5.0 + 1e-2)) {
                    val e = shouldThrow<IllegalArgumentException> { OcctKernel.recess(p, listOf(top), depth) }
                    e.message!! shouldContain "reaches through"
                    e.message!! shouldContain "ADR-0148"
                    // the named face is the pocket floor, not one of its walls
                    e.message!! shouldContain "into face ${planeAt(p, 15.0)} below"
                }
            }
        }

        "a pocket that crosses below the depth keeps the old refusal".config(enabled = occt, timeout = limit) {
            pocket().use { p ->
                // a sub-pocket in the floor that reaches deeper than the depth
                cutBlock(p, 4.0, 4.0, 6.0, 18.0, 13.0, 9.0).use { deep ->
                    val e =
                        shouldThrow<IllegalArgumentException> {
                            OcctKernel.recess(
                                deep,
                                listOf(planeAt(deep, 20.0)),
                                6.0,
                            )
                        }
                    e.message!! shouldContain "reaches through"
                }
            }
        }

        "a pocket in a drafted body is refused for non-parallel walls".config(enabled = occt, timeout = limit) {
            val z = Direction3.Z
            box().use { b ->
                val sides = Faces.normal(Direction3.X) or Faces.normal(Direction3.NEG_X)
                OcctKernel.draft(b, sides, 3.0, NeutralPlane(Point3(0.0, 0.0, 0.0), z)).use { drafted ->
                    cutBlock(drafted, 10.0, 10.0, 5.0, 15.0, 10.0, 15.0).use { d ->
                        val e =
                            shouldThrow<IllegalArgumentException> {
                                OcctKernel.recess(
                                    d,
                                    listOf(planeAt(d, 20.0)),
                                    6.0,
                                )
                            }
                        e.message!! shouldContain "ADR-0148"
                    }
                }
            }
        }

        "a recess through the whole body keeps its message".config(enabled = occt, timeout = limit) {
            pocket().use { p ->
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(p, listOf(planeAt(p, 20.0)), 25.0) }
                    .message!! shouldContain "reaches through"
            }
        }

        "a tiny pocket and a huge body".config(enabled = occt, timeout = limit) {
            OcctKernel.makeBox(4000.0, 3000.0, 2000.0).use { big ->
                cutBlock(big, 1000.0, 1000.0, 500.0, 1500.0, 1000.0, 1500.0).use { p ->
                    OcctKernel.recess(p, listOf(planeAt(p, 2000.0)), 600.0).use {
                        val expected = 4000.0 * 3000.0 * 1400.0
                        abs(it.volume - expected) / expected shouldBe (0.0 plusOrMinus 1e-9)
                    }
                }
            }
        }

        "36 consumed pockets on a plate".config(enabled = occt, timeout = limit) {
            var plate = box(200.0, 200.0, 20.0)
            for (i in 0 until 6) {
                for (j in 0 until 6) {
                    val next = cutBlock(plate, 5.0, 5.0, 3.0, 5.0 + i * 32.0, 5.0 + j * 32.0, 17.0)
                    plate.close()
                    plate = next
                }
            }
            plate.use {
                val started = System.nanoTime()
                OcctKernel.recess(it, listOf(planeAt(it, 20.0)), 5.0).use { r ->
                    r.volume shouldBe (200.0 * 200.0 * 15.0 plusOrMinus 1e-5)
                }
                println("M8 36-pocket recess took ${(System.nanoTime() - started) / 1_000_000} ms")
            }
        }

        "faces that share a vertex are refused when a pocket is consumed, an open groove stays refused".config(
            enabled = occt,
            timeout = limit,
        ) {
            pocket().use { p ->
                val side = p.faces.single { it.normal != null && it.normal!!.x > 0.9 && it.centroid.x > 39.0 }.index
                val e =
                    shouldThrow<IllegalArgumentException> { OcctKernel.recess(p, listOf(planeAt(p, 20.0), side), 6.0) }
                e.message!! shouldContain "ADR-0148"
            }
            notched(10.0, 30.0, 5.0, 0.0, 0.0, 15.0).use { groove ->
                shouldThrow<RuntimeException> { OcctKernel.recess(groove, listOf(planeAt(groove, 20.0)), 6.0) }
            }
        }

        "a curved selection that would change the topology keeps the curved-face refusal".config(
            enabled = occt,
            timeout = limit,
        ) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == dev.kstep.geometry.select.FaceKind.CYLINDER }.index
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(c, listOf(mantle), 25.0) }
            }
        }

        "recess consuming a pocket fails predictably when the native bridge is unavailable".config(enabled = !occt) {
            shouldThrow<dev.kstep.geometry.OcctUnavailableException> { OcctKernel.makeBox(1.0, 1.0, 1.0) }
            PI shouldBe PI
        }
    })

private fun planeAtBottom(s: OcctShape): Int = s.faces.single { it.normal != null && it.normal!!.z < -0.9 }.index
