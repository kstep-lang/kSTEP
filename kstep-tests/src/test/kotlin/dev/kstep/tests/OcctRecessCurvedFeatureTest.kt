package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.EdgeFate
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Faces
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.time.Duration.Companion.seconds

/**
 * Welle L9 (ADR-0140): recess of cylindrical, conical, spherical and toroidal faces, convex and concave. Volumes are the closed
 * forms of the spike (RCC/RCN/RCS cases); the offset moves the surface by `d` along its normal, so a cone of
 * semi-angle a changes its radius by d / cos(a). The class name carries `Occt`.
 */
class OcctRecessCurvedFeatureTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds
        val tol = 1e-5

        fun bored(through: Boolean): OcctShape =
            OcctKernel.makeBox(40.0, 40.0, 20.0).use { box ->
                (
                    if (through) {
                        OcctKernel.makeCylinder(
                            5.0,
                            30.0,
                            20.0,
                            20.0,
                            -5.0,
                        )
                    } else {
                        OcctKernel.makeCylinder(5.0, 12.0, 20.0, 20.0, 8.0)
                    }
                ).use { OcctKernel.boolean(BooleanOperation.CUT, box, it) }
            }

        fun frustum(
            r1: Double,
            r2: Double,
            h: Double,
        ) = PI * h / 3.0 * (r1 * r1 + r1 * r2 + r2 * r2)

        fun curved(s: OcctShape) = s.faces.filter { it.kind != FaceKind.PLANE }.map { it.index }

        fun sameTopology(
            a: OcctShape,
            b: OcctShape,
        ) {
            b.topology.faces shouldBe a.topology.faces
            b.topology.edges shouldBe a.topology.edges
            b.topology.vertices shouldBe a.topology.vertices
        }

        fun capsule(): OcctShape =
            OcctKernel.makeCylinder(5.0, 20.0).use { c ->
                OcctKernel.makeSphere(5.0, 0.0, 0.0, 20.0).use { OcctKernel.boolean(BooleanOperation.UNION, c, it) }
            }

        fun roundedBox(): OcctShape =
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val vertical =
                    b.edges
                        .filter {
                            it.kind == EdgeKind.LINE &&
                                it.direction != null &&
                                abs(
                                    it.direction!!.z,
                                ) > 0.99
                        }.map { it.index }
                OcctKernel.fillet(b, vertical, 5.0)
            }

        "a convex cylinder mantle shrinks by the depth, alone and with its lid (spike RCC1, RCC2)".config(
            enabled = occt,
            timeout = limit,
        ) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == FaceKind.CYLINDER }.index
                OcctKernel.recess(c, listOf(mantle), 2.0).use {
                    it.volume shouldBe (4021.2386 plusOrMinus 1e-4)
                    it.volume shouldBe (PI * 64.0 * 20.0 plusOrMinus tol)
                    sameTopology(c, it)
                }
                val lid = c.faces.single { it.normal != null && it.normal!!.z > 0.9 }.index
                OcctKernel.recess(c, listOf(mantle, lid), 2.0).use {
                    it.volume shouldBe
                        (PI * 64.0 * 18.0 plusOrMinus tol)
                }
            }
        }

        "a bore grows by the depth: through bore and blind bore (spike RCC3, RCC4)".config(
            enabled = occt,
            timeout = limit,
        ) {
            bored(true).use { b ->
                OcctKernel.recess(b, curved(b), 2.0).use {
                    it.volume shouldBe (40.0 * 40.0 * 20.0 - PI * 49.0 * 20.0 plusOrMinus tol)
                    sameTopology(b, it)
                }
            }
            bored(false).use { b ->
                OcctKernel.recess(b, curved(b), 2.0).use {
                    it.volume shouldBe
                        (32000.0 - PI * 49.0 * 12.0 plusOrMinus tol)
                }
            }
        }

        "a filleted box needs its whole tangent chain, then recesses sides and roundings (spike RCC5)".config(
            enabled = occt,
            timeout = limit,
        ) {
            roundedBox().use { b ->
                val roundings = curved(b)
                roundings.size shouldBe 4
                val sides = b.faces.filter { it.normal != null && abs(it.normal!!.z) < 0.1 }.map { it.index }
                // one rounding alone: its tangent sides are missing, and are named
                val alone = shouldThrow<IllegalArgumentException> { OcctKernel.recess(b, listOf(roundings[0]), 2.0) }
                alone.message!! shouldContain "tangent chain"
                alone.message!! shouldContain "missing faces"
                // all roundings but no sides
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(b, roundings, 2.0) }.message!! shouldContain
                    "tangent chain"
                OcctKernel.recess(b, roundings + sides, 2.0).use {
                    it.volume shouldBe (((36.0 * 26.0) - (4.0 - PI) * 9.0) * 20.0 plusOrMinus tol)
                    sameTopology(b, it)
                }
            }
        }

        "a conical frustum shrinks by depth / cos(semi-angle) (spike RCN1)".config(enabled = occt, timeout = limit) {
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == FaceKind.OTHER }.index
                val delta = 1.0 / cos(atan(0.25))
                OcctKernel.recess(c, listOf(mantle), 1.0).use {
                    it.volume shouldBe (frustum(10.0 - delta, 5.0 - delta, 20.0) plusOrMinus tol)
                    sameTopology(c, it)
                }
            }
        }

        "a countersink (concave cone) widens by depth / cos(semi-angle) (spike RCN3)".config(
            enabled = occt,
            timeout = limit,
        ) {
            OcctKernel.makeBox(40.0, 40.0, 20.0).use { box ->
                OcctKernel.makeCone(3.0, 8.0, 22.0, 20.0, 20.0, -1.0).use { cone ->
                    OcctKernel.boolean(BooleanOperation.CUT, box, cone).use { sink ->
                        val delta = 1.0 / cos(atan(5.0 / 22.0))
                        val ra = 3.0 + 5.0 / 22.0 + delta
                        val rb = 3.0 + 21.0 * 5.0 / 22.0 + delta
                        OcctKernel.recess(sink, curved(sink), 1.0).use {
                            it.volume shouldBe (32000.0 - frustum(ra, rb, 20.0) plusOrMinus 1e-4)
                            sameTopology(sink, it)
                        }
                    }
                }
            }
        }

        "a ball shrinks and a dimple deepens by the depth (spike RCS1, RCS3)".config(enabled = occt, timeout = limit) {
            OcctKernel.makeSphere(10.0).use { s ->
                OcctKernel.recess(s, curved(s), 2.0).use { it.volume shouldBe (4.0 / 3.0 * PI * 512.0 plusOrMinus tol) }
            }
            OcctKernel.makeBox(40.0, 40.0, 20.0).use { box ->
                OcctKernel.makeSphere(8.0, 20.0, 20.0, 20.0).use { ball ->
                    OcctKernel.boolean(BooleanOperation.CUT, box, ball).use { dimple ->
                        OcctKernel.recess(dimple, curved(dimple), 1.0).use {
                            it.volume shouldBe (32000.0 - 2.0 / 3.0 * PI * 729.0 plusOrMinus 1e-4)
                            sameTopology(dimple, it)
                        }
                    }
                }
            }
        }

        "a capsule needs sphere and cylinder together (spike RCS2)".config(enabled = occt, timeout = limit) {
            capsule().use { c ->
                val sphere = c.faces.single { it.kind == FaceKind.OTHER }.index
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(c, listOf(sphere), 1.0) }
                    .message!! shouldContain "tangent chain"
                OcctKernel.recess(c, curved(c), 1.0).use {
                    it.volume shouldBe (PI * 16.0 * 20.0 + 2.0 / 3.0 * PI * 64.0 plusOrMinus tol)
                }
            }
        }

        "collapsing and apex cases are refused before OCCT sees them".config(enabled = occt, timeout = limit) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == FaceKind.CYLINDER }.index
                for (depth in listOf(9.999, 10.0, 11.0)) {
                    shouldThrow<IllegalArgumentException> {
                        OcctKernel.recess(
                            c,
                            listOf(mantle),
                            depth,
                        )
                    }.message!! shouldContain
                        "collapse"
                }
                OcctKernel.recess(c, listOf(mantle), 9.9).use { it.volume shouldBe (PI * 0.01 * 20.0 plusOrMinus tol) }
            }
            OcctKernel.makeCone(10.0, 5.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == FaceKind.OTHER }.index
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.recess(
                        c,
                        listOf(mantle),
                        4.9,
                    )
                }.message!! shouldContain
                    "collapse"
            }
            OcctKernel.makeCone(10.0, 0.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == FaceKind.OTHER }.index
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.recess(
                        c,
                        listOf(mantle),
                        1.0,
                    )
                }.message!! shouldContain
                    "apex"
            }
            OcctKernel.makeSphere(10.0).use { s ->
                for (depth in listOf(9.999, 10.0)) {
                    shouldThrow<IllegalArgumentException> {
                        OcctKernel.recess(
                            s,
                            curved(s),
                            depth,
                        )
                    }.message!! shouldContain
                        "collapse"
                }
            }
        }

        "a bore that reaches the outside, and two bores whose volumes meet, are refused (spike RCC3, RCC6)".config(
            enabled = occt,
            timeout = limit,
        ) {
            bored(true).use { b ->
                for (depth in listOf(15.0, 16.0)) {
                    shouldThrow<RuntimeException> { OcctKernel.recess(b, curved(b), depth) }
                }
            }
            OcctKernel.makeBox(40.0, 40.0, 20.0).use { box ->
                OcctKernel.makeCylinder(5.0, 30.0, 14.0, 20.0, -5.0).use { a ->
                    OcctKernel.makeCylinder(5.0, 30.0, 26.0, 20.0, -5.0).use { c ->
                        OcctKernel.boolean(BooleanOperation.CUT, box, a).use { once ->
                            OcctKernel.boolean(BooleanOperation.CUT, once, c).use { twice ->
                                shouldThrow<IllegalArgumentException> { OcctKernel.recess(twice, curved(twice), 1.5) }
                                    .message!! shouldContain "overlap"
                                // far enough apart the same call works and keeps the topology
                                OcctKernel.recess(twice, curved(twice), 0.5).use { sameTopology(twice, it) }
                            }
                        }
                    }
                }
            }
        }

        "the history follows every face and edge one to one through a curved recess".config(
            enabled = occt,
            timeout = limit,
        ) {
            bored(true).use { b ->
                OcctKernel.recessWithHistory(b, curved(b), 2.0).use { tracked ->
                    val edges = tracked.history.operands.single()
                    edges.none { it is EdgeFate.Lost || it is EdgeFate.Deleted } shouldBe true
                    val faces = tracked.history.faceOperands!!.single()
                    faces.size shouldBe b.topology.faces
                    faces.none { it is EdgeFate.Lost || it is EdgeFate.Deleted } shouldBe true
                    faces.flatMap { it.resultEdges }.toSet().size shouldBe b.topology.faces
                }
            }
        }

        "a recess feature on a cylinder mantle rebuilds after the base changes".config(
            enabled = occt,
            timeout = limit,
        ) {
            val feature = RecessFeature(0, SelectFaces(Faces.ofType(FaceKind.CYLINDER), expected = 1), 2.0)
            val h = FeatureHistory(FeatureSequence(listOf(CylinderFeature(10.0, 20.0), feature)))
            h.rebuild().use { it.final.volume shouldBe (PI * 64.0 * 20.0 plusOrMinus tol) }
            h.update(0) { (it as CylinderFeature).copy(radius = 12.0, height = 30.0) }
            h.rebuild().use { it.final.volume shouldBe (PI * 100.0 * 30.0 plusOrMinus tol) }
        }

        "64 bores recess in one call".config(enabled = occt, timeout = limit) {
            OcctKernel.makeBox(100.0, 100.0, 10.0).use { plate ->
                var current = plate
                for (i in 0 until 64) {
                    val x = 8.0 + (i % 8) * 12.0
                    val y = 8.0 + (i / 8) * 12.0
                    val next =
                        OcctKernel
                            .makeCylinder(
                                3.0,
                                12.0,
                                x,
                                y,
                                -1.0,
                            ).use { OcctKernel.boolean(BooleanOperation.CUT, current, it) }
                    if (current !== plate) current.close()
                    current = next
                }
                current.use { drilled ->
                    OcctKernel.recess(drilled, curved(drilled), 1.0).use {
                        it.volume shouldBe (100.0 * 100.0 * 10.0 - 64.0 * PI * 16.0 * 10.0 plusOrMinus 1e-4)
                    }
                }
            }
        }

        fun rimFilleted(radius: Double): OcctShape =
            OcctKernel.makeCylinder(10.0, 40.0).use { c ->
                val rim = c.edges.first { it.kind == EdgeKind.CIRCLE && abs(it.circleCenter!!.z - 40.0) < 1e-6 }.index
                OcctKernel.fillet(c, rim, radius)
            }

        // a boss (radius 10, top at z = 30) on a 60 x 60 x 10 plate, its foot filleted with the given radius
        fun bossFoot(
            radius: Double,
            plateHeight: Double = 10.0,
            bossTop: Double = 30.0,
        ): OcctShape =
            OcctKernel.makeBox(60.0, 60.0, plateHeight).use { plate ->
                OcctKernel.makeCylinder(10.0, bossTop, 30.0, 30.0, 0.0).use { boss ->
                    OcctKernel.boolean(BooleanOperation.UNION, plate, boss).use { body ->
                        val foot =
                            body.edges
                                .first {
                                    it.kind == EdgeKind.CIRCLE && abs(it.circleCenter!!.z - plateHeight) < 1e-6
                                }.index
                        OcctKernel.fillet(body, foot, radius)
                    }
                }
            }

        // volume of the corner region r^2 (1 - pi/4) revolved at the given distance from the axis (Pappus)
        fun cornerRing(
            axisDistanceOfWall: Double,
            r: Double,
            outward: Boolean,
        ): Double {
            val area = r * r * (1.0 - PI / 4.0)
            val moment = r * r * r * (5.0 / 6.0 - PI / 4.0)
            return 2.0 * PI * (axisDistanceOfWall * area + (if (outward) moment else -moment))
        }

        "a filleted cylinder rim recesses with its whole tangent chain: lid, torus, mantle".config(
            enabled = occt,
            timeout = limit,
        ) {
            rimFilleted(2.0).use { c ->
                val torus = c.faces.single { it.kind == FaceKind.OTHER }.index
                val mantle = c.faces.single { it.kind == FaceKind.CYLINDER }.index
                val lid = c.faces.single { it.kind == FaceKind.PLANE && it.normal!!.z > 0.9 }.index
                OcctKernel.recess(c, listOf(lid, torus, mantle), 1.0).use {
                    // radius 9, height 39, rim rounding 1 (the torus keeps its centre circle, the tube shrinks to 1)
                    val expected = PI * 81.0 * 39.0 - cornerRing(9.0, 1.0, outward = false)
                    it.volume shouldBe (expected plusOrMinus 1e-4)
                    sameTopology(c, it)
                }
            }
        }

        "a torus alone is refused for its tangent chain".config(enabled = occt, timeout = limit) {
            rimFilleted(2.0).use { c ->
                val torus = c.faces.single { it.kind == FaceKind.OTHER }.index
                val e = shouldThrow<IllegalArgumentException> { OcctKernel.recess(c, listOf(torus), 0.5) }
                e.message!! shouldContain "tangent chain"
                e.message!! shouldContain "missing faces"
            }
        }

        "a convex torus collapses at its tube radius".config(enabled = occt, timeout = limit) {
            rimFilleted(2.0).use { c ->
                val all = c.faces.filter { it.kind != FaceKind.PLANE || it.normal!!.z > 0.9 }.map { it.index }
                for (depth in listOf(1.999, 2.0, 2.5)) {
                    shouldThrow<IllegalArgumentException> { OcctKernel.recess(c, all, depth) }.message!! shouldContain
                        "collapse"
                }
                OcctKernel.recess(c, all, 1.9).use {
                    it.volume shouldBe (PI * 8.1 * 8.1 * 38.1 - cornerRing(8.1, 0.1, outward = false) plusOrMinus 1e-4)
                }
            }
        }

        "a concave fillet foot grows by the depth: plate top, torus and boss mantle together".config(
            enabled = occt,
            timeout = limit,
        ) {
            bossFoot(2.0).use { b ->
                val torus = b.faces.single { it.kind == FaceKind.OTHER }.index
                val mantle = b.faces.single { it.kind == FaceKind.CYLINDER }.index
                val plateTop =
                    b.faces
                        .single {
                            it.kind == FaceKind.PLANE &&
                                abs(
                                    it.normal!!.z - 1.0,
                                ) < 1e-6 &&
                                it.area > 1000.0
                        }.index
                // the torus alone misses its tangent neighbours
                shouldThrow<IllegalArgumentException> { OcctKernel.recess(b, listOf(torus), 1.0) }
                    .message!! shouldContain "tangent chain"
                OcctKernel.recess(b, listOf(plateTop, torus, mantle), 1.0).use {
                    // plate top at z = 9, boss radius 9 up to z = 30, foot fillet radius 3 (2 + depth) around the wall at 9
                    val expected = 60.0 * 60.0 * 9.0 + PI * 81.0 * 21.0 + cornerRing(9.0, 3.0, outward = true)
                    it.volume shouldBe (expected plusOrMinus 1e-4)
                }
            }
        }

        "a concave torus that would swallow its axis is refused".config(enabled = occt, timeout = limit) {
            // a thick plate, so the depth limit of the torus and not the reach through the plate decides
            bossFoot(2.0, plateHeight = 40.0, bossTop = 60.0).use { b ->
                val faces =
                    b.faces
                        .filter { it.kind != FaceKind.PLANE || (abs(it.normal!!.z - 1.0) < 1e-6 && it.area > 1000.0) }
                        .map { it.index }
                for (depth in listOf(9.999, 10.0, 12.0)) {
                    val e = shouldThrow<IllegalArgumentException> { OcctKernel.recess(b, faces, depth) }
                    e.message!! shouldContain "swallow its axis"
                }
            }
        }
    })
