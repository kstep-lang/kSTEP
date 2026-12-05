package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.geometry.LoftSection
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.PathSegment
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.LoftFeature
import dev.kstep.geometry.feature.SweepRegionFeature
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.Point3
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.sketch.SketchOperation
import dev.kstep.sketch.sketch
import dev.kstep.sketch.sketchFeature
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Welle G2 (ADR-0108): sweep and loft against a real OCCT, volumes from closed forms. */
class OcctSweepLoftTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val both = available && PlaneGcsSolver.availability() is PlaneGcsAvailability.Available
        val tol = 1e-5

        fun roundTrip(shape: OcctShape) {
            val file = Files.createTempFile("kstep-g2", ".step")
            try {
                shape.writeStepFile(file)
                val bytes = Files.readAllBytes(file)
                String(bytes) shouldContain "MANIFOLD_SOLID_BREP"
                OcctKernel.readStep(bytes).use { doc ->
                    val node = doc.nodes.single { it.kind == XcafNodeKind.PART }
                    doc.partShape(node.index).use { back ->
                        back.topology.solids shouldBe 1
                        back.volume shouldBe (shape.volume plusOrMinus shape.volume * 1e-5)
                    }
                }
            } finally {
                Files.deleteIfExists(file)
            }
        }

        fun meshes(shape: OcctShape) {
            val mesh = shape.triangulate()
            (mesh.coordinates.size / 9) shouldBeGreaterThan 0
            (mesh.coordinates.size / 9) shouldBeLessThanOrEqual OcctKernel.MAX_TRIANGLES
            mesh.coordinates.all { it.isFinite() } shouldBe true
        }

        fun circle(
            r: Double,
            x: Double = 0.0,
        ) = ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(x, 0.0), r)))

        fun rect(
            x0: Double,
            y0: Double,
            x1: Double,
            y1: Double,
        ): ProfileLoop {
            val p = listOf(ProfilePoint(x0, y0), ProfilePoint(x1, y0), ProfilePoint(x1, y1), ProfilePoint(x0, y1))
            return ProfileLoop(p.indices.map { ProfileSegment.Line(p[it], p[(it + 1) % 4]) })
        }

        fun square(a: Double) = rect(-a / 2, -a / 2, a / 2, a / 2)

        fun point(
            x: Double,
            z: Double,
        ) = Point3(x, 0.0, z)

        fun quarter(
            r: Double,
            z0: Double,
        ) = PathSegment.Arc(point(r * (1 - sqrt(0.5)), z0 + r * sqrt(0.5)), point(r, z0 + r))

        fun straight(h: Double) = SweepPath(point(0.0, 0.0), listOf(PathSegment.Line(point(0.0, h))))

        fun volumeOf(
            shape: OcctShape,
            expected: Double,
            tolerance: Double = tol,
        ) = shape.use {
            it.topology.solids shouldBe 1
            it.volume shouldBe (expected plusOrMinus tolerance)
        }

        "a straight sweep of a rectangle, with and without a hole, is a prism".config(enabled = available) {
            val outer = rect(-5.0, -10.0, 5.0, 10.0)
            volumeOf(OcctKernel.sweepRegion(ProfileRegion(outer), straight(30.0)), 6000.0)
            OcctKernel.sweepRegion(ProfileRegion(outer, listOf(circle(2.0))), straight(30.0)).use {
                it.volume shouldBe ((200.0 - 4.0 * PI) * 30.0 plusOrMinus tol)
                roundTrip(it)
                meshes(it)
            }
        }

        "a circle swept along a quarter arc, also with straight legs, follows Pappus".config(enabled = available) {
            val profile = ProfileRegion(circle(2.0))
            volumeOf(
                OcctKernel.sweepRegion(profile, SweepPath(point(0.0, 0.0), listOf(quarter(20.0, 0.0)))),
                PI * 4.0 * (PI * 10.0),
                1e-3,
            )
            val bent =
                SweepPath(
                    point(0.0, 0.0),
                    listOf(
                        PathSegment.Line(point(0.0, 10.0)),
                        quarter(20.0, 10.0),
                        PathSegment.Line(point(30.0, 30.0)),
                    ),
                )
            OcctKernel.sweepRegion(profile, bent).use {
                it.topology.solids shouldBe 1
                it.volume shouldBe (PI * 4.0 * (20.0 + 10.0 * PI) plusOrMinus 1e-3)
                roundTrip(it)
                meshes(it)
            }
        }

        "the profile moves rigidly: an off-centre profile bending towards +X uses the inner radius".config(
            enabled = available,
        ) {
            val profile = ProfileRegion(rect(2.0, -1.0, 4.0, 1.0))
            volumeOf(
                OcctKernel.sweepRegion(profile, SweepPath(point(0.0, 0.0), listOf(quarter(20.0, 0.0)))),
                4.0 * (PI / 2.0) * 17.0,
                1e-3,
            )
        }

        "ruled lofts match the prism, pyramid frustum and cone frustum formulas".config(enabled = available) {
            volumeOf(
                OcctKernel.loft(listOf(LoftSection(square(10.0), 0.0), LoftSection(square(10.0), 20.0)), ruled = true),
                2000.0,
            )
            OcctKernel
                .loft(listOf(LoftSection(square(10.0), 0.0), LoftSection(square(6.0), 12.0)), ruled = true)
                .use {
                    it.volume shouldBe (12.0 / 3.0 * (100.0 + 60.0 + 36.0) plusOrMinus tol)
                    roundTrip(it)
                    meshes(it)
                }
            volumeOf(
                OcctKernel.loft(listOf(LoftSection(circle(10.0), 0.0), LoftSection(circle(5.0), 12.0)), ruled = true),
                PI * 12.0 / 3.0 * (100.0 + 50.0 + 25.0),
                1e-3,
            )
        }

        "smooth lofts through circles give a cylinder and a frustum".config(enabled = available) {
            OcctKernel.loft(List(3) { LoftSection(circle(5.0), it * 10.0) }).use {
                it.volume shouldBe (500.0 * PI plusOrMinus 500.0 * PI * 1e-4)
                roundTrip(it)
                meshes(it)
            }
            volumeOf(
                OcctKernel.loft(
                    listOf(
                        LoftSection(circle(10.0), 0.0),
                        LoftSection(circle(7.5), 10.0),
                        LoftSection(circle(5.0), 20.0),
                    ),
                ),
                PI * 20.0 / 3.0 * 175.0,
                1.0,
            )
        }

        "lofts between different segment counts are valid solids between the bounding prisms".config(
            enabled = available,
        ) {
            listOf(true, false).forEach { ruled ->
                OcctKernel
                    .loft(listOf(LoftSection(circle(10.0), 0.0), LoftSection(square(10.0), 20.0)), ruled)
                    .use {
                        it.topology.solids shouldBe 1
                        it.volume shouldBeGreaterThan 2000.0
                        it.volume shouldBeLessThan 2000.0 * PI
                        meshes(it)
                    }
            }
        }

        "sweep and loft results can be filleted and cut".config(enabled = available) {
            OcctKernel.sweepRegion(ProfileRegion(square(10.0)), straight(30.0)).use { prism ->
                OcctKernel.fillet(prism, Edges.parallelTo(Direction3.Z), 1.0).use {
                    it.volume shouldBeLessThan prism.volume
                    it.topology.solids shouldBe 1
                }
                OcctKernel.makeBox(2.0, 2.0, 40.0).use { box ->
                    OcctKernel.cut(prism, box).use { it.volume shouldBeLessThan prism.volume }
                }
            }
        }

        "sweep and loft features rebuild, change and undo".config(enabled = available) {
            val history = FeatureHistory()
            history.add(SweepRegionFeature(ProfileRegion(circle(2.0)), straight(10.0)))
            history.add(LoftFeature(listOf(LoftSection(circle(2.0), 0.0), LoftSection(circle(2.0), 5.0)), true))
            history.rebuild().use { it.final.volume shouldBe (20.0 * PI plusOrMinus 1e-3) }
            history.update(1) {
                (it as LoftFeature).copy(sections = listOf(it.sections[0], LoftSection(circle(2.0), 8.0)))
            }
            history.rebuild().use { it.final.volume shouldBe (32.0 * PI plusOrMinus 1e-3) }
            history.undo()
            history.rebuild().use { it.final.volume shouldBe (20.0 * PI plusOrMinus 1e-3) }
            history.redo()
            history.remove(1)
            history.rebuild().use { it.final.volume shouldBe (40.0 * PI plusOrMinus 1e-3) }
        }

        "sketches sweep, loft and replay through the history".config(enabled = both) {
            val solved =
                sketch {
                    rectangle(0.0, 0.0, 4.0, 2.0)
                }.solve()
            val path = SweepPath(point(0.0, 0.0), listOf(PathSegment.Line(point(0.0, 10.0))))
            volumeOf(solved.sweep(path), 80.0)
            FeatureRebuilder.rebuild(FeatureSequence(listOf(solved.sweepFeature(path)))).use {
                it.final.volume shouldBe (80.0 plusOrMinus tol)
            }
            volumeOf(OcctKernel.loft(listOf(solved.toLoftSection(0.0), solved.toLoftSection(5.0)), true), 40.0)
            val feature =
                sketchFeature(emptyMap(), SketchOperation.Sweep(path)) { rectangle(0.0, 0.0, 4.0, 2.0) }
            feature.supportsGeneratedNaming shouldBe false
            FeatureRebuilder.rebuild(FeatureSequence(listOf(feature))).use {
                it.final.volume shouldBe (80.0 plusOrMinus tol)
            }
        }

        "failing builds register no native shape".config(enabled = available) {
            val before = OcctBridge.nativeLiveShapeCount()
            val wave = List(16) { LoftSection(circle(if (it % 2 == 0) 1.0 else 100.0), it.toDouble()) }
            repeat(5) {
                shouldThrow<IllegalArgumentException> { OcctKernel.loft(wave) }.message!! shouldContain
                    "intersects itself"
            }
            OcctBridge.nativeLiveShapeCount() shouldBe before
        }

        "inputs exactly at the limits build and mesh".config(enabled = available) {
            val start = System.nanoTime()
            OcctKernel.sweepRegion(ProfileRegion(circle(1.0)), straight(1000.0)).use { meshes(it) }
            val tight = 2.0 * OcctKernel.SWEEP_BEND_CLEARANCE
            OcctKernel
                .sweepRegion(ProfileRegion(circle(2.0)), SweepPath(point(0.0, 0.0), listOf(quarter(tight, 0.0))))
                .use { meshes(it) }
            val gon =
                (0 until 32).map { ProfilePoint(cos(2 * PI * it / 32), sin(2 * PI * it / 32)) }
            val loop = ProfileLoop(gon.indices.map { ProfileSegment.Line(gon[it], gon[(it + 1) % 32]) })
            val legs = SweepPath(point(0.0, 0.0), List(8) { PathSegment.Line(point(0.0, it + 1.0)) })
            OcctKernel.sweepRegion(ProfileRegion(loop), legs).use { meshes(it) }
            OcctKernel
                .loft(List(OcctKernel.MAX_LOFT_SECTIONS) { LoftSection(circle(5.0), it * 1.0) }, ruled = true)
                .use { meshes(it) }
            OcctKernel
                .loft(List(5) { LoftSection(rect(-5.0, -5.0, 5.0, 5.0 + it), it * 2.0) })
                .use { meshes(it) }
            OcctKernel
                .loft(listOf(LoftSection(circle(1e-3), 0.0), LoftSection(circle(1.0), 1e-3)), ruled = true)
                .use { meshes(it) }
            OcctKernel
                .sweepRegion(ProfileRegion(circle(1e-3)), straight(1.0))
                .use { meshes(it) }
            // Generous bound for slow CI runners; the measured total is a few seconds.
            ((System.nanoTime() - start) / 1_000_000_000L < 60L) shouldBe true
        }

        "a script uses sweepRegion and loft without explicit imports".config(enabled = available) {
            val outcome =
                KStepScriptHost.eval(
                    """
                    val loop = ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(0.0, 0.0), 1.0)))
                    val path = SweepPath(Point3(0.0, 0.0, 0.0), listOf(PathSegment.Line(Point3(0.0, 0.0, 5.0))))
                    OcctKernel.sweepRegion(ProfileRegion(loop), path).use { check(it.topology.solids == 1) }
                    OcctKernel.loft(listOf(LoftSection(loop, 0.0), LoftSection(loop, 5.0))).use {
                        val file = java.nio.file.Files.createTempFile("kstep-g2", ".step")
                        it.writeStepFile(file)
                        java.nio.file.Files.delete(file)
                    }
                    """.trimIndent(),
                )
            // The script ends without a stepFile block: NoModelProduced means it compiled and ran through.
            outcome.shouldBeInstanceOf<KStepScriptOutcome.NoModelProduced>()
        }

        "sweepRegion fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> { OcctKernel.sweepRegion(ProfileRegion(circle(1.0)), straight(1.0)) }
        }

        "loft fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.loft(listOf(LoftSection(circle(1.0), 0.0), LoftSection(circle(1.0), 1.0)))
            }
        }
    })
