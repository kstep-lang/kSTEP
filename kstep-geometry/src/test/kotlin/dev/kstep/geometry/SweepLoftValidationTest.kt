package dev.kstep.geometry

import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.LoftFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.SweepRegionFeature
import dev.kstep.geometry.feature.referencedIndices
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.sqrt

/** ADR-0108: the pure-Kotlin sweep and loft rules; none of these needs OCCT. */
class SweepLoftValidationTest :
    StringSpec({
        fun p(
            x: Double,
            z: Double,
            y: Double = 0.0,
        ) = Point3(x, y, z)

        fun circle(
            r: Double,
            x: Double = 0.0,
        ) = ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(x, 0.0), r)))

        fun polygon(
            n: Int,
            r: Double,
        ): ProfileLoop {
            val points =
                (0 until n).map {
                    ProfilePoint(r * kotlin.math.cos(2 * PI * it / n), r * kotlin.math.sin(2 * PI * it / n))
                }
            return ProfileLoop(points.indices.map { ProfileSegment.Line(points[it], points[(it + 1) % n]) })
        }

        val profile = ProfileRegion(circle(2.0))
        val origin = p(0.0, 0.0)

        fun line(
            x: Double,
            z: Double,
            y: Double = 0.0,
        ) = PathSegment.Line(p(x, z, y))

        fun quarter(
            r: Double,
            z0: Double = 0.0,
        ) = PathSegment.Arc(p(r * (1 - sqrt(0.5)), z0 + r * sqrt(0.5)), p(r, z0 + r))

        fun path(vararg segments: PathSegment) = SweepPath(origin, segments.toList())

        fun rejectSweep(
            text: String,
            sweepPath: SweepPath,
            region: ProfileRegion = profile,
        ) {
            shouldThrow<IllegalArgumentException> { OcctKernel.sweepRegion(region, sweepPath) }.message!! shouldContain
                text
        }

        fun rejectLoft(
            text: String,
            sections: List<LoftSection>,
        ) {
            shouldThrow<IllegalArgumentException> { OcctKernel.loft(sections) }.message!! shouldContain text
        }

        "valid paths pass and have their analytic length" {
            val bent = path(line(0.0, 10.0), quarter(20.0, 10.0), line(30.0, 30.0))
            SweepLoftValidation.validateSweep(profile, bent)
            bent.length() shouldBe (20.0 + 10.0 * PI plusOrMinus 1e-9)
        }

        "non-finite and out-of-range path coordinates are rejected" {
            rejectSweep("finite", path(line(Double.NaN, 1.0)))
            rejectSweep("finite", path(line(0.0, Double.POSITIVE_INFINITY)))
            rejectSweep("within", path(line(0.0, 2e7)))
            rejectSweep("finite", SweepPath(p(Double.NaN, 0.0), listOf(line(0.0, 1.0))))
        }

        "segment count, start and tangent rules" {
            rejectSweep("between 1 and 64", SweepPath(origin, emptyList()))
            rejectSweep("between 1 and 64", SweepPath(origin, List(65) { line(0.0, it + 1.0) }))
            rejectSweep("z = 0", SweepPath(p(0.0, 1.0), listOf(line(0.0, 5.0))))
            rejectSweep("tangent +Z", path(line(1.0, 10.0)))
            rejectSweep("tangent +Z", path(line(0.0, -10.0)))
        }

        "corners, reversals, non-planar paths and degenerate segments are rejected" {
            rejectSweep("corner", path(line(0.0, 10.0), line(5.0, 15.0)))
            rejectSweep("corner", path(line(0.0, 10.0), line(0.0, 5.0)))
            val s = sqrt(0.5)
            val sideways = PathSegment.Arc(Point3(20.0 + 20.0 * s, 20.0 * (1 - s), 30.0), Point3(40.0, 20.0, 30.0))
            rejectSweep("plane", path(line(0.0, 10.0), quarter(20.0, 10.0), sideways))
            rejectSweep("at least", path(line(0.0, 1e-4)))
            rejectSweep("collinear", path(PathSegment.Arc(p(0.0, 5.0), p(0.0, 10.0))))
        }

        "a path in a plane that is not XZ is accepted, one leaving its plane is not" {
            val s = sqrt(0.5)

            fun bend(
                ux: Double,
                uy: Double,
                z0: Double,
            ) = PathSegment.Arc(
                Point3(20.0 * (1 - s) * ux, 20.0 * (1 - s) * uy, z0 + 20.0 * s),
                Point3(20.0 * ux, 20.0 * uy, z0 + 20.0),
            )
            SweepLoftValidation.validateSweep(profile, path(bend(0.6, 0.8, 0.0)))
            val sideways =
                PathSegment.Arc(
                    Point3(20.0 + 20.0 * s, 20.0 * (1 - s), 20.0),
                    Point3(40.0, 20.0, 20.0),
                )
            rejectSweep("plane", path(bend(1.0, 0.0, 0.0), sideways))
        }

        "tight bends, self approach, slenderness and the face product are rejected" {
            rejectSweep("bends too tightly", path(quarter(2.0)))
            SweepLoftValidation.validateSweep(profile, path(quarter(2.0 * OcctKernel.SWEEP_BEND_CLEARANCE)))
            val loop =
                path(
                    line(0.0, 10.0),
                    PathSegment.Arc(p(5.0 + 5.0 * sqrt(0.5), 10.0 + 5.0 * sqrt(0.5)), p(5.0, 5.0)),
                    line(-5.0, 5.0),
                )
            rejectSweep("too close to itself", loop, ProfileRegion(circle(1.0)))
            rejectSweep("too slender", path(line(0.0, 2001.0)))
            SweepLoftValidation.validateSweep(profile, path(line(0.0, 2000.0)))
            val many = SweepPath(origin, List(9) { line(0.0, it + 1.0) })
            rejectSweep("at most 256", many, ProfileRegion(polygon(32, 2.0)))
        }

        "profiles with features that would crash OCCT are rejected" {
            val straight = path(line(0.0, 10.0))
            rejectSweep("smaller than", straight, ProfileRegion(circle(10.0), listOf(circle(1e-5))))
            val a = ProfilePoint(0.0, 0.0)
            val b = ProfilePoint(10.0, 0.0)
            val c = ProfilePoint(10.0, 1e-5)
            val sliver =
                ProfileLoop(listOf(ProfileSegment.Line(a, b), ProfileSegment.Line(b, c), ProfileSegment.Line(c, a)))
            rejectSweep("smaller than", straight, ProfileRegion(sliver))
            val flat = ProfilePoint(5.0, 1e-5)
            val thin =
                ProfileLoop(
                    listOf(ProfileSegment.Line(a, b), ProfileSegment.Line(b, flat), ProfileSegment.Line(flat, a)),
                )
            rejectSweep("thinner than", straight, ProfileRegion(thin))
        }

        "loft section rules" {
            val a = LoftSection(circle(5.0), 0.0)
            rejectLoft("between 2 and 16", listOf(a))
            rejectLoft("between 2 and 16", List(17) { LoftSection(circle(5.0), it.toDouble()) })
            rejectLoft("must increase", listOf(a, a))
            rejectLoft("must increase", listOf(a, LoftSection(circle(5.0), -1.0)))
            rejectLoft("finite", listOf(a, LoftSection(circle(5.0), Double.NaN)))
            rejectLoft("section 1", listOf(a, LoftSection(ProfileLoop(emptyList()), 1.0)))
            rejectLoft(
                "at most 256 segments",
                listOf(LoftSection(polygon(200, 5.0), 0.0), LoftSection(polygon(57, 5.0), 1.0)),
            )
            rejectLoft(
                "lateral faces",
                listOf(100, 100, 50).mapIndexed {
                    i,
                    n,
                    ->
                    LoftSection(polygon(n, 5.0), i * 1.0)
                },
            )
            rejectLoft("too slender", listOf(a, LoftSection(circle(5.0), 10_001.0)))
            rejectLoft("factor", listOf(LoftSection(circle(0.002), 0.0), LoftSection(circle(2.5), 1.0)))
        }

        "sweep and loft features are roots without operands" {
            val sweep = SweepRegionFeature(profile, path(line(0.0, 10.0)))
            val loft = LoftFeature(listOf(LoftSection(circle(1.0), 0.0), LoftSection(circle(1.0), 1.0)))
            sweep.referencedIndices() shouldBe emptyList()
            loft.referencedIndices() shouldBe emptyList()
            // Since ADR-0129 they are generators: a reference that names nothing they have is refused structurally.
            listOf(sweep to "profile sources", loft to "cannot be named by").forEach { (root, fragment) ->
                val consumer = SelectedFilletFeature(0, GeneratedEdges(0, listOf(BlendedEdges)), 0.1)
                shouldThrow<IllegalArgumentException> {
                    dev.kstep.geometry.feature.FeatureRebuilder
                        .validateStructure(FeatureSequence(listOf(root, consumer)))
                }.message!! shouldContain fragment
            }
        }
    })
