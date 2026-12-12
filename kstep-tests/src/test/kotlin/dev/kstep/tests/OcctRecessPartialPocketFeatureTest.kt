package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.EdgeFate
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FaceIndices
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Faces
import dev.kstep.render.export.MeshTopologyCheck
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

/**
 * Welle M10 (ADR-0150): recess whose depth cuts a sub-pocket in a pocket floor only partly (the sub-pocket reaches
 * deeper than the depth). Box 40 x 30 x 20 with the pocket 10 x 10 x 5 at (15, 10); the class name carries `Occt`.
 */
class OcctRecessPartialPocketFeatureTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds

        fun box(
            dx: Double = 40.0,
            dy: Double = 30.0,
            dz: Double = 20.0,
        ) = OcctKernel.makeBox(dx, dy, dz)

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

        fun planeAt(
            s: OcctShape,
            height: Double,
        ) = s.faces
            .single {
                it.normal != null && it.normal!!.z > 0.9 && abs(it.centroid.z - height) < 1e-6
            }.index

        fun pocket() = box().use { cutBlock(it, 10.0, 10.0, 5.0, 15.0, 10.0, 15.0) }

        /** The pocket with a sub-pocket [dx] x [dy] from [zFloor] up to the pocket floor at (x, y). */
        fun stepped(
            zFloor: Double = 9.0,
            dx: Double = 4.0,
            dy: Double = 4.0,
            x: Double = 18.0,
            y: Double = 13.0,
        ) = pocket().use { cutBlock(it, dx, dy, 15.0 - zFloor, x, y, zFloor) }

        "C1: a stepped pocket is cut down to the depth, hand-computed volumes".config(enabled = occt, timeout = limit) {
            stepped().use { s ->
                val top = planeAt(s, 20.0)
                OcctKernel.recess(s, listOf(top), 6.0).use {
                    it.volume shouldBe (16720.0 plusOrMinus 1e-6)
                    it.topology.faces shouldBe 11
                    it.topology.edges shouldBe 24
                    it.topology.vertices shouldBe 16
                    it.boundingBox!!.maxZ shouldBe (14.0 plusOrMinus 1e-6)
                    MeshTopologyCheck.check(it.triangulate()).watertight shouldBe true
                }
                OcctKernel.recess(s, listOf(top), 7.0).use { it.volume shouldBe (15536.0 plusOrMinus 1e-6) }
            }
        }

        "C2: a blind bore in the pocket floor, the cylinder wall is shortened and survives".config(
            enabled = occt,
            timeout = limit,
        ) {
            pocket().use { p ->
                OcctKernel.makeCylinder(1.5, 6.0).use { c ->
                    OcctKernel.translate(c, 20.0, 15.0, 9.0).use { moved ->
                        OcctKernel.boolean(BooleanOperation.CUT, p, moved).use { bored ->
                            val wall = bored.faces.single { it.kind == FaceKind.CYLINDER }.index
                            OcctKernel.recessWithHistory(bored, listOf(planeAt(bored, 20.0)), 6.0).use { tracked ->
                                tracked.shape.volume shouldBe (16800.0 - PI * 1.5 * 1.5 * 5.0 plusOrMinus 1e-5)
                                tracked.shape.faces.count { it.kind == FaceKind.CYLINDER } shouldBe 1
                                tracked.history.faceOperands!!
                                    .single()[wall]
                                    .resultEdges.size shouldBe 1
                            }
                        }
                    }
                }
            }
        }

        "C3: two sub-pockets in one pocket floor".config(enabled = occt, timeout = limit) {
            stepped(9.0, 3.0, 3.0, 16.0, 11.0).use { one ->
                cutBlock(one, 3.0, 3.0, 6.0, 21.0, 16.0, 9.0).use { two ->
                    OcctKernel.recess(two, listOf(planeAt(two, 20.0)), 6.0).use {
                        it.volume shouldBe (16800.0 - 2 * 9.0 * 5.0 plusOrMinus 1e-6)
                        it.topology.faces shouldBe 16
                    }
                }
            }
        }

        "a partly consumed pocket next to a fully consumed one".config(enabled = occt, timeout = limit) {
            stepped().use { s ->
                cutBlock(s, 5.0, 5.0, 3.0, 30.0, 5.0, 17.0).use { two ->
                    OcctKernel.recess(two, listOf(planeAt(two, 20.0)), 6.0).use {
                        it.volume shouldBe (16720.0 plusOrMinus 1e-6)
                    }
                }
            }
        }

        "two separate step faces, each with a partly consumed pocket".config(enabled = occt, timeout = limit) {
            box().use { b ->
                cutBlock(b, 20.0, 30.0, 10.0, 20.0, 0.0, 10.0).use { stepped ->
                    cutBlock(stepped, 6.0, 6.0, 3.0, 5.0, 5.0, 17.0).use { a ->
                        cutBlock(a, 2.0, 2.0, 6.0, 6.0, 6.0, 11.0).use { b2 ->
                            cutBlock(b2, 6.0, 6.0, 3.0, 30.0, 5.0, 7.0).use { c ->
                                cutBlock(c, 2.0, 2.0, 4.0, 31.0, 6.0, 3.0).use { two ->
                                    val high = planeAt(two, 20.0)
                                    val low = planeAt(two, 10.0)
                                    OcctKernel.recess(two, listOf(high, low), 4.0).use {
                                        // 20x30x16 + 20x30x6 minus the sub-pockets 2x2x5 and 2x2x3
                                        it.volume shouldBe (13200.0 - 20.0 - 12.0 plusOrMinus 1e-5)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        "history: the sub-pocket walls are shortened, the floor moves, the upper pocket is deleted".config(
            enabled = occt,
            timeout = limit,
        ) {
            stepped().use { s ->
                val top = planeAt(s, 20.0)
                OcctKernel.recessWithHistory(s, listOf(top), 6.0).use { tracked ->
                    val result = tracked.shape
                    val faces = tracked.history.faceOperands!!.single()
                    faces[top].resultEdges.size shouldBe 1
                    abs(result.faces[faces[top].resultEdges.single()].centroid.z - 14.0) shouldBe (0.0 plusOrMinus 1e-6)

                    fun inSub(f: dev.kstep.geometry.select.FaceInfo) =
                        f.centroid.x in 17.9..22.1 && f.centroid.y in 12.9..17.1
                    val subWalls =
                        s.faces.filter { f ->
                            inSub(f) &&
                                f.centroid.z in 11.9..12.1 &&
                                f.normal!!.z.let { abs(it) < 0.1 }
                        }
                    subWalls.size shouldBe 4
                    for (w in subWalls) {
                        val fate = faces[w.index]
                        fate.resultEdges.size shouldBe 1
                        abs(result.faces[fate.resultEdges.single()].centroid.z - 11.5) shouldBe (0.0 plusOrMinus 1e-6)
                    }
                    val subFloor = planeAt(s, 9.0)
                    abs(result.faces[faces[subFloor].resultEdges.single()].centroid.z - 9.0) shouldBe
                        (0.0 plusOrMinus 1e-6)
                    val upper =
                        s.faces.filter { f ->
                            f.index != top &&
                                f.centroid.z in 14.9..19.1 &&
                                f.centroid.x in 14.9..25.1 &&
                                f.centroid.y in 9.9..20.1
                        }
                    upper.size shouldBe 5
                    for (f in upper) faces[f.index] shouldBe EdgeFate.Deleted
                    val images = faces.flatMap { it.resultEdges }
                    images.size shouldBe images.toSet().size
                    // the sub-pocket rim edges at the old floor are reported deleted, nothing is guessed (ADR-0139)
                    tracked.history.operands
                        .single()
                        .count { it == EdgeFate.Deleted } shouldBe 16
                }
            }
        }

        "the result is deterministic".config(enabled = occt, timeout = limit) {
            stepped().use { s ->
                val top = planeAt(s, 20.0)
                val a = OcctKernel.recessWithHistory(s, listOf(top), 6.0)
                val b = OcctKernel.recessWithHistory(s, listOf(top), 6.0)
                a.use {
                    b.use {
                        a.shape.volume shouldBe b.shape.volume
                        a.history shouldBe b.history
                    }
                }
            }
        }

        "feature tree: box, pocket, sub-pocket, recess; a fillet on the deleted corners names it".config(
            enabled = occt,
            timeout = limit,
        ) {
            val corners: List<GenerationSource> = (0..3).map { PocketCorner(it) }
            val top = SelectFaces(Faces.atMax(Direction3.Z), expected = 1)
            val floor = pocket().use { planeAt(it, 15.0) }

            fun sequence(vararg tail: dev.kstep.geometry.feature.Feature) =
                FeatureHistory(
                    FeatureSequence(
                        listOf(
                            BoxFeature(40.0, 30.0, 20.0),
                            PocketFeature(0, top, PocketProfile.Rectangle(10.0, 10.0), PocketDepth.Blind(5.0)),
                            PocketFeature(
                                1,
                                FaceIndices(listOf(floor)),
                                PocketProfile.Rectangle(4.0, 4.0),
                                PocketDepth.Blind(6.0),
                            ),
                            RecessFeature(2, top, 6.0),
                        ) + tail,
                    ),
                )
            sequence().rebuild().use { it.final.volume shouldBe (16720.0 plusOrMinus 1e-6) }
            val e =
                shouldThrow<FeatureRebuildException> {
                    sequence(
                        SelectedFilletFeature(3, GeneratedEdges(1, corners, GeneratedRole.SIDE, expected = 4), 1.0),
                    ).rebuild().close()
                }
            e.featureIndex shouldBe 4
            e.message!! shouldContain "deleted"
        }

        "a sub-pocket floor exactly at the depth is refused as coincident".config(enabled = occt, timeout = limit) {
            for (delta in listOf(0.0, 4e-4, -4e-4)) {
                stepped(14.0 + delta).use { s ->
                    val e =
                        shouldThrow<IllegalArgumentException> { OcctKernel.recess(s, listOf(planeAt(s, 20.0)), 6.0) }
                    e.message!! shouldContain "reaches through"
                    e.message!! shouldContain "ADR-0148"
                }
            }
        }

        "a depth at the upper pocket floor stays coincident".config(enabled = occt, timeout = limit) {
            stepped().use { s ->
                val e = shouldThrow<IllegalArgumentException> { OcctKernel.recess(s, listOf(planeAt(s, 20.0)), 5.0) }
                e.message!! shouldContain "reaches through"
                e.message!! shouldContain "ADR-0148"
            }
        }

        "a conical sub-pocket keeps the old refusal".config(enabled = occt, timeout = limit) {
            pocket().use { p ->
                OcctKernel.makeCone(2.0, 3.0, 6.0).use { cone ->
                    OcctKernel.translate(cone, 20.0, 15.0, 9.0).use { moved ->
                        OcctKernel.boolean(BooleanOperation.CUT, p, moved).use { cut ->
                            val e =
                                shouldThrow<IllegalArgumentException> {
                                    OcctKernel.recess(
                                        cut,
                                        listOf(planeAt(cut, 20.0)),
                                        6.0,
                                    )
                                }
                            e.message!! shouldContain "reaches through"
                            e.message!! shouldContain "into face"
                        }
                    }
                }
            }
        }

        "a through hole in the pocket floor keeps the old refusal".config(enabled = occt, timeout = limit) {
            pocket().use { p ->
                cutBlock(p, 4.0, 4.0, 15.0, 18.0, 13.0, 0.0).use { hole ->
                    val e =
                        shouldThrow<IllegalArgumentException> {
                            OcctKernel.recess(
                                hole,
                                listOf(planeAt(hole, 20.0)),
                                6.0,
                            )
                        }
                    e.message!! shouldContain "reaches through"
                }
            }
        }

        "candidates not taken stay refused".config(enabled = occt, timeout = limit) {
            // an open groove (outer wire)
            box().use { b ->
                cutBlock(b, 10.0, 30.0, 5.0, 0.0, 0.0, 15.0).use { groove ->
                    shouldThrow<RuntimeException> { OcctKernel.recess(groove, listOf(planeAt(groove, 20.0)), 6.0) }
                }
            }
            // faces that share a vertex, one of them with a partly consumed pocket
            stepped().use { s ->
                val side = s.faces.single { it.normal != null && it.normal!!.x > 0.9 && it.centroid.x > 39.0 }.index
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(s, listOf(planeAt(s, 20.0), side), 6.0) }
                    .message!! shouldContain "ADR-0148"
            }
            // a curved mantle with a topology change
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == FaceKind.CYLINDER }.index
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(c, listOf(mantle), 25.0) }
            }
            // a boss next to a partly consumed pocket
            stepped().use { s ->
                OcctKernel.makeBox(10.0, 10.0, 5.0).use { boss ->
                    OcctKernel.translate(boss, 2.0, 2.0, 20.0).use { moved ->
                        OcctKernel.boolean(BooleanOperation.UNION, s, moved).use { withBoss ->
                            val e =
                                shouldThrow<IllegalArgumentException> {
                                    OcctKernel.recess(
                                        withBoss,
                                        listOf(planeAt(withBoss, 20.0)),
                                        6.0,
                                    )
                                }
                            e.message!! shouldContain "boss"
                            e.message!! shouldContain "ADR-0148"
                        }
                    }
                }
            }
        }

        "a tiny sub-pocket crossing the depth".config(enabled = occt, timeout = limit) {
            stepped(9.0, 0.01, 0.01, 19.99, 14.99).use { s ->
                OcctKernel.recess(s, listOf(planeAt(s, 20.0)), 6.0).use {
                    it.volume shouldBe (16800.0 - 1e-4 * 5.0 plusOrMinus 1e-6)
                }
            }
        }

        "a sub-pocket floor just outside and just inside the margin".config(enabled = occt, timeout = limit) {
            val margin = 1e-3 * sqrt(40.0 * 40.0 + 30.0 * 30.0 + 20.0 * 20.0)
            stepped(14.0 - margin * 1.01).use { s ->
                OcctKernel.recess(s, listOf(planeAt(s, 20.0)), 6.0).use {
                    it.volume shouldBe (16800.0 - 16.0 * (14.0 - (14.0 - margin * 1.01)) plusOrMinus 1e-5)
                }
            }
            stepped(14.0 - margin * 0.99).use { s ->
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(s, listOf(planeAt(s, 20.0)), 6.0) }
                    .message!! shouldContain "reaches through"
            }
        }

        "a huge body with a sub-pocket".config(enabled = occt, timeout = limit) {
            OcctKernel.makeBox(40000.0, 30000.0, 20000.0).use { big ->
                cutBlock(big, 10000.0, 10000.0, 5000.0, 15000.0, 10000.0, 15000.0).use { p ->
                    cutBlock(p, 4000.0, 4000.0, 6000.0, 18000.0, 13000.0, 9000.0).use { s ->
                        OcctKernel.recess(s, listOf(planeAt(s, 20000.0)), 6000.0).use {
                            val expected = 40000.0 * 30000.0 * 14000.0 - 4000.0 * 4000.0 * 5000.0
                            abs(it.volume - expected) / expected shouldBe (0.0 plusOrMinus 1e-9)
                        }
                    }
                }
            }
        }

        "16 partly consumed pockets on a plate (the 200-face input limit allows at most 19)".config(
            enabled = occt,
            timeout = limit,
        ) {
            var plate = box(200.0, 200.0, 20.0)
            for (i in 0 until 4) {
                for (j in 0 until 4) {
                    val x = 10.0 + 30.0 * i
                    val y = 10.0 + 30.0 * j
                    val a = cutBlock(plate, 10.0, 10.0, 5.0, x, y, 15.0)
                    plate.close()
                    val b = cutBlock(a, 4.0, 4.0, 6.0, x + 3.0, y + 3.0, 9.0)
                    a.close()
                    plate = b
                }
            }
            plate.use {
                val started = System.nanoTime()
                OcctKernel.recess(it, listOf(planeAt(it, 20.0)), 6.0).use { r ->
                    r.volume shouldBe (200.0 * 200.0 * 14.0 - 16.0 * 16.0 * 5.0 plusOrMinus 1e-4)
                }
                println("M10 16-pocket partial recess took ${(System.nanoTime() - started) / 1_000_000} ms")
            }
        }

        "NaN, infinite and negative depths are still refused".config(enabled = occt, timeout = limit) {
            stepped().use { s ->
                for (d in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
                    shouldThrow<IllegalArgumentException> { OcctKernel.recess(s, listOf(planeAt(s, 20.0)), d) }
                }
            }
        }

        "recess of a partly consumed pocket fails predictably when the native bridge is unavailable".config(
            enabled = !occt,
        ) {
            shouldThrow<dev.kstep.geometry.OcctUnavailableException> { OcctKernel.makeBox(1.0, 1.0, 1.0) }
        }
    })
