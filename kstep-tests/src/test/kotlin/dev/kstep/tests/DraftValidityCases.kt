package dev.kstep.tests

import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Point3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.tan

/** Outcome of one draft validity case (ADR-0122). */
internal enum class DraftOutcome {
    CONSISTENT,
    REJECTED,
    GEOMETRY_ERROR,
    WRONG_ACCEPTED,
    EMPTY,
    CRASH,
    HANG,
    UNEXPECTED,
}

/** The input body of a case and the result of the draft; both are closed by the caller. */
internal class DraftRun(
    val original: OcctShape,
    val result: OcctShape,
)

/**
 * One case of the planar-draft validity matrix. The ids equal the ids of the C++ spike
 * (`scripts/interop/verify-face-ops-naming.sh --spike-h2`). [expectedVolume] is the analytic volume where one exists.
 * [expectShrink] is 1 if the draft may only remove material, -1 if it may only add material and 0 if neither holds
 * (mixed sides, faces not parallel to the pull direction); it enables the containment check.
 */
internal class DraftValidityCase(
    val id: String,
    val expectedVolume: Double? = null,
    val expectShrink: Int = 0,
    val run: () -> DraftRun,
)

private class Stage(
    val faces: (OcctShape) -> List<Int>,
    val angle: Double,
    val originZ: Double,
    val pull: Direction3,
)

private fun tanDeg(deg: Double) = tan(deg * PI / 180.0)

private fun frustum(
    a: Double,
    b: Double,
    h: Double,
    deg: Double,
): Double? {
    val k = tanDeg(deg)
    val d = h * k
    if (!(a - 2 * d > 0 && b - 2 * d > 0)) return null
    return a * b * h - k * (a + b) * h * h + 4.0 / 3.0 * k * k * h * h * h
}

private fun wallVolume(
    t: Double,
    h: Double,
    zn: Double,
    deg: Double,
): Double? {
    val k = tanDeg(deg)
    if (!(t - 2 * k * (h - zn) > 0 && t - 2 * k * (0 - zn) > 0)) return null
    return 40.0 * h * (t - k * (h - 2 * zn))
}

/** Planar face with this outward normal, optionally on the plane at offset [d] along it. */
private fun faceWith(
    s: OcctShape,
    nx: Double,
    ny: Double,
    nz: Double,
    d: Double? = null,
): Int =
    s.faces
        .first { f ->
            val n = f.normal
            f.kind == FaceKind.PLANE &&
                n != null &&
                n.x * nx + n.y * ny + n.z * nz > 1 - 1e-9 &&
                (d == null || abs(n.x * f.centroid.x + n.y * f.centroid.y + n.z * f.centroid.z - d) < 1e-6)
        }.index

private fun sides(s: OcctShape) =
    s.faces
        .filter {
            it.kind == FaceKind.PLANE && abs(it.normal!!.z) < 0.5
        }.map { it.index }

private fun slanted(s: OcctShape) =
    s.faces
        .filter {
            it.kind == FaceKind.PLANE && abs(it.normal!!.z) < 0.9
        }.map { it.index }

private fun longSides(s: OcctShape) = listOf(faceWith(s, 0.0, 1.0, 0.0), faceWith(s, 0.0, -1.0, 0.0))

private fun slantedLong(s: OcctShape) =
    s.faces
        .filter {
            it.kind == FaceKind.PLANE &&
                abs(
                    it.normal!!.z,
                ) < 0.9 &&
                abs(it.normal!!.y) > 0.5
        }.map { it.index }

private fun box(
    a: Double,
    b: Double,
    c: Double,
) = OcctKernel.makeBox(a, b, c)

private fun subtract(
    body: OcctShape,
    tool: OcctShape,
    x: Double,
    y: Double,
    z: Double,
): OcctShape = OcctKernel.translate(tool, x, y, z).use { moved -> OcctKernel.cut(body, moved) }

private fun filletVertical(
    s: OcctShape,
    r: Double,
): OcctShape =
    OcctKernel.fillet(
        s,
        s.edges.filter { it.kind == EdgeKind.LINE && abs(it.start.z - it.end.z) > 1.0 }.map { it.index },
        r,
    )

private fun filletTop(
    s: OcctShape,
    r: Double,
): OcctShape =
    OcctKernel.fillet(
        s,
        s.edges
            .filter {
                it.kind == EdgeKind.LINE && abs(it.start.z - 20.0) < 1e-6 && abs(it.end.z - 20.0) < 1e-6
            }.map { it.index },
        r,
    )

private fun applyStages(
    original: OcctShape,
    stages: List<Stage>,
): DraftRun {
    var current = original
    for ((i, st) in stages.withIndex()) {
        val next =
            OcctKernel.draft(
                current,
                st.faces(current),
                st.angle,
                NeutralPlane(Point3(0.0, 0.0, st.originZ), st.pull),
            )
        if (i > 0) current.close()
        current = next
    }
    return DraftRun(original, current)
}

/** All cases; the ids and bodies mirror the spike (ADR-0122). */
internal fun draftValidityCases(): List<DraftValidityCase> {
    val cases = ArrayList<DraftValidityCase>()
    val up = Direction3.Z

    fun shrinkOf(
        angle: Double,
        above: Boolean = true,
    ) = if (above == (angle > 0)) 1 else -1

    fun add(
        id: String,
        vExp: Double?,
        expectShrink: Int,
        body: () -> OcctShape,
        vararg stages: Stage,
    ) {
        cases.add(DraftValidityCase(id, vExp, expectShrink) { applyStages(body(), stages.toList()) })
    }

    fun num(a: Double) = if (a == a.toLong().toDouble()) a.toLong().toString() else a.toString()

    val wall = { box(40.0, 2.0, 40.0) }
    for (a in listOf(1.0, 1.4, 1.5, 5.0, 20.0, 44.9, -5.0, -44.9)) {
        add("W.${num(a)}", wallVolume(2.0, 40.0, 0.0, a), shrinkOf(a), wall, Stage(::longSides, a, 0.0, up))
    }
    add("W.one.5", null, 1, wall, Stage({ listOf(faceWith(it, 0.0, 1.0, 0.0)) }, 5.0, 0.0, up))
    for (a in listOf(
        5.0,
        -5.0,
    )) {
        add(
            "W.top.${num(a)}",
            wallVolume(2.0, 40.0, 40.0, a),
            shrinkOf(a, above = false),
            wall,
            Stage(::longSides, a, 40.0, up),
        )
    }
    for (a in listOf(
        5.0,
        -5.0,
        20.0,
        -20.0,
    )) {
        add("W.mid.${num(a)}", wallVolume(2.0, 40.0, 20.0, a), 0, wall, Stage(::longSides, a, 20.0, up))
    }

    val b = { box(40.0, 30.0, 20.0) }
    for (a in listOf(
        5.0,
        30.0,
        44.9,
        -5.0,
        -30.0,
        -44.9,
    )) {
        add("A.${num(a)}", frustum(40.0, 30.0, 20.0, a), shrinkOf(a), b, Stage(::sides, a, 0.0, up))
    }
    add("A.cross", null, 1, { box(40.0, 10.0, 20.0) }, Stage(::sides, 20.0, 0.0, up))

    val roundedVertical = { filletVertical(box(40.0, 30.0, 20.0), 4.0) }
    for (a in listOf(5.0, 20.0, 44.9)) add("F.vert.${num(a)}", null, 1, roundedVertical, Stage(::sides, a, 0.0, up))
    for (a in listOf(5.0, 20.0)) {
        add("F.top.${num(a)}", null, 1, {
            filletTop(box(40.0, 30.0, 20.0), 4.0)
        }, Stage({ listOf(faceWith(it, 1.0, 0.0, 0.0)) }, a, 0.0, up))
    }
    add("F.thin.5", null, 1, { filletVertical(box(40.0, 2.0, 40.0), 0.9) }, Stage(::sides, 5.0, 0.0, up))

    add("R.up.5", frustum(40.0, 30.0, 20.0, 5.0), 1, b, Stage(::sides, 5.0, 0.0, up))
    add("R.down.-5", null, 1, b, Stage(::sides, -5.0, 0.0, Direction3.NEG_Z))
    add("R.down.5", null, -1, b, Stage(::sides, 5.0, 0.0, Direction3.NEG_Z))
    add(
        "R.skew.5",
        null,
        0,
        b,
        Stage(
            ::sides,
            5.0,
            0.0,
            Direction3(
                0.0,
                kotlin.math.sin(10 * PI / 180),
                kotlin.math.cos(
                    10 * PI / 180,
                ),
            ),
        ),
    )

    for (a in listOf(
        1e-3,
        1.0001e-3,
        44.999,
        -44.999,
    )) {
        add("L.$a", frustum(40.0, 30.0, 20.0, a), shrinkOf(a), b, Stage(::sides, a, 0.0, up))
    }
    add("L.small.44.999", null, 1, { box(1.0, 1.0, 1.0) }, Stage(::sides, 44.999, 0.0, up))
    add("L.far.1e-3", null, 1, b, Stage(::sides, 1e-3, -1000.0, up))
    add("L.far.5", null, 1, b, Stage(::sides, 5.0, -1000.0, up))

    val lPrism = {
        OcctKernel
            .translate(
                box(15.0, 15.0, 20.0),
                0.0,
                15.0,
                0.0,
            ).use { top -> box(40.0, 15.0, 20.0).use { low -> OcctKernel.union(low, top) } }
    }
    val lOuter = { s: OcctShape ->
        listOf(
            faceWith(s, 0.0, -1.0, 0.0, 0.0),
            faceWith(s, 1.0, 0.0, 0.0, 40.0),
            faceWith(s, 0.0, 1.0, 0.0, 30.0),
            faceWith(s, -1.0, 0.0, 0.0, 0.0),
        )
    }
    val lInner = { s: OcctShape -> listOf(faceWith(s, 0.0, 1.0, 0.0, 15.0), faceWith(s, 1.0, 0.0, 0.0, 15.0)) }
    for (a in listOf(10.0, 30.0, -10.0, -30.0)) {
        add("K.Lout.${num(a)}", null, shrinkOf(a), lPrism, Stage(lOuter, a, 0.0, up))
        add("K.Lin.${num(a)}", null, shrinkOf(a), lPrism, Stage(lInner, a, 0.0, up))
    }
    add("K.Lin.-44.9", null, -1, lPrism, Stage(lInner, -44.9, 0.0, up))
    add("K.Lin.44.9", null, 1, lPrism, Stage(lInner, 44.9, 0.0, up))

    val uBody = {
        box(
            40.0,
            30.0,
            20.0,
        ).use { base ->
            box(
                10.0,
                32.0,
                16.0,
            ).use { slot -> OcctKernel.translate(slot, 15.0, -1.0, 5.0).use { m -> OcctKernel.cut(base, m) } }
        }
    }
    val slotWalls = { s: OcctShape -> listOf(faceWith(s, 1.0, 0.0, 0.0, 15.0), faceWith(s, -1.0, 0.0, 0.0, -25.0)) }
    for (a in listOf(
        -10.0,
        -20.0,
        -44.9,
        10.0,
    )) {
        add("K.U.${num(a)}", null, shrinkOf(a), uBody, Stage(slotWalls, a, 5.0, up))
    }

    val pocketBody = {
        box(40.0, 30.0, 20.0).use { base -> box(19.5, 20.0, 22.0).use { tool -> subtract(base, tool, 0.5, 5.0, -1.0) } }
    }
    val pocketWalls = { s: OcctShape ->
        listOf(
            faceWith(s, 1.0, 0.0, 0.0, 0.5),
            faceWith(s, -1.0, 0.0, 0.0, -20.0),
            faceWith(s, 0.0, 1.0, 0.0, 5.0),
            faceWith(s, 0.0, -1.0, 0.0, -25.0),
        )
    }
    for (a in listOf(
        5.0,
        30.0,
        -5.0,
        -30.0,
    )) {
        add("K.pocket.${num(a)}", null, shrinkOf(a), pocketBody, Stage(pocketWalls, a, 0.0, up))
    }

    val webBody = {
        box(40.0, 30.0, 20.0).use { base ->
            box(14.75, 20.0, 22.0).use { tool ->
                subtract(base, tool, 5.0, 5.0, -1.0).use { one -> subtract(one, tool, 20.25, 5.0, -1.0) }
            }
        }
    }
    val webWalls = { s: OcctShape -> listOf(faceWith(s, -1.0, 0.0, 0.0, -19.75), faceWith(s, 1.0, 0.0, 0.0, 20.25)) }
    for (a in listOf(
        5.0,
        30.0,
        -5.0,
        -30.0,
    )) {
        add("K.web.${num(a)}", null, shrinkOf(a), webBody, Stage(webWalls, a, 0.0, up))
    }

    add("S.2x30", frustum(40.0, 30.0, 20.0, 30.0), 0, b, Stage(::sides, 30.0, 0.0, up), Stage(::slanted, 30.0, 0.0, up))
    add(
        "S.3x20",
        frustum(40.0, 30.0, 20.0, 20.0),
        0,
        b,
        Stage(::sides, 20.0, 0.0, up),
        Stage(::slanted, 20.0, 0.0, up),
        Stage(::slanted, 20.0, 0.0, up),
    )
    add(
        "S.back",
        frustum(40.0, 30.0, 20.0, -30.0),
        0,
        b,
        Stage(::sides, 30.0, 0.0, up),
        Stage(::slanted, -30.0, 0.0, up),
    )
    add(
        "S.thin.1x2",
        wallVolume(2.0, 40.0, 0.0, 1.0),
        0,
        wall,
        Stage(::longSides, 1.0, 0.0, up),
        Stage(::slantedLong, 1.0, 0.0, up),
    )
    add(
        "S.thin.1x3",
        wallVolume(2.0, 40.0, 0.0, 1.0),
        0,
        wall,
        Stage(::longSides, 1.0, 0.0, up),
        Stage(::slantedLong, 1.0, 0.0, up),
        Stage(::slantedLong, 1.0, 0.0, up),
    )

    // T: thicken (offset outwards); a measurement only, see the open point in ADR-0122
    for ((id, d, floor) in listOf(
        Triple("T.floor.2", 2.0, true),
        Triple("T.floor.10", 10.0, true),
        Triple("T.floor.15", 15.0, true),
        Triple("T.floor.20", 20.0, true),
        Triple("T.wall.4", 4.0, false),
        Triple("T.wall.10", 10.0, false),
        Triple("T.wall.12", 12.0, false),
    )) {
        cases.add(
            DraftValidityCase(id, null, -1) {
                val body = uBody()
                val face = if (floor) faceWith(body, 0.0, 0.0, 1.0, 5.0) else faceWith(body, 1.0, 0.0, 0.0, 15.0)
                DraftRun(body, OcctKernel.thicken(body, listOf(face), d))
            },
        )
    }
    return cases
}
