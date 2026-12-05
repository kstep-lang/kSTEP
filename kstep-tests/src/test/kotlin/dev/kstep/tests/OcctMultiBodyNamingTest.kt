package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.MultiRegionEdge
import dev.kstep.geometry.MultiRegionVertex
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.PointAt
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.RegionVertex
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.ExtrudeRegionsFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.RevolveRegionsFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.sketch.SketchException
import dev.kstep.sketch.SketchFeature
import dev.kstep.sketch.SketchOperation
import dev.kstep.sketch.SketchSources
import dev.kstep.sketch.sketchFeature
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MB_TOL = 1e-3
private const val MB_LEAK_SLACK = 10

private fun mbSquare(
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
): ProfileLoop {
    val p = listOf(ProfilePoint(x0, y0), ProfilePoint(x1, y0), ProfilePoint(x1, y1), ProfilePoint(x0, y1))
    return ProfileLoop(List(4) { ProfileSegment.Line(p[it], p[(it + 1) % 4]) })
}

private fun EdgeInfo.xy() = start.x.roundToInt() to start.y.roundToInt()

/**
 * Welle G4 (ADR-0110): edge names of multi-body sweeps. Two 10 x 10 bosses of height 10 united with a 40 x 20 x 4
 * plate: V = 3200 + 2 * 100 * 6 = 4400; rounding the 8 vertical boss edges (L = 6) with r = 1 gives 4389.6991 and 24
 * faces (boss height 16: 5579.3982). The class name carries `Occt`: the CI skip gate covers it.
 */
class OcctMultiBodyNamingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val a = ProfileRegion(mbSquare(5.0, 5.0, 15.0, 15.0))
        val b = ProfileRegion(mbSquare(25.0, 5.0, 35.0, 15.0))
        val corners: List<GenerationSource> = (0..1).flatMap { r -> (0..3).map { MultiRegionVertex(r, 0, it) } }
        val expectedCorners =
            setOf(5 to 5, 15 to 5, 15 to 15, 5 to 15, 25 to 5, 35 to 5, 35 to 15, 25 to 15)
        val names = listOf("a0", "a1", "a2", "a3", "b0", "b1", "b2", "b3")

        fun bosses(
            ax: Double,
            bx: Double,
        ): SketchFeature =
            sketchFeature(mapOf("ax" to ax, "bx" to bx), SketchOperation.Extrude(10.0), label = "bosses") { p ->
                rectangle(p["ax"], 5.0, 10.0, 10.0, names = names.take(4))
                rectangle(p["bx"], 5.0, 10.0, 10.0, names = names.drop(4))
            }

        fun plate(sketch: SketchFeature) =
            FeatureSequence(
                listOf(
                    sketch,
                    BoxFeature(40.0, 20.0, 4.0),
                    BooleanFeature(BooleanOperation.UNION, 1, 0),
                    SelectedFilletFeature(
                        2,
                        GeneratedEdges(0, SketchSources.corners(*names.toTypedArray()), expected = 8),
                        1.0,
                    ),
                ),
            )

        "A1: the vertex sources of two regions name the eight vertical edges of the unnamed shape".config(
            enabled = occt,
        ) {
            OcctKernel.extrudeRegions(listOf(a, b), 10.0).use { plain ->
                OcctKernel.extrudeRegionsNamed(listOf(a, b), 10.0, corners).use { named ->
                    named.shape.edges.map { Triple(it.start, it.end, it.kind) } shouldBe
                        plain.edges.map { Triple(it.start, it.end, it.kind) }
                    named.shape.volume shouldBe (plain.volume plusOrMinus 1e-9)
                    val idx = OcctKernel.generatedEdges(named, corners, expected = 8)
                    val edges = idx.map { named.shape.edges[it] }
                    edges.forEach {
                        it.length shouldBe (10.0 plusOrMinus 1e-6)
                        abs(it.start.z - it.end.z) shouldBe (10.0 plusOrMinus 1e-6)
                    }
                    edges.map { it.xy() }.toSet() shouldBe expectedCorners
                    corners.forEach { source ->
                        val s = source as MultiRegionVertex
                        val region = listOf(a, b)[s.region]
                        val p = (region.outer.segments[s.segment] as ProfileSegment.Line).start
                        named.shape.edges[named.generation.images(s, GeneratedRole.SIDE).single()].xy() shouldBe
                            (p.x.roundToInt() to p.y.roundToInt())
                    }
                }
            }
        }

        "A2: PointAt sources find the same edges by position when the regions are swapped".config(enabled = occt) {
            val points = expectedCorners.map { PointAt(it.first.toDouble(), it.second.toDouble()) }
            for (regions in listOf(listOf(a, b), listOf(b, a))) {
                OcctKernel.extrudeRegionsNamed(regions, 10.0, points).use { named ->
                    points.forEach { p ->
                        named.shape.edges[named.generation.images(p, GeneratedRole.SIDE).single()].xy() shouldBe
                            (p.x.roundToInt() to p.y.roundToInt())
                    }
                }
            }
        }

        "A3: START and END of a region edge are at z = 0 and z = 10".config(enabled = occt) {
            val source = MultiRegionEdge(1, 0, 0)
            OcctKernel.extrudeRegionsNamed(listOf(a, b), 10.0, listOf(source)).use { named ->
                for ((role, z) in listOf(GeneratedRole.START to 0.0, GeneratedRole.END to 10.0)) {
                    val e = named.shape.edges[OcctKernel.generatedEdges(named, listOf(source), role, 1).single()]
                    e.start.z shouldBe (z plusOrMinus 1e-6)
                    e.start.y shouldBe (5.0 plusOrMinus 1e-6)
                    minOf(e.start.x, e.end.x) shouldBe (25.0 plusOrMinus 1e-6)
                }
            }
        }

        "A4: an island inside the hole of another region is its own region".config(enabled = occt) {
            val ring = ProfileRegion(mbSquare(0.0, 0.0, 20.0, 20.0), listOf(mbSquare(2.0, 2.0, 18.0, 18.0)))
            val island = ProfileRegion(mbSquare(6.0, 6.0, 14.0, 14.0))
            val far = ProfileRegion(mbSquare(30.0, 0.0, 40.0, 10.0))
            val source = MultiRegionVertex(1, 0, 2)
            val holeCorner = MultiRegionVertex(0, 1, 0)
            OcctKernel.extrudeRegionsNamed(listOf(ring, island, far), 10.0, listOf(source, holeCorner)).use { named ->
                named.shape.edges[named.generation.images(source, GeneratedRole.SIDE).single()].xy() shouldBe (14 to 14)
                named.shape.edges[named.generation.images(holeCorner, GeneratedRole.SIDE).single()].xy() shouldBe
                    (2 to 2)
            }
        }

        "A5: sketch names survive union, fillet, a new height, moved squares, undo and redo".config(enabled = occt) {
            val history = FeatureHistory(plate(bosses(5.0, 25.0)))
            history.rebuild().use {
                it.final.volume shouldBe (4389.6991 plusOrMinus MB_TOL)
                it.final.topology.faces shouldBe 24
            }
            history.update(0) { (it as SketchFeature).withOperation(SketchOperation.Extrude(16.0)) }
            history.rebuild().use { it.final.volume shouldBe (5579.3982 plusOrMinus MB_TOL) }
            history.undo()
            history.rebuild().use { it.final.volume shouldBe (4389.6991 plusOrMinus MB_TOL) }
            history.redo()
            history.rebuild().use { it.final.volume shouldBe (5579.3982 plusOrMinus MB_TOL) }
            // square A moves to the right of square B: the names still follow their own square
            val swapped = bosses(27.0, 3.0)
            FeatureRebuilder.rebuild(plate(swapped)).use { it.final.volume shouldBe (4389.6991 plusOrMinus MB_TOL) }
            val sources = SketchSources.corners("a0", "b0")
            swapped.buildNamedShape(sources).use { named ->
                sources.map {
                    named.shape.edges[
                        named.generation
                            .images(
                                it,
                                GeneratedRole.SIDE,
                            ).single(),
                    ].xy()
                } shouldBe
                    listOf(27 to 5, 3 to 5)
            }
        }

        "A6: a revolve of two regions names the circles; a corner on the axis has no image".config(enabled = occt) {
            val inner = ProfileRegion(mbSquare(2.0, 0.0, 4.0, 3.0))
            val outer = ProfileRegion(mbSquare(6.0, 0.0, 8.0, 3.0))
            val feature = RevolveRegionsFeature(listOf(inner, outer))
            val points = listOf(2.0, 4.0, 6.0, 8.0).map { PointAt(it, 0.0) }
            OcctKernel.revolveRegionsNamed(feature.regions, sources = points).use { named ->
                points
                    .map { named.shape.edges[named.generation.images(it, GeneratedRole.SIDE).single()].radius!! }
                    .forEachIndexed { i, r -> r shouldBe (points[i].x plusOrMinus 1e-6) }
            }
            val edge = MultiRegionEdge(1, 0, 0)
            OcctKernel.revolveRegionsNamed(feature.regions, 90.0, RevolveAxis.Y, listOf(edge)).use { named ->
                for (role in listOf(GeneratedRole.START, GeneratedRole.END)) {
                    val e = named.shape.edges[OcctKernel.generatedEdges(named, listOf(edge), role, 1).single()]
                    e.length shouldBe (2.0 plusOrMinus 1e-6)
                }
            }
            val onAxis = ProfileRegion(mbSquare(0.0, 0.0, 2.0, 3.0))
            val source = PointAt(0.0, 0.0)
            OcctKernel.revolveRegionsNamed(listOf(onAxis, outer), sources = listOf(source)).use { named ->
                shouldThrow<EdgeNamingException> { OcctKernel.generatedEdges(named, listOf(source), expected = null) }
            }
        }

        "A7: a fillet directly on the multi-body, a wrong count and unusable names fail".config(enabled = occt) {
            fun direct(expected: Int) =
                FeatureSequence(
                    listOf(
                        ExtrudeRegionsFeature(listOf(a, b), 10.0),
                        SelectedFilletFeature(0, GeneratedEdges(0, corners, expected = expected), 1.0),
                    ),
                )
            val single = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(direct(8)) }
            single.cause!!.message!! shouldContain "multi-body shape is not supported yet"
            val wrong = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(direct(7)) }
            (wrong.cause is EdgeNamingException) shouldBe true
            val sketch = bosses(5.0, 25.0)
            shouldThrow<SketchException> { sketch.buildNamedShape(SketchSources.corners("zz")) }
            shouldThrow<SketchException> { sketch.buildNamedShape(listOf(RegionVertex(0, 0))) }
                .message!! shouldContain "SketchCorner"
            shouldThrow<SketchException> { sketch.buildNamedShape(listOf(MultiRegionVertex(0, 0, 0))) }
                .message!! shouldContain "SketchCorner"
        }

        "A8: failed named multi-body builds leave no native shape behind".config(enabled = occt) {
            val onAxis = ProfileRegion(mbSquare(1.0, 0.0, 2.0, 3.0))
            val mirrored = ProfileRegion(mbSquare(-2.0, 0.0, -1.0, 3.0))
            System.gc()
            val before = OcctBridge.nativeLiveShapeCount()
            repeat(100) {
                // both revolve into the same ring: the compound is rejected after both parts were built
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.revolveRegionsNamed(
                        listOf(onAxis, mirrored),
                        sources = listOf(MultiRegionVertex(0, 0, 0)),
                    )
                }
            }
            System.gc()
            OcctBridge.nativeLiveShapeCount() shouldBeLessThanOrEqual before + MB_LEAK_SLACK
        }
    })
