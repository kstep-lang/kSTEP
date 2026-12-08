package dev.kstep.tests

import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.LoftEdge
import dev.kstep.geometry.LoftSection
import dev.kstep.geometry.LoftVertex
import dev.kstep.geometry.NamedShape
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.PathSegment
import dev.kstep.geometry.PointAt
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.RegionEdge
import dev.kstep.geometry.RegionVertex
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.LoftFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.SweepRegionFeature
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val NAMING_LEAK_SLACK = 10

/**
 * Welle K3 (ADR-0129): persistent edge names of sweeps (SIDE chain, START, END) and lofts (SIDE, START, END) against a
 * real OCCT. The class name carries `Occt`: the CI skip gate covers it.
 */
class OcctSweepLoftNamingTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val tol = 1e-3

        fun rectLoop(
            x0: Double,
            y0: Double,
            x1: Double,
            y1: Double,
        ): ProfileLoop {
            val p = listOf(ProfilePoint(x0, y0), ProfilePoint(x1, y0), ProfilePoint(x1, y1), ProfilePoint(x0, y1))
            return ProfileLoop(p.indices.map { ProfileSegment.Line(p[it], p[(it + 1) % 4]) })
        }

        fun square(
            half: Double,
            z: Double,
        ) = LoftSection(rectLoop(-half, -half, half, half), z)

        fun triangle(z: Double): LoftSection {
            val p = listOf(ProfilePoint(12.0, 0.0), ProfilePoint(-6.0, 10.392304845), ProfilePoint(-6.0, -10.392304845))
            return LoftSection(ProfileLoop(p.indices.map { ProfileSegment.Line(p[it], p[(it + 1) % 3]) }), z)
        }

        fun point(
            x: Double,
            z: Double,
        ) = Point3(x, 0.0, z)

        fun straight(h: Double) = SweepPath(point(0.0, 0.0), listOf(PathSegment.Line(point(0.0, h))))

        fun quarter(
            r: Double,
            z0: Double,
        ) = PathSegment.Arc(point(r * (1 - sqrt(0.5)), z0 + r * sqrt(0.5)), point(r, z0 + r))

        fun ends(e: EdgeInfo): List<String> =
            listOf(e.start, e.end).map { "${it.x.roundToInt()},${it.y.roundToInt()},${it.z.roundToInt()}" }.sorted()

        fun segment(
            a: String,
            b: String,
        ) = listOf(a, b).sorted()

        fun edges(
            n: NamedShape,
            source: GenerationSource,
            role: GeneratedRole,
        ) = OcctKernel.generatedEdges(n, listOf(source), role).map { n.shape.edges[it] }

        fun edges(
            n: NamedShape,
            sources: List<GenerationSource>,
            role: GeneratedRole,
            expected: Int? = null,
        ) = OcctKernel.generatedEdges(n, sources, role, expected).map { n.shape.edges[it] }

        val profile = ProfileRegion(rectLoop(-20.0, -15.0, 20.0, 15.0))
        val corners: List<GenerationSource> = (0..3).map { RegionVertex(0, it) }
        val fillet = 4.0 * (1.0 - PI / 4.0) * 2.0 * 2.0 * 100.0

        "a straight sweep names its corner edges, start and end copies, identical to the plain sweep".config(
            enabled = available,
        ) {
            val sources = corners + (0..3).map { RegionEdge(0, it) }
            OcctKernel.sweepRegionNamed(profile, straight(100.0), sources).use { n ->
                ends(edges(n, RegionVertex(0, 0), GeneratedRole.SIDE).single()) shouldBe
                    segment("-20,-15,0", "-20,-15,100")
                ends(edges(n, RegionVertex(0, 2), GeneratedRole.SIDE).single()) shouldBe segment("20,15,0", "20,15,100")
                ends(edges(n, RegionEdge(0, 0), GeneratedRole.START).single()) shouldBe segment("-20,-15,0", "20,-15,0")
                ends(edges(n, RegionEdge(0, 0), GeneratedRole.END).single()) shouldBe
                    segment("-20,-15,100", "20,-15,100")
                ends(edges(n, RegionEdge(0, 3), GeneratedRole.END).single()) shouldBe
                    segment("-20,15,100", "-20,-15,100")
                edges(n, corners, GeneratedRole.SIDE, expected = 4).size shouldBe 4
                OcctKernel.sweepRegion(profile, straight(100.0)).use { plain ->
                    plain.edges shouldBe n.shape.edges
                    plain.volume shouldBe (n.shape.volume plusOrMinus 1e-9)
                }
            }
        }

        "a bent sweep names the whole chain of edges of a corner and the end cap in the end plane".config(
            enabled = available,
        ) {
            val region = ProfileRegion(rectLoop(-5.0, -5.0, 5.0, 5.0))
            val path =
                SweepPath(
                    point(0.0, 0.0),
                    listOf(
                        PathSegment.Line(point(0.0, 10.0)),
                        quarter(20.0, 10.0),
                        PathSegment.Line(point(30.0, 30.0)),
                    ),
                )
            val sources = (0..3).map { RegionVertex(0, it) } + (0..3).map { RegionEdge(0, it) }
            OcctKernel.sweepRegionNamed(region, path, sources).use { n ->
                (0..3).forEach { edges(n, RegionVertex(0, it), GeneratedRole.SIDE).size shouldBe 3 }
                edges(n, (0..3).map { RegionVertex(0, it) }, GeneratedRole.SIDE, expected = 12).size shouldBe 12
                val end = edges(n, (0..3).map { RegionEdge(0, it) }, GeneratedRole.END, expected = 4)
                end.forEach { e ->
                    e.start.x shouldBe (30.0 plusOrMinus 1e-6)
                    e.end.x shouldBe (30.0 plusOrMinus 1e-6)
                }
                edges(n, (0..3).map { RegionEdge(0, it) }, GeneratedRole.START, expected = 4).forEach { e ->
                    e.start.z shouldBe (0.0 plusOrMinus 1e-6)
                    e.end.z shouldBe (0.0 plusOrMinus 1e-6)
                }
            }
        }

        "the corners of a hole are named too, and a circle profile has a START and an END edge".config(
            enabled = available,
        ) {
            val holed = ProfileRegion(rectLoop(-20.0, -15.0, 20.0, 15.0), listOf(rectLoop(-5.0, -5.0, 5.0, 5.0)))
            OcctKernel
                .sweepRegionNamed(
                    holed,
                    straight(100.0),
                    (0..3).map { RegionVertex(1, it) } + RegionEdge(1, 2),
                ).use { n ->
                    (0..3).forEach { edges(n, RegionVertex(1, it), GeneratedRole.SIDE).size shouldBe 1 }
                    edges(n, RegionEdge(1, 2), GeneratedRole.START).size shouldBe 1
                    edges(n, RegionEdge(1, 2), GeneratedRole.END).size shouldBe 1
                }
            val disc = ProfileRegion(ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(0.0, 0.0), 10.0))))
            OcctKernel.sweepRegionNamed(disc, straight(50.0), listOf(RegionEdge(0, 0))).use { n ->
                edges(n, RegionEdge(0, 0), GeneratedRole.START).single().length shouldBe (2 * PI * 10.0 plusOrMinus tol)
                edges(n, RegionEdge(0, 0), GeneratedRole.END).single().start.z shouldBe (50.0 plusOrMinus tol)
            }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.sweepRegionNamed(disc, straight(50.0), listOf(RegionVertex(0, 0)))
            }.message!! shouldContain "no corner"
        }

        "rounding the named corner edges of a sweep survives a parameter change and an undo".config(
            enabled = available,
        ) {
            val sequence =
                FeatureSequence(
                    listOf(
                        SweepRegionFeature(profile, straight(100.0)),
                        SelectedFilletFeature(0, GeneratedEdges(0, corners, GeneratedRole.SIDE, expected = 4), 2.0),
                    ),
                )
            val history = FeatureHistory(sequence)
            history.rebuild().use { it.final.volume shouldBe (120000.0 - fillet plusOrMinus tol) }
            history.update(0) {
                (it as SweepRegionFeature).copy(region = ProfileRegion(rectLoop(-30.0, -15.0, 30.0, 15.0)))
            }
            history.rebuild().use { it.final.volume shouldBe (180000.0 - fillet plusOrMinus tol) }
            history.update(0) { (it as SweepRegionFeature).copy(path = straight(60.0)) }
            history.rebuild().use {
                it.final.volume shouldBe
                    (108000.0 - 4.0 * (1.0 - PI / 4.0) * 4.0 * 60.0 plusOrMinus tol)
            }
            history.undo()
            history.undo()
            history.rebuild().use { it.final.volume shouldBe (120000.0 - fillet plusOrMinus tol) }
        }

        "a parameter change that changes the topology fails with the candidate list, not silently".config(
            enabled = available,
        ) {
            val history =
                FeatureHistory(
                    FeatureSequence(
                        listOf(
                            SweepRegionFeature(profile, straight(100.0)),
                            SelectedFilletFeature(0, GeneratedEdges(0, corners, GeneratedRole.SIDE, expected = 4), 2.0),
                        ),
                    ),
                )
            history.update(
                0,
            ) {
                (it as SweepRegionFeature).copy(
                    path =
                        SweepPath(
                            point(0.0, 0.0),
                            listOf(PathSegment.Line(point(0.0, 10.0)), quarter(60.0, 10.0)),
                        ),
                )
            }
            val failure = shouldThrow<FeatureRebuildException> { history.rebuild() }
            failure.featureIndex shouldBe 1
            val naming = failure.namingFailure!!
            naming.message!! shouldContain "expected 4"
            naming.candidates.size shouldBeGreaterThan 4
        }

        "a ruled loft between squares names the lateral edges and the caps".config(enabled = available) {
            val sections = listOf(square(10.0, 0.0), square(15.0, 40.0))
            val sources =
                (0..3).map { LoftVertex(0, it) } + (0..3).map { LoftEdge(1, it) } + (0..3).map { LoftEdge(0, it) }
            OcctKernel.loftNamed(sections, true, sources).use { n ->
                ends(edges(n, LoftVertex(0, 0), GeneratedRole.SIDE).single()) shouldBe
                    segment("-10,-10,0", "-15,-15,40")
                ends(edges(n, LoftVertex(0, 2), GeneratedRole.SIDE).single()) shouldBe segment("10,10,0", "15,15,40")
                ends(edges(n, LoftEdge(1, 0), GeneratedRole.END).single()) shouldBe segment("-15,-15,40", "15,-15,40")
                ends(edges(n, LoftEdge(0, 1), GeneratedRole.START).single()) shouldBe segment("10,-10,0", "10,10,0")
                shouldThrow<EdgeNamingException> { edges(n, LoftEdge(0, 0), GeneratedRole.END) }
                OcctKernel.loft(sections, true).use { plain ->
                    plain.edges shouldBe n.shape.edges
                    plain.volume shouldBe (n.shape.volume plusOrMinus 1e-9)
                }
            }
        }

        "rounding the named cap edges of a loft stays valid when the cap size changes".config(enabled = available) {
            val cap = (0..3).map { LoftEdge(1, it) }
            val history =
                FeatureHistory(
                    FeatureSequence(
                        listOf(
                            LoftFeature(listOf(square(10.0, 0.0), square(15.0, 40.0)), ruled = true),
                            SelectedFilletFeature(0, GeneratedEdges(0, cap, GeneratedRole.END, expected = 4), 2.0),
                        ),
                    ),
                )
            val frustum = 40.0 / 3.0 * (400.0 + 900.0 + 600.0)
            history.rebuild().use {
                it.final.topology.solids shouldBe 1
                it.final.volume shouldBeLessThan (frustum - 100.0)
                it.final.volume shouldBeGreaterThan (frustum - 150.0)
            }
            history.update(0) { (it as LoftFeature).copy(sections = listOf(square(10.0, 0.0), square(25.0, 40.0))) }
            history.rebuild().use { it.final.topology.solids shouldBe 1 }
            history.undo()
            history.rebuild().use { it.final.volume shouldBeLessThan (frustum - 100.0) }
        }

        "a smooth loft over three sections reports one edge per vertex, a ruled one the chain".config(
            enabled = available,
        ) {
            val sections = listOf(square(10.0, 0.0), square(15.0, 30.0), square(12.0, 60.0))
            val vertices = (0..2).map { LoftVertex(it, 0) }
            OcctKernel.loftNamed(sections, false, vertices).use { n ->
                val sets = vertices.map { v -> OcctKernel.generatedEdges(n, listOf(v), GeneratedRole.SIDE) }
                sets.forEach { it.size shouldBe 1 }
                sets.toSet().size shouldBe 1
                OcctKernel.generatedEdges(n, vertices, GeneratedRole.SIDE, expected = 1) shouldBe sets.first()
            }
            OcctKernel.loftNamed(sections, true, vertices).use { n ->
                val sets = vertices.map { v -> OcctKernel.generatedEdges(n, listOf(v), GeneratedRole.SIDE) }
                sets.forEach { it.size shouldBe 2 }
                sets.toSet().size shouldBe 1
            }
        }

        "a loft between sections of different segment counts reports split cap edges".config(enabled = available) {
            val sections = listOf(square(10.0, 0.0), triangle(40.0))
            val sources =
                (0..3).map { LoftVertex(0, it) } + (0..3).map { LoftEdge(0, it) } + (0..2).map { LoftEdge(1, it) }
            OcctKernel.loftNamed(sections, true, sources).use { n ->
                (0..3).forEach { edges(n, LoftVertex(0, it), GeneratedRole.SIDE).size shouldBe 1 }
                // The edges of the square that OCCT had to split at the triangle's corners have several images.
                val start = (0..3).map { edges(n, LoftEdge(0, it), GeneratedRole.START) }
                start.forEach { images -> images.all { e -> e.start.z == 0.0 && e.end.z == 0.0 } shouldBe true }
                (start.sumOf { it.size } > 4) shouldBe true
                val end = (0..2).map { edges(n, LoftEdge(1, it), GeneratedRole.END) }
                end.forEach { images -> images.all { e -> e.start.z == 40.0 && e.end.z == 40.0 } shouldBe true }
                (end.sumOf { it.size } > 3) shouldBe true
                // Together the images are exactly the edges of the cap.
                start
                    .flatten()
                    .map { it.index }
                    .toSet()
                    .size shouldBe start.sumOf { it.size }
            }
        }

        "wrong arguments are argument errors and a wrong expected count is a naming error".config(enabled = available) {
            shouldThrow<IllegalArgumentException> {
                OcctKernel.sweepRegionNamed(profile, straight(10.0), listOf(PointAt(100.0, 100.0)))
            }.message!! shouldContain "matches no vertex"
            shouldThrow<IllegalArgumentException> {
                OcctKernel.loftNamed(
                    listOf(square(1.0, 0.0), square(2.0, 5.0), square(1.0, 10.0)),
                    true,
                    listOf(LoftEdge(1, 0)),
                )
            }.message!! shouldContain "first (0) and the last"
            shouldThrow<IllegalArgumentException> {
                OcctKernel.loftNamed(listOf(square(1.0, 0.0), square(2.0, 5.0)), true, listOf(RegionVertex(0, 0)))
            }.message!! shouldContain "loft"
            OcctKernel.sweepRegionNamed(profile, straight(10.0), corners).use { n ->
                shouldThrow<EdgeNamingException> {
                    edges(
                        n,
                        corners,
                        GeneratedRole.SIDE,
                        expected = 3,
                    )
                }.message!! shouldContain
                    "expected 3"
                shouldThrow<IllegalArgumentException> { edges(n, corners, GeneratedRole.START) }
            }
        }

        "failing named builds leave no native shape behind".config(enabled = available) {
            System.gc()
            val before = OcctBridge.nativeLiveShapeCount()
            repeat(50) {
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.sweepRegionNamed(profile, straight(10.0), listOf(PointAt(100.0, 100.0)))
                }
                // A built loft whose requested role does not fit is an argument error and must not leak either.
                shouldThrow<IllegalArgumentException> {
                    OcctKernel
                        .loftNamed(
                            listOf(square(1.0, 0.0), square(2.0, 5.0)),
                            true,
                            listOf(LoftVertex(1, 0)),
                        ).use { n ->
                            OcctKernel.generatedEdges(n, listOf(LoftVertex(1, 0)), GeneratedRole.START)
                        }
                }
            }
            System.gc()
            OcctBridge.nativeLiveShapeCount() shouldBeLessThanOrEqual before + NAMING_LEAK_SLACK
        }

        "hostile native arguments are argument errors and register nothing".config(enabled = available) {
            fun encode(loops: List<ProfileLoop>): DoubleArray {
                val data = DoubleArray(loops.size * 24)
                var s = 0
                loops.forEach { loop ->
                    loop.segments.forEach { seg ->
                        val line = seg as ProfileSegment.Line
                        doubleArrayOf(
                            line.start.x,
                            line.start.y,
                            line.end.x,
                            line.end.y,
                            0.0,
                            0.0,
                        ).copyInto(data, s * 6)
                        s++
                    }
                }
                return data
            }
            val sizes = intArrayOf(4, 4)
            val kinds = IntArray(8)
            val data = encode(listOf(rectLoop(-10.0, -10.0, 10.0, 10.0), rectLoop(-15.0, -15.0, 15.0, 15.0)))
            val threeData =
                encode(
                    listOf(
                        rectLoop(-10.0, -10.0, 10.0, 10.0),
                        rectLoop(-12.0, -12.0, 12.0, 12.0),
                        rectLoop(-15.0, -15.0, 15.0, 15.0),
                    ),
                )
            val zs = doubleArrayOf(0.0, 40.0)
            val before = OcctBridge.nativeLiveShapeCount()

            fun call(
                vertexQuery: DoubleArray,
                segQuery: DoubleArray = DoubleArray(0),
                holder: Array<IntArray?> = arrayOfNulls(1),
            ) = OcctBridge.nativeLoftNamed(sizes, kinds, data, zs, true, vertexQuery, segQuery, holder)
            shouldThrow<IllegalArgumentException> { call(DoubleArray(0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(0.0, 1.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(2.0, -10.0, -10.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(-1.0, -10.0, -10.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(0.5, -10.0, -10.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(Double.NaN, -10.0, -10.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(0.0, Double.NaN, -10.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(0.0, Double.POSITIVE_INFINITY, -10.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(0.0, 1e12, -10.0)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(0.0, 99.0, 99.0)) }
            shouldThrow<IllegalArgumentException> { call(DoubleArray(0), DoubleArray(6)) }
            shouldThrow<IllegalArgumentException> {
                call(DoubleArray(0), doubleArrayOf(0.0, -10.0, -10.0, 10.0, -10.0, 0.0, Double.NaN))
            }
            shouldThrow<IllegalArgumentException> { call(DoubleArray(3 * 1025)) }
            shouldThrow<IllegalArgumentException> { call(doubleArrayOf(0.0, -10.0, -10.0), holder = arrayOfNulls(0)) }
            // An inner section has no START / END images.
            shouldThrow<IllegalArgumentException> {
                OcctBridge.nativeLoftNamed(
                    intArrayOf(4, 4, 4),
                    IntArray(12),
                    threeData,
                    doubleArrayOf(0.0, 5.0, 10.0),
                    true,
                    DoubleArray(0),
                    doubleArrayOf(1.0, -10.0, -10.0, 10.0, -10.0, 0.0, 0.0),
                    arrayOfNulls(1),
                )
            }
            shouldThrow<IllegalArgumentException> {
                OcctBridge.nativeSweepRegionNamed(
                    intArrayOf(4),
                    IntArray(4),
                    data.copyOf(24),
                    doubleArrayOf(0.0, 0.0, 0.0),
                    intArrayOf(0),
                    doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 20.0),
                    DoubleArray(0),
                    DoubleArray(0),
                    arrayOfNulls(1),
                )
            }
            OcctBridge.nativeLiveShapeCount() shouldBe before
        }

        "sweepRegionNamed fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.sweepRegionNamed(profile, straight(10.0), corners)
            }
        }

        "loftNamed fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.loftNamed(listOf(square(1.0, 0.0), square(2.0, 5.0)), true, listOf(LoftVertex(0, 0)))
            }
        }
    })
