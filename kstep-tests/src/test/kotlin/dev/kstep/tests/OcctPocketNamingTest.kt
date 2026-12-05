package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.DerivedNamedShape
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.PocketWall
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.geometry.select.Faces
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.roundToInt

private const val POCKET_LEAK_SLACK = 10
private const val POCKET_TOL = 1e-3

/** The two end points of an edge as sorted, rounded triples (orientation does not matter). */
private fun ends(e: EdgeInfo): List<String> =
    listOf(e.start, e.end).map { "${it.x.roundToInt()},${it.y.roundToInt()},${it.z.roundToInt()}" }.sorted()

private fun segment(
    a: String,
    b: String,
) = listOf(a, b).sorted()

/**
 * Welle G3 (ADR-0109): pocket wall and corner names on a 40 x 30 x 20 box with a centred 10 x 10 pocket on top.
 * Rounding the four concave corners (r = 1, depth L) ADDS 4 (1 - pi/4) L: V = 24000 - 100 L + 4 (1 - pi/4) L.
 * The class name carries `Occt`: the CI skip gate covers it.
 */
class OcctPocketNamingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val z = Direction3.Z
        val topFace = Faces.atMax(z)
        val top = SelectFaces(topFace, expected = 1)
        val rect = PocketProfile.Rectangle(10.0, 10.0)
        val blind = PocketDepth.Blind(5.0)
        val corners: List<GenerationSource> = (0..3).map { PocketCorner(it) }
        val walls: List<GenerationSource> = (0..3).map { PocketWall(it) }

        fun named(
            profile: PocketProfile,
            depth: PocketDepth,
            sources: List<GenerationSource>,
            block: (DerivedNamedShape) -> Unit,
        ) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                OcctKernel.pocketNamed(b, topFace, profile, depth, sources).use(block)
            }
        }

        fun edges(
            n: DerivedNamedShape,
            source: GenerationSource,
            role: GeneratedRole,
        ) = OcctKernel.generatedEdges(n, listOf(source), role).map { n.shape.edges[it] }

        "blind rectangle: the four corners in the documented order, L = 5".config(enabled = occt) {
            named(rect, blind, corners) { n ->
                listOf("15,10", "25,10", "25,20", "15,20").forEachIndexed { i, xy ->
                    val e = edges(n, PocketCorner(i), GeneratedRole.SIDE).single()
                    ends(e) shouldBe segment("$xy,15", "$xy,20")
                    e.length shouldBe (5.0 plusOrMinus POCKET_TOL)
                }
            }
        }

        "blind rectangle: entry, section and floor of wall 0; a blind pocket has no exit".config(enabled = occt) {
            named(rect, blind, walls) { n ->
                val entry = edges(n, PocketWall(0), GeneratedRole.RIM_ENTRY).single()
                ends(entry) shouldBe segment("15,10,20", "25,10,20")
                ends(edges(n, PocketWall(0), GeneratedRole.FLOOR).single()) shouldBe segment("15,10,15", "25,10,15")
                edges(n, PocketWall(0), GeneratedRole.SECTION).single().index shouldBe entry.index
                ends(edges(n, PocketWall(2), GeneratedRole.RIM_ENTRY).single()) shouldBe
                    segment("15,20,20", "25,20,20")
                shouldThrow<EdgeNamingException> { edges(n, PocketWall(0), GeneratedRole.RIM_EXIT) }
            }
        }

        "through rectangle: the exit is at z = 0 and there is no floor".config(enabled = occt) {
            named(rect, PocketDepth.Through, walls + PocketCorner(0)) { n ->
                ends(edges(n, PocketWall(0), GeneratedRole.RIM_EXIT).single()) shouldBe segment("15,10,0", "25,10,0")
                ends(edges(n, PocketWall(0), GeneratedRole.RIM_ENTRY).single()) shouldBe
                    segment("15,10,20", "25,10,20")
                edges(n, PocketWall(0), GeneratedRole.SECTION).size shouldBe 2
                ends(edges(n, PocketCorner(0), GeneratedRole.SIDE).single()) shouldBe segment("15,10,0", "15,10,20")
                shouldThrow<IllegalArgumentException> { edges(n, PocketWall(0), GeneratedRole.FLOOR) }
            }
        }

        "circle d = 8: wall 0 has circular rims of radius 4 and there is no corner".config(enabled = occt) {
            val circle = PocketProfile.Circle(8.0)
            named(circle, blind, listOf(PocketWall(0))) { n ->
                val entry = edges(n, PocketWall(0), GeneratedRole.RIM_ENTRY).single()
                entry.kind shouldBe EdgeKind.CIRCLE
                entry.radius!! shouldBe (4.0 plusOrMinus POCKET_TOL)
                entry.circleCenter!!.x shouldBe (20.0 plusOrMinus POCKET_TOL)
                entry.circleCenter!!.y shouldBe (15.0 plusOrMinus POCKET_TOL)
                entry.circleCenter!!.z shouldBe (20.0 plusOrMinus POCKET_TOL)
                val floor = edges(n, PocketWall(0), GeneratedRole.FLOOR).single()
                floor.circleCenter!!.z shouldBe (15.0 plusOrMinus POCKET_TOL)
            }
            shouldThrow<IllegalArgumentException> { named(circle, blind, listOf(PocketCorner(0))) {} }
        }

        "a concave L polygon keeps the point order, counter-clockwise and clockwise".config(enabled = occt) {
            val ccw =
                listOf(-8.0 to -8.0, 8.0 to -8.0, 8.0 to 0.0, 0.0 to 0.0, 0.0 to 8.0, -8.0 to 8.0)
            for (points in listOf(ccw, ccw.reversed())) {
                val profile = PocketProfile.Polygon(points.map { ProfilePoint(it.first, it.second) })
                val sources = points.indices.map { PocketCorner(it) } + points.indices.map { PocketWall(it) }
                named(profile, blind, sources) { n ->
                    points.forEachIndexed { i, (u, v) ->
                        val x = (20 + u).toInt()
                        val y = (15 + v).toInt()
                        ends(edges(n, PocketCorner(i), GeneratedRole.SIDE).single()) shouldBe
                            segment("$x,$y,15", "$x,$y,20")
                        val (u2, v2) = points[(i + 1) % points.size]
                        ends(edges(n, PocketWall(i), GeneratedRole.FLOOR).single()) shouldBe
                            segment("$x,$y,15", "${(20 + u2).toInt()},${(15 + v2).toInt()},15")
                    }
                }
            }
        }

        val roundCorners =
            SelectedFilletFeature(1, GeneratedEdges(1, corners, GeneratedRole.SIDE, expected = 4), 1.0)
        val added = { l: Double -> 4.0 * (1.0 - PI / 4.0) * l }

        "rounding the named corners follows the depth and the box width".config(enabled = occt) {
            val h =
                FeatureHistory(
                    FeatureSequence(
                        listOf(BoxFeature(40.0, 30.0, 20.0), PocketFeature(0, top, rect, blind), roundCorners),
                    ),
                )
            h.rebuild().use {
                it.final.volume shouldBe (23504.292 plusOrMinus POCKET_TOL)
                it.final.volume shouldBe (23500.0 + added(5.0) plusOrMinus POCKET_TOL)
                it.final.topology.faces shouldBe 15
            }
            h.update(1) { (it as PocketFeature).copy(depth = PocketDepth.Blind(8.0)) }
            h.rebuild().use { it.final.volume shouldBe (23206.867 plusOrMinus POCKET_TOL) }
            h.update(0) { (it as BoxFeature).copy(dx = 60.0) }
            h.rebuild().use { it.final.volume shouldBe (36000.0 - 800.0 + added(8.0) plusOrMinus POCKET_TOL) }
            OcctKernel.makeBox(60.0, 30.0, 20.0).use { b ->
                OcctKernel.pocketNamed(b, topFace, rect, blind, corners).use { n ->
                    ends(edges(n, PocketCorner(0), GeneratedRole.SIDE).single()) shouldBe
                        segment("25,10,15", "25,10,20")
                    ends(edges(n, PocketCorner(2), GeneratedRole.SIDE).single()) shouldBe
                        segment("35,20,15", "35,20,20")
                }
            }
        }

        "named and unnamed pockets are the same solid in the same order".config(enabled = occt) {
            for (depth in listOf(blind, PocketDepth.Through)) {
                OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                    val face = OcctKernel.selectFaces(b, topFace, expected = 1).single()
                    OcctKernel.pocket(b, face, rect, depth).use { plain ->
                        OcctKernel.pocketNamed(b, face, rect, depth, corners + walls).use { n ->
                            n.shape.volume shouldBe plain.volume
                            n.shape.edges.map { Triple(it.start, it.end, it.mid) } shouldBe
                                plain.edges.map { Triple(it.start, it.end, it.mid) }
                            n.shape.faces.map { it.kind to it.area } shouldBe plain.faces.map { it.kind to it.area }
                        }
                    }
                }
            }
        }

        "a through pocket across a step has no single exit plane; SECTION and the corners stay".config(
            enabled = occt,
        ) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                OcctKernel.makeBox(20.0, 30.0, 5.0).use { raw ->
                    OcctKernel.translate(raw, 20.0, 0.0, 0.0).use { notch ->
                        OcctKernel.boolean(BooleanOperation.CUT, b, notch).use { stepped ->
                            OcctKernel
                                .pocketNamed(
                                    stepped,
                                    topFace,
                                    rect,
                                    PocketDepth.Through,
                                    listOf(PocketWall(0), PocketCorner(0), PocketCorner(1)),
                                ).use { n ->
                                    shouldThrow<EdgeNamingException> {
                                        edges(n, PocketWall(0), GeneratedRole.RIM_EXIT)
                                    }.message!! shouldContain "not one plane"
                                    edges(n, PocketWall(0), GeneratedRole.SECTION).size shouldBe 4
                                    ends(edges(n, PocketCorner(0), GeneratedRole.SIDE).single()) shouldBe
                                        segment("15,10,0", "15,10,20")
                                    ends(edges(n, PocketCorner(1), GeneratedRole.SIDE).single()) shouldBe
                                        segment("25,10,5", "25,10,20")
                                }
                        }
                    }
                }
            }
        }

        "hostile native pocket queries are rejected and nothing is registered".config(enabled = occt) {
            val box = OcctBridge.nativeMakeBox(40.0, 30.0, 20.0)
            try {
                val face =
                    OcctKernel.makeBox(40.0, 30.0, 20.0).use {
                        OcctKernel.selectFaces(it, topFace, expected = 1).single()
                    }
                val uv = doubleArrayOf(-5.0, -5.0, 5.0, -5.0, 5.0, 5.0, -5.0, 5.0)
                val before = OcctBridge.nativeLiveShapeCount()

                fun call(
                    queries: IntArray,
                    profile: DoubleArray = uv,
                    mode: Int = 0,
                    holder: Array<IntArray?> = arrayOfNulls(1),
                ) = OcctBridge.nativePocketShapeNamed(
                    box,
                    face,
                    profile,
                    8.0,
                    0.0,
                    0.0,
                    5.0,
                    mode,
                    queries,
                    arrayOfNulls(1),
                    holder,
                )
                val bad =
                    listOf(
                        intArrayOf(),
                        intArrayOf(0, 0),
                        intArrayOf(0, 3, 0),
                        intArrayOf(0, -1, 0),
                        intArrayOf(1, 0, 0),
                        intArrayOf(0, 0, -1),
                        intArrayOf(0, 0, 4),
                        intArrayOf(0, 1, 4),
                        IntArray(3 * (OcctKernel.MAX_DERIVED_QUERIES + 1)),
                    )
                bad.forEach { shouldThrow<IllegalArgumentException> { call(it) } }
                shouldThrow<IllegalArgumentException> { call(intArrayOf(0, 0, 0), profile = DoubleArray(0)) }
                shouldThrow<IllegalArgumentException> { call(intArrayOf(0, 1, 1), profile = DoubleArray(0)) }
                shouldThrow<IllegalArgumentException> { call(intArrayOf(0, 2, 0), mode = 1) }
                shouldThrow<IllegalArgumentException> { call(intArrayOf(0, 0, 0), holder = arrayOfNulls(0)) }
                OcctBridge.nativeLiveShapeCount() shouldBe before
            } finally {
                OcctBridge.nativeReleaseShape(box)
            }
        }

        "failing named pocket rebuilds leave no native shape behind".config(enabled = occt) {
            val seq =
                FeatureSequence(
                    listOf(
                        BoxFeature(40.0, 30.0, 20.0),
                        PocketFeature(0, top, rect, blind),
                        SelectedFilletFeature(1, GeneratedEdges(1, corners, GeneratedRole.SIDE, expected = 3), 1.0),
                    ),
                )
            System.gc()
            val before = OcctBridge.nativeLiveShapeCount()
            repeat(100) { shouldThrow<RuntimeException> { FeatureRebuilder.rebuild(seq) } }
            System.gc()
            OcctBridge.nativeLiveShapeCount() shouldBeLessThanOrEqual before + POCKET_LEAK_SLACK
        }
    })
