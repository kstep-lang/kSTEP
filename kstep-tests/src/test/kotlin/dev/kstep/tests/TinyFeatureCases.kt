package dev.kstep.tests

import dev.kstep.geometry.MultiRegionEdge
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.RegionEdge
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisLine
import dev.kstep.geometry.feature.ExtrudeRegionFeature
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3

/** Outcome of one tiny-feature probe case (ADR-0121). */
internal enum class TinyOutcome { VALID, REJECTED, GEOMETRY_ERROR, EMPTY, CRASH, HANG, SILENT_INVALID, UNEXPECTED }

/** One probe case; [run] builds a shape (or returns null for a case that only checks a rejection). */
internal class TinyFeatureCase(
    val id: String,
    val run: () -> OcctShape?,
)

/** Measurement ladder of feature sizes (ADR-0121). */
internal val TINY_LADDER: List<Pair<String, Double>> =
    listOf(
        "1e-3" to 1e-3,
        "1e-4" to 1e-4,
        "5e-5" to 5e-5,
        "2e-5" to 2e-5,
        "1e-5" to 1e-5,
        "1e-6" to 1e-6,
        "2e-7" to 2e-7,
    )

private fun pt(
    x: Double,
    y: Double,
) = ProfilePoint(x, y)

private fun line(
    a: ProfilePoint,
    b: ProfilePoint,
) = ProfileSegment.Line(a, b)

private fun polyLoop(points: List<ProfilePoint>) =
    ProfileLoop(points.indices.map { line(points[it], points[(it + 1) % points.size]) })

private fun rectLoop(
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
) = polyLoop(listOf(pt(x0, y0), pt(x1, y0), pt(x1, y1), pt(x0, y1)))

private fun circleLoop(
    cx: Double,
    cy: Double,
    r: Double,
) = ProfileLoop(listOf(ProfileSegment.Circle(pt(cx, cy), r)))

private fun rect(
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
) = listOf(pt(x0, y0), pt(x1, y0), pt(x1, y1), pt(x0, y1))

private fun region(
    outer: ProfileLoop,
    vararg holes: ProfileLoop,
) = ProfileRegion(outer, holes.toList())

private fun squareWithHole(
    size: Double,
    r: Double,
) = region(rectLoop(0.0, 0.0, size, size), circleLoop(size / 2, size / 2, r))

/** A unit rectangle with one short arc segment (chord [s]) in its top edge. */
private fun rectWithTinyArc(s: Double) =
    region(
        ProfileLoop(
            listOf(
                line(pt(0.0, 0.0), pt(1.0, 0.0)),
                line(pt(1.0, 0.0), pt(1.0, 1.0)),
                line(pt(1.0, 1.0), pt(s, 1.0)),
                ProfileSegment.Arc(pt(s, 1.0), pt(s / 2, 1.0 + s / 4), pt(0.0, 1.0)),
                line(pt(0.0, 1.0), pt(0.0, 0.0)),
            ),
        ),
    )

/** A half-disc whose whole boundary is [s] wide. */
private fun tinyHalfDisc(
    s: Double,
    dx: Double = 0.0,
) = region(
    ProfileLoop(
        listOf(
            ProfileSegment.Arc(pt(dx, 0.0), pt(dx + s / 2, s / 2), pt(dx + s, 0.0)),
            line(pt(dx + s, 0.0), pt(dx, 0.0)),
        ),
    ),
)

private fun shortEdgePentagon(
    s: Double,
    dx: Double = 0.0,
) = listOf(pt(dx, 0.0), pt(dx + 1.0, 0.0), pt(dx + 1.0, 1.0), pt(dx + s, 1.0), pt(dx, 1.0 + s))

private fun unitBox() = OcctKernel.makeBox(1.0, 1.0, 1.0)

private fun encodeRegion(r: ProfileRegion): Triple<IntArray, IntArray, DoubleArray> {
    val loops = listOf(r.outer) + r.holes
    val segs = loops.flatMap { it.segments }
    val kinds = IntArray(segs.size)
    val data = DoubleArray(segs.size * 6)
    segs.forEachIndexed { i, seg ->
        val b = i * 6
        when (seg) {
            is ProfileSegment.Line -> {
                kinds[i] = 0
                data[b] = seg.start.x
                data[b + 1] = seg.start.y
                data[b + 2] = seg.end.x
                data[b + 3] = seg.end.y
            }
            is ProfileSegment.Arc -> {
                kinds[i] = 1
                data[b] = seg.start.x
                data[b + 1] = seg.start.y
                data[b + 2] = seg.mid.x
                data[b + 3] = seg.mid.y
                data[b + 4] = seg.end.x
                data[b + 5] = seg.end.y
            }
            is ProfileSegment.Circle -> {
                kinds[i] = 2
                data[b] = seg.center.x
                data[b + 1] = seg.center.y
                data[b + 2] = seg.radius
            }
        }
    }
    return Triple(IntArray(loops.size) { loops[it].segments.size }, kinds, data)
}

/** Wraps a raw native handle in an [OcctShape] (its constructor is internal to kstep-geometry). */
internal object OcctShapeFromHandle {
    fun wrap(handle: Long): OcctShape {
        val ctor = OcctShape::class.java.declaredConstructors.first { it.parameterCount == 1 }
        ctor.isAccessible = true
        return ctor.newInstance(handle) as OcctShape
    }
}

/** Builds the full probe matrix (ADR-0121). Ids are stable; [TinyFeatureExpectations] pins the measured outcome. */
internal fun tinyFeatureCases(): List<TinyFeatureCase> {
    val cases = mutableListOf<TinyFeatureCase>()

    fun c(
        id: String,
        run: () -> OcctShape?,
    ) {
        cases += TinyFeatureCase(id, run)
    }

    // ---- extrude ----
    for ((n, s) in TINY_LADDER) {
        c("extrude.profile.square.$n") { OcctKernel.extrudeProfile(rect(0.0, 0.0, s, s), 1.0) }
        c("extrude.profile.rect1x.$n") { OcctKernel.extrudeProfile(rect(0.0, 0.0, 1.0, s), 1.0) }
        c("extrude.profile.shortedge.$n") { OcctKernel.extrudeProfile(shortEdgePentagon(s), 1.0) }
        c("extrude.region.circle.$n") { OcctKernel.extrudeRegion(region(circleLoop(0.0, 0.0, s)), 1.0) }
        c("extrude.region.hole1.$n") { OcctKernel.extrudeRegion(squareWithHole(1.0, s), 1.0) }
        c("extrude.region.hole1000.$n") { OcctKernel.extrudeRegion(squareWithHole(1000.0, s), 1000.0) }
        c("extrude.region.arcchord.$n") { OcctKernel.extrudeRegion(tinyHalfDisc(s), 1.0) }
        c("extrude.region.arcinrect.$n") { OcctKernel.extrudeRegion(rectWithTinyArc(s), 1.0) }
        c("extrude.region.holenearedge.$n") {
            OcctKernel.extrudeRegion(region(rectLoop(0.0, 0.0, 1.0, 1.0), circleLoop(s * 1.5, 0.5, s)), 1.0)
        }
    }
    for ((n, h) in listOf("2e-7" to 2e-7, "1e-6" to 1e-6, "1e-5" to 1e-5, "1e-4" to 1e-4)) {
        c("extrude.profile.height.$n") { OcctKernel.extrudeProfile(rect(0.0, 0.0, 1.0, 1.0), h) }
        c("extrude.region.height.$n") { OcctKernel.extrudeRegion(squareWithHole(1.0, 0.1), h) }
    }
    c("extrude.profile.height.zero") { OcctKernel.extrudeProfile(rect(0.0, 0.0, 1.0, 1.0), 0.0) }
    c("extrude.profile.height.negzero") { OcctKernel.extrudeProfile(rect(0.0, 0.0, 1.0, 1.0), -0.0) }
    c("extrude.regions.tinycircle.1e-6") {
        OcctKernel.extrudeRegions(listOf(region(rectLoop(0.0, 0.0, 1.0, 1.0)), region(circleLoop(3.0, 0.0, 1e-6))), 1.0)
    }
    c("extrude.regions.tinycircle.1e-5") {
        OcctKernel.extrudeRegions(listOf(region(rectLoop(0.0, 0.0, 1.0, 1.0)), region(circleLoop(3.0, 0.0, 1e-5))), 1.0)
    }
    c("extrude.regionsnamed.tinycircle.1e-6") {
        OcctKernel
            .extrudeRegionsNamed(
                listOf(region(rectLoop(0.0, 0.0, 1.0, 1.0)), region(circleLoop(3.0, 0.0, 1e-6))),
                1.0,
                listOf(MultiRegionEdge(0, 0, 0)),
            ).shape
    }
    c("extrude.regionnamed.hole.1e-6") {
        OcctKernel.extrudeRegionNamed(squareWithHole(1.0, 1e-6), 1.0, listOf(RegionEdge(0, 0))).shape
    }
    c("extrude.regionnamed.hole.1e-5") {
        OcctKernel.extrudeRegionNamed(squareWithHole(1.0, 1e-5), 1.0, listOf(RegionEdge(0, 0))).shape
    }
    c("extrude.profilenamed.shortedge.1e-5") {
        OcctKernel.extrudeProfileNamed(shortEdgePentagon(1e-5), 1.0, listOf(ProfileVertex(0))).shape
    }

    // ---- revolve ----
    for (a in listOf("1e-4" to 1e-4, "1.0001e-4" to 1.0001e-4, "1e-3" to 1e-3)) {
        c("revolve.profile.angle.${a.first}") { OcctKernel.revolveProfile(rect(1.0, 0.0, 2.0, 1.0), a.second) }
        c("revolve.region.angle.${a.first}") {
            OcctKernel.revolveRegion(region(rectLoop(1.0, 0.0, 2.0, 1.0)), a.second)
        }
    }
    for ((n, s) in TINY_LADDER) {
        c("revolve.profile.smallsquare.$n") { OcctKernel.revolveProfile(rect(1.0, 0.0, 1.0 + s, s)) }
        c("revolve.profile.innerradius.$n") { OcctKernel.revolveProfile(rect(s, 0.0, s + 1.0, 1.0)) }
        c("revolve.profile.shortedge.$n") { OcctKernel.revolveProfile(shortEdgePentagon(s, dx = 1.0)) }
        c("revolve.region.circle.$n") { OcctKernel.revolveRegion(region(circleLoop(1.0, 0.0, s))) }
        c("revolve.region.circletangent.$n") { OcctKernel.revolveRegion(region(circleLoop(s, 0.5, s))) }
        c("revolve.region.hole.$n") {
            OcctKernel.revolveRegion(region(rectLoop(1.0, 0.0, 3.0, 2.0), circleLoop(2.0, 1.0, s)))
        }
        c("revolve.region.arcinrect.$n") {
            OcctKernel.revolveRegion(
                ProfileRegion(
                    ProfileLoop(
                        listOf(
                            line(pt(1.0, 0.0), pt(2.0, 0.0)),
                            line(pt(2.0, 0.0), pt(2.0, 1.0)),
                            line(pt(2.0, 1.0), pt(1.0 + s, 1.0)),
                            ProfileSegment.Arc(pt(1.0 + s, 1.0), pt(1.0 + s / 2, 1.0 + s / 4), pt(1.0, 1.0)),
                            line(pt(1.0, 1.0), pt(1.0, 0.0)),
                        ),
                    ),
                ),
            )
        }
        c(
            "revolve.regionx.circle.$n",
        ) { OcctKernel.revolveRegion(region(circleLoop(0.0, 1.0, s)), axis = RevolveAxis.X) }
    }
    c("revolve.profile.triangle.cornerOnAxis") {
        OcctKernel.revolveProfile(listOf(pt(0.0, 0.0), pt(1.0, 0.0), pt(1.0, 1.0)))
    }
    c("revolve.profile.triangle.edgeOnAxis") {
        OcctKernel.revolveProfile(listOf(pt(0.0, 0.0), pt(1.0, 0.0), pt(0.0, 1.0)))
    }
    c("revolve.profile.rect.edgeOnAxis") { OcctKernel.revolveProfile(rect(0.0, 0.0, 1.0, 1.0)) }
    c("revolve.region.circle.nearaxis.plus") { OcctKernel.revolveRegion(region(circleLoop(0.5 + 5e-10, 0.5, 0.5))) }
    c("revolve.region.circle.nearaxis.minus") { OcctKernel.revolveRegion(region(circleLoop(0.5 - 5e-10, 0.5, 0.5))) }
    c("revolve.region.circle.tangentUnit") { OcctKernel.revolveRegion(region(circleLoop(0.5, 0.5, 0.5))) }
    for ((n, s) in TINY_LADDER.filter { it.first in setOf("1e-4", "1e-5", "1e-6", "2e-7") }) {
        c("revolve.regionline.circletangent.$n") {
            OcctKernel.revolveRegion(region(circleLoop(1.0, s, s)), axis = RevolveAxisLine(0.0, 0.0, 1.0, 0.0))
        }
    }
    c("revolve.profileline.dirnear1e-9") {
        OcctKernel.revolveProfile(rect(1.0, 1.0, 2.0, 2.0), axis = RevolveAxisLine(0.0, 0.0, 1.0001e-9, 0.0))
    }
    c("revolve.profileline.edgeOnAxis") {
        OcctKernel.revolveProfile(rect(1.0, 0.0, 2.0, 1.0), axis = RevolveAxisLine(1.0, 0.0, 0.0, 1.0))
    }
    c("revolve.profileline.diagonal") {
        OcctKernel.revolveProfile(rect(2.0, 0.0, 3.0, 1.0), axis = RevolveAxisLine(0.0, 0.0, 1.0, 1.0))
    }
    c("revolve.profilenamed.shortedge.1e-5") {
        OcctKernel.revolveProfileNamed(shortEdgePentagon(1e-5, dx = 1.0), sources = listOf(ProfileVertex(0))).shape
    }
    c("revolve.regionnamed.hole.1e-6") {
        OcctKernel
            .revolveRegionNamed(
                region(rectLoop(1.0, 0.0, 3.0, 2.0), circleLoop(2.0, 1.0, 1e-6)),
                sources = listOf(RegionEdge(0, 0)),
            ).shape
    }
    c("revolve.regions.tinycircle.1e-6") {
        OcctKernel.revolveRegions(
            listOf(region(rectLoop(1.0, 0.0, 2.0, 1.0)), region(circleLoop(5.0, 0.0, 1e-6))),
        )
    }

    // ---- primitives ----
    for ((n, s) in TINY_LADDER + listOf("1e-7" to 1e-7)) {
        c("primitive.box.s11.$n") { OcctKernel.makeBox(s, 1.0, 1.0) }
        c("primitive.box.sss.$n") { OcctKernel.makeBox(s, s, s) }
        c("primitive.cylinder.rs.$n") { OcctKernel.makeCylinder(s, 1.0) }
        c("primitive.cylinder.hs.$n") { OcctKernel.makeCylinder(1.0, s) }
        c("primitive.cone.rs.$n") { OcctKernel.makeCone(s, 0.0, 1.0) }
        c("primitive.sphere.$n") { OcctKernel.makeSphere(s) }
    }

    // ---- operations on the unit cube ----
    for ((n, s) in TINY_LADDER) {
        c("op.fillet.$n") { OcctKernel.fillet(unitBox(), 0, s) }
        c("op.chamfer.$n") { OcctKernel.chamfer(unitBox(), 0, s) }
        c("op.shell.$n") { OcctKernel.shell(unitBox(), listOf(0), s) }
        c("op.thicken.$n") { OcctKernel.thicken(unitBox(), listOf(0), s) }
        c("op.recess.$n") { OcctKernel.recess(unitBox(), listOf(0), s) }
        c("op.hole.diameter.$n") { OcctKernel.hole(unitBox(), s, 1.0, 0.5, 0.5, 1.0) }
        c("op.hole.depth.$n") { OcctKernel.hole(unitBox(), 0.1, s, 0.5, 0.5, 1.0) }
        c("op.hole.diameter1000.$n") {
            OcctKernel.hole(OcctKernel.makeBox(1000.0, 1000.0, 1000.0), s, 1000.0, 500.0, 500.0, 1000.0)
        }
        c("op.pocket.rect.$n") {
            val box = unitBox()
            OcctKernel.pocket(box, 0, PocketProfile.Rectangle(s, s), PocketDepth.Blind(0.5))
        }
        c("op.pocket.depth.$n") {
            val box = unitBox()
            OcctKernel.pocket(box, 0, PocketProfile.Rectangle(0.2, 0.2), PocketDepth.Blind(s))
        }
        c("op.boolean.cut.inside.$n") {
            OcctKernel.cut(unitBox(), OcctKernel.translate(OcctKernel.makeBox(s, s, s), 0.5, 0.5, 0.5))
        }
        c("op.boolean.cut.edge.$n") {
            OcctKernel.cut(
                unitBox(),
                OcctKernel.translate(OcctKernel.makeBox(s, s, s), 1.0 - s / 2, 1.0 - s / 2, 1.0 - s / 2),
            )
        }
        c("op.boolean.fuse.edge.$n") {
            OcctKernel.union(
                unitBox(),
                OcctKernel.translate(OcctKernel.makeBox(s, s, s), 1.0 - s / 2, 1.0 - s / 2, 1.0 - s / 2),
            )
        }
        c("op.boolean.common.edge.$n") {
            OcctKernel.common(
                unitBox(),
                OcctKernel.translate(OcctKernel.makeBox(s, s, s), 1.0 - s / 2, 1.0 - s / 2, 1.0 - s / 2),
            )
        }
        c("op.mirror.$n") { OcctKernel.mirror(OcctKernel.makeBox(s, s, s), 0.0, 0.0, 0.0, 1.0, 0.0, 0.0) }
    }
    for (f in 0..5) {
        c("op.draft.face$f.1e-3deg") {
            OcctKernel.draft(unitBox(), listOf(f), 1e-3, NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3(0.0, 0.0, 1.0)))
        }
    }
    c("op.scale.1e-6") { OcctKernel.scale(unitBox(), 1e-6) }
    c("op.scale.1e-5") { OcctKernel.scale(unitBox(), 1e-5) }

    // ---- feature rebuild path ----
    for (n in listOf("1e-5", "1e-6")) {
        val s = TINY_LADDER.first { it.first == n }.second
        c("rebuild.extruderegion.hole.$n") {
            FeatureRebuilder.rebuild(FeatureSequence(listOf(ExtrudeRegionFeature(squareWithHole(1.0, s), 1.0)))).final
        }
    }

    // ---- direct native calls past the Kotlin guard ----
    for ((n, s) in TINY_LADDER.filter { it.first in setOf("1e-5", "1e-6", "2e-7") }) {
        c("native.extruderegion.hole.$n") {
            val (sizes, kinds, data) = encodeRegion(squareWithHole(1.0, s))
            OcctKernel.availability()
            OcctShapeFromHandle.wrap(OcctBridge.nativeExtrudeRegion(sizes, kinds, data, 1.0))
        }
        c("native.revolveregion.circle.$n") {
            val (sizes, kinds, data) = encodeRegion(region(circleLoop(1.0, 0.0, s)))
            OcctKernel.availability()
            OcctShapeFromHandle.wrap(OcctBridge.nativeRevolveRegion(sizes, kinds, data, 360.0, 1))
        }
    }
    return cases
}
