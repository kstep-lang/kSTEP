package dev.kstep.geometry

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun square(
    x: Double,
    y: Double,
    size: Double,
): ProfileRegion {
    val p =
        listOf(
            ProfilePoint(x, y),
            ProfilePoint(x + size, y),
            ProfilePoint(x + size, y + size),
            ProfilePoint(x, y + size),
        )
    return ProfileRegion(ProfileLoop(List(4) { ProfileSegment.Line(p[it], p[(it + 1) % 4]) }))
}

/** Welle G4 (ADR-0110): the pure assignment of sources to regions and the compound edge map decoder. */
class MultiRegionAssignmentTest :
    StringSpec({
        val a = square(5.0, 5.0, 10.0)
        val b = square(25.0, 5.0, 10.0)

        fun fails(
            fragment: String,
            vararg sources: GenerationSource,
            regions: List<ProfileRegion> = listOf(a, b),
        ) {
            shouldThrow<IllegalArgumentException> {
                assignMultiRegionSources(regions, sources.toList())
            }.message!! shouldContain fragment
        }

        "index and coordinate sources are assigned to their region, whatever the region order" {
            val point = PointAt(25.0, 5.0)
            val first = assignMultiRegionSources(listOf(a, b), listOf(MultiRegionVertex(0, 0, 1), point))
            first.perRegion shouldBe listOf(listOf(RegionVertex(0, 1)), listOf(point))
            first.back[0] shouldBe
                mapOf<GenerationSource, GenerationSource>(RegionVertex(0, 1) to MultiRegionVertex(0, 0, 1))
            assignMultiRegionSources(listOf(b, a), listOf(point)).perRegion shouldBe listOf(listOf(point), emptyList())
            val segment = SegmentAt(35.0, 15.0, 35.0, 5.0)
            assignMultiRegionSources(listOf(a, b), listOf(segment)).perRegion[1] shouldBe listOf(segment)
            assignMultiRegionSources(listOf(a, b), listOf(MultiRegionEdge(1, 0, 3))).perRegion[1] shouldBe
                listOf(RegionEdge(0, 3))
        }

        "unmatched, ambiguous, out of range, foreign, duplicate and too many sources are refused" {
            fails("matches no corner of any region", PointAt(0.0, 0.0))
            fails("matches no segment of any region", SegmentAt(5.0, 5.0, 35.0, 5.0))
            fails("ambiguous", PointAt(5.0, 5.0), regions = listOf(a, a))
            fails("region is out of range", MultiRegionVertex(2, 0, 0))
            fails("loop is out of range", MultiRegionVertex(0, 1, 0))
            fails("segment is out of range", MultiRegionEdge(0, 0, 4))
            fails("MultiRegionVertex", RegionVertex(0, 0))
            fails("polygon profile", ProfileVertex(0))
            fails("derived feature", HoleWall)
            fails("duplicate", MultiRegionVertex(0, 0, 0), MultiRegionVertex(0, 0, 0))
            fails("finite", PointAt(Double.NaN, 0.0))
            fails("single profile", MultiRegionVertex(0, 0, 0), regions = listOf(a))
            fails("at most", *Array(OcctKernel.MAX_NAMING_SOURCES + 1) { MultiRegionVertex(it, 0, 0) })
        }

        "a circle has no corner" {
            val c = ProfileRegion(ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(50.0, 50.0), 1.0))))
            fails("no corner", MultiRegionVertex(1, 0, 0), regions = listOf(a, c))
        }

        "the compound edge map is decoded and every inconsistency is rejected" {
            val counts = intArrayOf(2, 1)
            decodeCompoundEdgeMap(intArrayOf(2, 2, 2, 0, 1, 1), counts, 3).map { it.toList() } shouldBe
                listOf(listOf(2, 0), listOf(1))
            listOf(
                intArrayOf(),
                intArrayOf(1, 2, 2, 0, 1, 1),
                intArrayOf(2, 1, 2, 0, 1, 1),
                intArrayOf(2, 2, 2, 2, 1, 1),
                intArrayOf(2, 2, -1, 0, 1, 1),
                intArrayOf(2, 2, 3, 0, 1, 1),
                intArrayOf(2, 2, 2, 0, 1),
                intArrayOf(2, 2, 2, 0, 1, 1, 0),
            ).forEach { raw -> shouldThrow<IllegalStateException> { decodeCompoundEdgeMap(raw, counts, 3) } }
            shouldThrow<IllegalStateException> { decodeCompoundEdgeMap(intArrayOf(2, 2, 2, 0, 1, 1), counts, 4) }
            shouldThrow<IllegalStateException> {
                decodeCompoundEdgeMap(intArrayOf(1), intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE), 3)
            }
        }

        "sweep maps are remapped and merged strictly" {
            val s = RegionVertex(0, 0)
            val map = GenerationMap(mapOf(s to GeneratedImages(true, listOf(1), emptyList(), emptyList())))
            map.remapped(intArrayOf(7, 9)).images(s, GeneratedRole.SIDE) shouldBe listOf(9)
            shouldThrow<IllegalStateException> { map.remapped(intArrayOf(7)) }
            shouldThrow<IllegalStateException> { GenerationMap.merge(listOf(map, map)) }
        }
    })
