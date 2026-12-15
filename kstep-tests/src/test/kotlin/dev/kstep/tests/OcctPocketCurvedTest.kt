package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.PocketBoundary
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketFrame
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.PocketSurfaceKind
import dev.kstep.geometry.PocketWall
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

private const val CURVED_TOL = 1e-3

/** Volume of the cylinder `r` x `h` a pocket of `w` x `l` (u along the circumference) and `depth` takes out (ADR-0135). */
private fun removedByRectangle(
    r: Double,
    w: Double,
    l: Double,
    depth: Double,
): Double {
    val x = w / 2.0
    val sagIntegral = w * r - (x * sqrt(r * r - x * x) + r * r * asin(x / r))
    return l * (w * depth - sagIntegral)
}

private fun Point3.minus(o: Point3) = Triple(x - o.x, y - o.y, z - o.z)

private fun dot(
    a: Triple<Double, Double, Double>,
    d: Direction3,
) = a.first * d.x + a.second * d.y + a.third * d.z

private fun along(
    p: Point3,
    frame: PocketFrame,
    d: Direction3,
) = dot(p.minus(frame.origin), d)

/**
 * Welle L4b (ADR-0135): pockets on convex cylindrical, conical and spherical faces. The class name carries `Occt`: the
 * CI skip gate covers it. Every case runs with a generous timeout (the macOS runner is slow).
 */
class OcctPocketCurvedTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val rect = PocketProfile.Rectangle(6.0, 8.0)
        val blind = PocketDepth.Blind(3.0)
        val slow = 120.seconds
        val limit = 60.seconds

        fun cylinder() = OcctKernel.makeCylinder(10.0, 40.0)

        fun curvedFace(
            shape: OcctShape,
            kind: FaceKind,
        ) = shape.faces.first { it.kind == kind }.index

        "a pocket on a full cylinder: valid solid, unchanged bounding box, analytic volume".config(
            enabled = occt,
            timeout = limit,
        ) {
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                val before = c.boundingBox!!
                OcctKernel.pocket(c, face, rect, blind).use { p ->
                    p.topology.solids shouldBe 1
                    p.topology.faces shouldBe c.topology.faces + 5
                    val after = p.boundingBox!!
                    after.maxX shouldBe (before.maxX plusOrMinus CURVED_TOL)
                    after.minZ shouldBe (before.minZ plusOrMinus CURVED_TOL)
                    // OCCT's default volume integral of curved faces is about 0.25 % coarse; the analytic value of the removed
                    // volume is checked within that band, the exact value (1e-8) is checked natively by the bridge.
                    val removed = c.volume - p.volume
                    val expected = removedByRectangle(10.0, 6.0, 8.0, 3.0)
                    removed shouldBe (expected plusOrMinus expected * 5e-3)
                }
                val frame = OcctKernel.pocketFrame(c, face)
                frame.surface shouldBe PocketSurfaceKind.CYLINDER
                val axisDistance = sqrt(frame.origin.x * frame.origin.x + frame.origin.y * frame.origin.y)
                axisDistance shouldBe (10.0 plusOrMinus CURVED_TOL)
                frame.origin.z shouldBe (20.0 plusOrMinus CURVED_TOL)
                // the normal is radial
                (frame.normal.x * frame.origin.y - frame.normal.y * frame.origin.x) shouldBe
                    (0.0 plusOrMinus CURVED_TOL)
                abs(frame.normal.z) shouldBe (0.0 plusOrMinus CURVED_TOL)
                // U is circumferential (ADR-0040 rule: +X is parallel to the normal here, so +Y), V is axial
                abs(frame.u.y) shouldBe (1.0 plusOrMinus CURVED_TOL)
                abs(frame.v.z) shouldBe (1.0 plusOrMinus CURVED_TOL)
            }
        }

        "the frame of a plane is the ADR-0040 frame".config(enabled = occt, timeout = limit) {
            cylinder().use { c ->
                val top = c.faces.first { it.kind == FaceKind.PLANE && it.centroid.z > 39.0 }.index
                val frame = OcctKernel.pocketFrame(c, top)
                frame.surface shouldBe PocketSurfaceKind.PLANE
                frame.origin.z shouldBe (40.0 plusOrMinus CURVED_TOL)
                frame.u.x shouldBe (1.0 plusOrMinus CURVED_TOL)
            }
        }

        "a circle on a cylinder, a cone and a sphere removes a little less than area x depth".config(
            enabled = occt,
            timeout = limit,
        ) {
            val circle = PocketProfile.Circle(5.0)
            val bound = PI * 2.5 * 2.5 * 3.0
            val bodies: List<Pair<OcctShape, PocketSurfaceKind>> =
                listOf(
                    cylinder() to PocketSurfaceKind.CYLINDER,
                    OcctKernel.makeCone(12.0, 6.0, 30.0) to PocketSurfaceKind.CONE,
                    OcctKernel.makeSphere(15.0) to PocketSurfaceKind.SPHERE,
                )
            for ((body, kind) in bodies) {
                body.use { b ->
                    val face = b.faces.first { it.kind != FaceKind.PLANE }.index
                    OcctKernel.pocketFrame(b, face).surface shouldBe kind
                    OcctKernel.pocket(b, face, circle, blind).use { p ->
                        p.topology.solids shouldBe 1
                        val removed = b.volume - p.volume
                        (removed > 0.9 * bound && removed < 1.0 * bound) shouldBe true
                    }
                }
            }
        }

        "a rectangle on a cone and a sphere is a valid solid".config(enabled = occt, timeout = limit) {
            for (body in listOf(OcctKernel.makeCone(12.0, 6.0, 30.0), OcctKernel.makeSphere(15.0))) {
                body.use { b ->
                    val face = b.faces.first { it.kind != FaceKind.PLANE }.index
                    val turned = PocketProfile.Rectangle(6.0, 8.0, rotationDegrees = 30.0)
                    OcctKernel.pocket(b, face, turned, blind).use { p ->
                        p.topology.solids shouldBe 1
                        (b.volume - p.volume > 0.0) shouldBe true
                    }
                }
            }
        }

        "names: corners, walls, entry on the cylinder, flat floor at the depth".config(
            enabled = occt,
            timeout = limit,
        ) {
            val sources: List<GenerationSource> = (0..3).map { PocketCorner(it) } + (0..3).map { PocketWall(it) }
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                val frame = OcctKernel.pocketFrame(c, face)
                OcctKernel.pocketNamed(c, face, rect, blind, sources).use { n ->

                    fun edges(
                        s: GenerationSource,
                        role: GeneratedRole,
                    ): List<EdgeInfo> = OcctKernel.generatedEdges(n, listOf(s), role).map { n.shape.edges[it] }
                    for (i in 0..3) {
                        val side = edges(PocketCorner(i), GeneratedRole.SIDE).single()
                        side.kind shouldBe EdgeKind.LINE
                        // a corner edge runs along -n, from the face down to the floor
                        abs(
                            dot(
                                Triple(side.end.x - side.start.x, side.end.y - side.start.y, side.end.z - side.start.z),
                                frame.normal,
                            ),
                        ) shouldBe
                            (side.length plusOrMinus CURVED_TOL)
                        val entry = edges(PocketWall(i), GeneratedRole.RIM_ENTRY).single()
                        val mid = entry.mid
                        sqrt(mid.x * mid.x + mid.y * mid.y) shouldBe (10.0 plusOrMinus CURVED_TOL)
                        val floor = edges(PocketWall(i), GeneratedRole.FLOOR).single()
                        along(floor.mid, frame, frame.normal) shouldBe (-3.0 plusOrMinus CURVED_TOL)
                        edges(PocketWall(i), GeneratedRole.SECTION).single().index shouldBe entry.index
                    }
                    // wall 1 is the +u wall, wall 3 the -u wall (corner order of the profile)
                    along(edges(PocketWall(1), GeneratedRole.FLOOR).single().mid, frame, frame.u) shouldBe
                        (3.0 plusOrMinus CURVED_TOL)
                    along(edges(PocketWall(3), GeneratedRole.FLOOR).single().mid, frame, frame.u) shouldBe
                        (-3.0 plusOrMinus CURVED_TOL)
                    shouldThrow<dev.kstep.geometry.select.EdgeNamingException> {
                        edges(PocketWall(0), GeneratedRole.RIM_EXIT)
                    }
                }
            }
        }

        "names on a cone and a sphere: one entry edge on the face per wall".config(enabled = occt, timeout = limit) {
            for (body in listOf(OcctKernel.makeCone(12.0, 6.0, 30.0), OcctKernel.makeSphere(15.0))) {
                body.use { b ->
                    val face = b.faces.first { it.kind != FaceKind.PLANE }.index
                    val frame = OcctKernel.pocketFrame(b, face)
                    OcctKernel.pocketNamed(b, face, PocketProfile.Circle(5.0), blind, listOf(PocketWall(0))).use { n ->
                        val entry =
                            OcctKernel
                                .generatedEdges(
                                    n,
                                    listOf(PocketWall(0)),
                                    GeneratedRole.RIM_ENTRY,
                                ).single()
                        val m = n.shape.edges[entry].mid
                        // on the sphere the entry curve lies at the radius; on the cone it is checked by the naming itself
                        if (frame.surface ==
                            PocketSurfaceKind.SPHERE
                        ) {
                            sqrt(m.x * m.x + m.y * m.y + m.z * m.z) shouldBe
                                (15.0 plusOrMinus 1e-3)
                        }
                        val floor = OcctKernel.generatedEdges(n, listOf(PocketWall(0)), GeneratedRole.FLOOR).single()
                        along(n.shape.edges[floor].mid, frame, frame.normal) shouldBe (-3.0 plusOrMinus 1e-2)
                    }
                }
            }
        }

        "a rounded floor edge follows a change of the width and of the radius".config(enabled = occt, timeout = slow) {
            val cylinderFace = SelectFaces(Faces.ofType(FaceKind.CYLINDER), expected = 1)
            val round =
                SelectedFilletFeature(
                    1,
                    GeneratedEdges(1, listOf(PocketWall(1)), GeneratedRole.FLOOR, expected = 1),
                    0.5,
                )
            val h =
                FeatureHistory(
                    FeatureSequence(
                        listOf(CylinderFeature(10.0, 40.0), PocketFeature(0, cylinderFace, rect, blind), round),
                    ),
                )

            // the rounded face (radius 0.5) lies at the +u wall of the pocket, at the floor depth, in the pocket frame
            fun check(
                radius: Double,
                width: Double,
            ) {
                h.rebuild().use { r ->
                    val fillets =
                        r.final.faces.filter {
                            it.kind == FaceKind.CYLINDER &&
                                it.radius != null &&
                                abs(it.radius!! - 0.5) < 1e-6
                        }
                    fillets.size shouldBe 1
                    OcctKernel.makeCylinder(radius, 40.0).use { base ->
                        val frame = OcctKernel.pocketFrame(base, curvedFace(base, FaceKind.CYLINDER))
                        val c = fillets.single().centroid
                        along(c, frame, frame.u) shouldBe (width / 2.0 plusOrMinus 0.6)
                        along(c, frame, frame.v) shouldBe (0.0 plusOrMinus 0.05)
                        along(c, frame, frame.normal) shouldBe (-3.0 plusOrMinus 0.6)
                    }
                }
            }
            check(10.0, 6.0)
            h.update(1) { (it as PocketFeature).copy(profile = PocketProfile.Rectangle(8.0, 8.0)) }
            check(10.0, 8.0)
            h.update(0) { (it as CylinderFeature).copy(radius = 12.0) }
            check(12.0, 8.0)
        }

        "fail closed: through, open, torus, concave, rim, sag and wall".config(enabled = occt, timeout = limit) {
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                shouldThrow<IllegalArgumentException> { OcctKernel.pocket(c, face, rect, PocketDepth.Through) }
                    .message!! shouldContain "ADR-0135"
                shouldThrow<IllegalArgumentException> { OcctKernel.pocket(c, face, rect, blind, PocketBoundary.OPEN) }
                    .message!! shouldContain "ADR-0135"
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.pocket(c, face, PocketProfile.Rectangle(6.0, 42.0), blind)
                }.message!! shouldContain "inside"
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.pocket(c, face, PocketProfile.Rectangle(6.0, 40.0), blind)
                }.message!! shouldContain "inside"
                shouldThrow<IllegalArgumentException> { OcctKernel.pocket(c, face, rect, PocketDepth.Blind(0.3)) }
                    .message!! shouldContain "does not reach"
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.pocket(
                        c,
                        face,
                        PocketProfile.Rectangle(19.0, 8.0),
                        blind,
                    )
                }.message!! shouldContain "does not reach"
            }
            // a torus: the filleted rim of a cylinder
            cylinder().use { c ->
                val rim = c.edges.first { it.kind == EdgeKind.CIRCLE && abs(it.circleCenter!!.z - 40.0) < 1e-6 }.index
                OcctKernel.fillet(c, rim, 2.0).use { rounded ->
                    val torus = rounded.faces.first { it.kind == FaceKind.OTHER }.index
                    val e =
                        shouldThrow<IllegalArgumentException> {
                            OcctKernel.pocket(rounded, torus, PocketProfile.Circle(1.0), PocketDepth.Blind(0.5))
                        }
                    e.message!! shouldContain "not supported"
                    e.message!! shouldContain "ADR-0135"
                }
            }
            // a tube: the inner face is concave, a pocket as deep as the wall (4) goes through it
            cylinder().use { outer ->
                OcctKernel.makeCylinder(6.0, 40.0).use { inner ->
                    OcctKernel.boolean(BooleanOperation.CUT, outer, inner).use { tube ->
                        val inside =
                            tube.faces
                                .first {
                                    it.kind == FaceKind.CYLINDER &&
                                        abs(
                                            it.radius!! - 6.0,
                                        ) < 1e-6
                                }.index
                        shouldThrow<IllegalArgumentException> {
                            OcctKernel.pocket(tube, inside, PocketProfile.Rectangle(4.0, 4.0), PocketDepth.Blind(1.0))
                        }.message!! shouldContain "concave"
                        val wall =
                            tube.faces
                                .first {
                                    it.kind == FaceKind.CYLINDER &&
                                        abs(
                                            it.radius!! - 10.0,
                                        ) < 1e-6
                                }.index
                        shouldThrow<IllegalArgumentException> {
                            OcctKernel.pocket(
                                tube,
                                wall,
                                rect,
                                PocketDepth.Blind(6.0),
                            )
                        }.message!! shouldContain "reaches through"
                    }
                }
            }
        }

        "an inner feature of the face between two samples is caught by the rim rule".config(
            enabled = occt,
            timeout = limit,
        ) {
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                // a radial hole of d=1 at (u=3, v=2): it lies under wall 1 (u=+3) of the 6x8 pocket, between corner (3,4)
                // and wall midpoint (3,0); every sample of the pocket stays on solid face, only the rim loop can see it
                OcctKernel.pocket(c, face, PocketProfile.Circle(1.0, 3.0, 2.0), PocketDepth.Blind(1.0)).use { holed ->
                    val outer =
                        holed.faces
                            .first { it.kind == FaceKind.CYLINDER && abs(it.radius!! - 10.0) < 1e-6 }
                            .index
                    val e = shouldThrow<IllegalArgumentException> { OcctKernel.pocket(holed, outer, rect, blind) }
                    e.message!! shouldContain "touches its boundary"
                }
            }
        }

        "a polygon on a curved face: at most 64 points, a triangle works".config(enabled = occt, timeout = slow) {
            fun ngon(n: Int) =
                PocketProfile.Polygon(
                    (0 until n).map {
                        val a = 2.0 * PI * it / n
                        dev.kstep.geometry.ProfilePoint(3.0 * kotlin.math.cos(a), 3.0 * kotlin.math.sin(a))
                    },
                )
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                val tri =
                    PocketProfile.Polygon(
                        listOf(
                            dev.kstep.geometry.ProfilePoint(-3.0, -3.0),
                            dev.kstep.geometry.ProfilePoint(3.0, -3.0),
                            dev.kstep.geometry.ProfilePoint(0.0, 4.0),
                        ),
                    )
                OcctKernel.pocket(c, face, tri, blind).use { p ->
                    p.topology.solids shouldBe 1
                    (c.volume - p.volume > 0.0) shouldBe true
                }
                OcctKernel.pocket(c, face, ngon(64), blind).use { p -> p.topology.solids shouldBe 1 }
                shouldThrow<IllegalArgumentException> { OcctKernel.pocket(c, face, ngon(65), blind) }
                    .message!! shouldContain "at most 64"
            }
        }

        "a boss standing on the face inside the profile is caught by the air rule".config(
            enabled = occt,
            timeout = limit,
        ) {
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                val fr = OcctKernel.pocketFrame(c, face)
                val o = fr.origin
                val n = fr.normal
                val t = fr.u
                // a 1 x 1 x 1 boss at u=2 (the face centre stays free: it is the reference point), inside the 6 x 8 rectangle, under no wall:
                // every sample hits solid face and no wall crosses the boss footprint, so only the air rule can refuse
                val bx = o.x + n.x * 0.2 + t.x * 2.0 - 0.5
                val by = o.y + n.y * 0.2 + t.y * 2.0 - 0.5
                val bz = o.z + n.z * 0.2 + t.z * 2.0 - 0.5
                OcctKernel.makeBox(1.0, 1.0, 1.0).use { box ->
                    OcctKernel.translate(box, bx, by, bz).use { placed ->
                        OcctKernel.boolean(BooleanOperation.UNION, c, placed).use { bossed ->
                            val outer =
                                bossed.faces
                                    .first { it.kind == FaceKind.CYLINDER && abs(it.radius!! - 10.0) < 1e-6 }
                                    .index
                            shouldThrow<IllegalArgumentException> { OcctKernel.pocket(bossed, outer, rect, blind) }
                                .message!! shouldContain "material above"
                        }
                    }
                }
            }
        }

        // Welle 4a (ADR-0158): a hole or boss of a curved face under the profile is refused, never swallowed.

        fun outerFace(shape: OcctShape) =
            shape.faces.first { it.kind == FaceKind.CYLINDER && abs(it.radius!! - 10.0) < 1e-6 }.index

        fun refusedAsIsland(block: () -> OcctShape) {
            val e = shouldThrow<IllegalArgumentException> { block().close() }
            e.message!! shouldContain "ADR-0158"
            e.message!! shouldContain "inside"
        }

        "a blind hole under the profile is refused, not swallowed (ADR-0158)".config(
            enabled = occt,
            timeout = slow,
        ) {
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                // shallower than the pocket floor (3) and deeper than it
                for (holeDepth in listOf(1.0, 5.0)) {
                    val hole = PocketProfile.Circle(1.0, 1.5, 2.0)
                    OcctKernel.pocket(c, face, hole, PocketDepth.Blind(holeDepth)).use { holed ->
                        refusedAsIsland { OcctKernel.pocket(holed, outerFace(holed), rect, blind) }
                    }
                }
            }
        }

        "a low boss below the tool plane is refused (ADR-0158)".config(enabled = occt, timeout = limit) {
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                val fr = OcctKernel.pocketFrame(c, face)
                val o = fr.origin
                val n = fr.normal
                val t = fr.u
                // the box below is placed axis-aligned, so the frame must be axis-aligned
                abs(n.x) shouldBe (1.0 plusOrMinus CURVED_TOL)
                abs(t.y) shouldBe (1.0 plusOrMinus CURVED_TOL)
                // 1 x 1 x 0.6 at u=2, spanning [-0.7, -0.1] along n from the tangent plane: the face there is about 0.2 below
                // the plane, so the boss stands about 0.1 above the face but stays below the tool plane at +margin (about
                // 0.05). The air rule does not see it (the tool face is more than margin/2 away from its top).
                val cx = o.x + n.x * -0.4 + t.x * 2.0
                val cy = o.y + n.y * -0.4 + t.y * 2.0
                val cz = o.z + n.z * -0.4 + t.z * 2.0
                OcctKernel.makeBox(0.6, 1.0, 1.0).use { box ->
                    OcctKernel.translate(box, cx - 0.3, cy - 0.5, cz - 0.5).use { placed ->
                        OcctKernel.boolean(BooleanOperation.UNION, c, placed).use { bossed ->
                            refusedAsIsland { OcctKernel.pocket(bossed, outerFace(bossed), rect, blind) }
                        }
                    }
                }
            }
        }

        "a hole under a circle on a cone and on a sphere is refused (ADR-0158)".config(
            enabled = occt,
            timeout = slow,
        ) {
            for (body in listOf(OcctKernel.makeCone(12.0, 6.0, 30.0), OcctKernel.makeSphere(15.0))) {
                body.use { b ->
                    val face = b.faces.first { it.kind != FaceKind.PLANE }.index
                    val hole = PocketProfile.Circle(0.5, 1.0, 0.0)
                    OcctKernel.pocket(b, face, hole, PocketDepth.Blind(0.5)).use { holed ->
                        // the wall of the hole is a cylinder and its floor a plane: the cone or ball face is the other one
                        val outer = holed.faces.first { it.kind == FaceKind.OTHER }.index
                        refusedAsIsland {
                            OcctKernel.pocket(holed, outer, PocketProfile.Circle(5.0), PocketDepth.Blind(2.0))
                        }
                    }
                }
            }
        }

        "a polygon profile around a hole is refused (ADR-0158)".config(enabled = occt, timeout = limit) {
            val pentagon =
                PocketProfile.Polygon(
                    listOf(
                        dev.kstep.geometry.ProfilePoint(-3.0, -3.0),
                        dev.kstep.geometry.ProfilePoint(3.0, -3.0),
                        dev.kstep.geometry.ProfilePoint(3.5, 2.0),
                        dev.kstep.geometry.ProfilePoint(0.0, 4.5),
                        dev.kstep.geometry.ProfilePoint(-3.5, 2.0),
                    ),
                )
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                val hole = PocketProfile.Circle(1.0, 1.5, 2.0)
                OcctKernel.pocket(c, face, hole, PocketDepth.Blind(1.0)).use { holed ->
                    refusedAsIsland { OcctKernel.pocket(holed, outerFace(holed), pentagon, blind) }
                }
            }
        }

        "holes and bosses outside the profile still cut (ADR-0158)".config(enabled = occt, timeout = slow) {
            val expected = removedByRectangle(10.0, 6.0, 8.0, 3.0)

            fun checkCut(body: OcctShape) {
                OcctKernel.pocket(body, outerFace(body), rect, blind).use { p ->
                    p.topology.solids shouldBe 1
                    (body.volume - p.volume) shouldBe (expected plusOrMinus expected * 5e-3)
                }
            }
            cylinder().use { c ->
                val face = curvedFace(c, FaceKind.CYLINDER)
                // a hole at u=5: its rim is 1.5 from the pocket wall at u=3
                val hole = PocketProfile.Circle(1.0, 5.0, 0.0)
                OcctKernel.pocket(c, face, hole, PocketDepth.Blind(2.0)).use { holed -> checkCut(holed) }
                // a boss at u=6, where the face lies 2 below the tangent plane
                val fr = OcctKernel.pocketFrame(c, face)
                val o = fr.origin
                val n = fr.normal
                val t = fr.u
                val cx = o.x + n.x * -2.25 + t.x * 6.0
                val cy = o.y + n.y * -2.25 + t.y * 6.0
                val cz = o.z + n.z * -2.25 + t.z * 6.0
                OcctKernel.makeBox(1.5, 1.0, 1.0).use { box ->
                    OcctKernel.translate(box, cx - 0.75, cy - 0.5, cz - 0.5).use { placed ->
                        OcctKernel.boolean(BooleanOperation.UNION, c, placed).use { bossed ->
                            bossed.topology.solids shouldBe 1
                            (bossed.volume > c.volume) shouldBe true
                            checkCut(bossed)
                        }
                    }
                }
            }
        }

        "a half cylinder keeps its wide pocket: its straight edges are not islands (ADR-0158)".config(
            enabled = occt,
            timeout = limit,
        ) {
            cylinder().use { c ->
                OcctKernel.makeBox(20.0, 10.0, 40.0).use { box ->
                    OcctKernel.translate(box, -10.0, -10.0, 0.0).use { half ->
                        OcctKernel.boolean(BooleanOperation.CUT, c, half).use { body ->
                            // case C2 of the ADR-0135 spike: the walls run 0.5 from the straight edges of the face
                            OcctKernel
                                .pocket(
                                    body,
                                    curvedFace(body, FaceKind.CYLINDER),
                                    PocketProfile.Rectangle(19.0, 8.0),
                                    PocketDepth.Blind(8.0),
                                ).use { p -> p.topology.solids shouldBe 1 }
                        }
                    }
                }
            }
        }

        "a pocket history over a hole fails closed on rebuild (ADR-0158)".config(enabled = occt, timeout = limit) {
            val outer = SelectFaces(Faces.ofType(FaceKind.CYLINDER, radius = 10.0), expected = 1)
            val h =
                FeatureHistory(
                    FeatureSequence(
                        listOf(
                            CylinderFeature(10.0, 40.0),
                            PocketFeature(0, outer, PocketProfile.Circle(1.0, 1.5, 2.0), PocketDepth.Blind(1.0)),
                            PocketFeature(1, outer, rect, blind),
                        ),
                    ),
                )
            val e = shouldThrow<Exception> { h.rebuild().close() }
            generateSequence<Throwable>(e) { it.cause }.joinToString(" | ") { it.message.orEmpty() } shouldContain
                "ADR-0158"
        }

        "pocketFrame refuses concave faces, a torus and a bad index".config(enabled = occt, timeout = limit) {
            cylinder().use { c ->
                shouldThrow<IllegalArgumentException> { OcctKernel.pocketFrame(c, 10_000) }
                shouldThrow<IllegalArgumentException> { OcctKernel.pocketFrame(c, -1) }
                OcctKernel.makeCylinder(6.0, 40.0).use { inner ->
                    OcctKernel.boolean(BooleanOperation.CUT, c, inner).use { tube ->
                        val bore =
                            tube.faces
                                .first { it.kind == FaceKind.CYLINDER && abs(it.radius!! - 6.0) < 1e-6 }
                                .index
                        shouldThrow<IllegalArgumentException> { OcctKernel.pocketFrame(tube, bore) }
                            .message!! shouldContain "concave"
                    }
                }
                val rim = c.edges.first { it.kind == EdgeKind.CIRCLE && abs(it.circleCenter!!.z - 40.0) < 1e-6 }.index
                OcctKernel.fillet(c, rim, 2.0).use { rounded ->
                    val torus = rounded.faces.first { it.kind == FaceKind.OTHER }.index
                    shouldThrow<IllegalArgumentException> { OcctKernel.pocketFrame(rounded, torus) }
                        .message!! shouldContain "not supported"
                }
            }
        }

        "a pocket on a curved face fails predictably when the native bridge is unavailable".config(enabled = !occt) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.makeCylinder(10.0, 40.0).use { c -> OcctKernel.pocket(c, 0, rect, blind) }
            }
        }
    })
