package dev.kstep.desktop.pick

import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh
import dev.kstep.render.section.UncapReason
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

private val L =
    doubleArrayOf(20.0, 20.0, 80.0, 20.0, 80.0, 50.0, 50.0, 50.0, 50.0, 80.0, 20.0, 80.0)

private fun contour(
    keep: ContourKeep,
    axis: Int = 2,
    points: DoubleArray = L,
) = SectionState(SectionMode.Contour, contourAxis = axis, contourPoints = points, contourKeep = keep)

private fun cut(
    scene: Pair<ColoredMesh, PartTable>,
    state: SectionState,
    hidden: BooleanArray? = null,
    check: () -> Unit = {},
) = sectionScene(scene.first, scene.second, SectionFrame.of(scene.first.mesh, scene.second)!!, state, hidden, check)

private fun point(
    c: DoubleArray,
    t: Int,
    k: Int,
) = DoubleArray(3) { c[t * 9 + k * 3 + it] }

private fun cross(
    a: DoubleArray,
    b: DoubleArray,
) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

private fun minus(
    a: DoubleArray,
    b: DoubleArray,
) = DoubleArray(3) { a[it] - b[it] }

private fun volume(result: SectionResult): Double {
    val c = result.mesh.mesh.coordinates
    return (0 until result.mesh.mesh.triangleCount).sumOf { t ->
        val n = cross(point(c, t, 1), point(c, t, 2))
        val a = point(c, t, 0)
        a[0] * n[0] + a[1] * n[1] + a[2] * n[2]
    } / 6.0
}

/** Every edge has exactly one partner in the other direction, points welded with [tolerance]. */
private fun openEdges(
    result: SectionResult,
    tolerance: Double,
): Int {
    val c = result.mesh.mesh.coordinates
    val points = ArrayList<DoubleArray>()

    fun id(p: DoubleArray): Int {
        val found = points.indexOfFirst { q -> (0..2).all { abs(q[it] - p[it]) <= tolerance } }
        if (found >= 0) return found
        points += p
        return points.size - 1
    }
    val edges = HashMap<Pair<Int, Int>, Int>()
    for (t in 0 until result.mesh.mesh.triangleCount) {
        val ids = IntArray(3) { id(point(c, t, it)) }
        for (k in 0 until 3) edges.merge(ids[k] to ids[(k + 1) % 3], 1, Int::plus)
    }
    return edges.count { (e, n) -> n != 1 || edges[e.second to e.first] != 1 }
}

/** Twice checked: the cap triangles of the L walls have the area of the outline times the height. */
private fun capArea(result: SectionResult): Double {
    val c = result.mesh.mesh.coordinates
    return (0 until result.mesh.mesh.triangleCount).filter { isCap(result, it) }.sumOf { t ->
        val n = cross(minus(point(c, t, 1), point(c, t, 0)), minus(point(c, t, 2), point(c, t, 0)))
        sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]) / 2.0
    }
}

private fun isCap(
    result: SectionResult,
    t: Int,
) = result.capFlags[t].toInt() and SectionResult.CAP != 0

/** Whether (u, v) lies on the L outline of a cube of 10. */
private fun onOutline(
    u: Double,
    v: Double,
): Boolean =
    (0 until 6).any { i ->
        val j = (i + 1) % 6
        val au = L[i * 2] / 10
        val av = L[i * 2 + 1] / 10
        val bu = L[j * 2] / 10
        val bv = L[j * 2 + 1] / 10
        abs((bu - au) * (v - av) - (bv - av) * (u - au)) < 1e-6 &&
            u in minOf(au, bu) - 1e-6..maxOf(au, bu) + 1e-6 &&
            v in minOf(av, bv) - 1e-6..maxOf(av, bv) + 1e-6
    }

class SectionContourMeshTest :
    StringSpec({
        val cube = TestScenes.scene(SectionSolids.cube())
        val diagonal = sqrt(300.0)

        "an L contour splits a cube into 27 and 73 percent, closed and capped on every axis".config(
            timeout = 120.seconds,
        ) {
            for (axis in 0..2) {
                for (keep in ContourKeep.entries) {
                    withClue("axis $axis $keep") {
                        val result = cut(cube, contour(keep, axis))
                        val expected = if (keep == ContourKeep.Inside) 270.0 else 730.0
                        volume(result) shouldBe (expected plusOrMinus expected * 1e-6)
                        openEdges(result, 1e-9 * diagonal) shouldBe 0
                        result.uncapped.shouldBeEmpty()
                        // the outline has length 24, the cube height 10
                        capArea(result) shouldBe (240.0 plusOrMinus 1e-6)
                    }
                }
            }
        }

        "edges flush with the faces of the model and a hollow part".config(timeout = 60.seconds) {
            val half = doubleArrayOf(0.0, 0.0, 50.0, 0.0, 50.0, 100.0, 0.0, 100.0)
            for (keep in ContourKeep.entries) {
                val result = cut(cube, contour(keep, points = half))
                volume(result) shouldBe (500.0 plusOrMinus 1e-6)
                openEdges(result, 1e-9 * diagonal) shouldBe 0
                result.uncapped.shouldBeEmpty()
            }
            // square tube along x, outer side 8 and inner side 4, cut by the L on the face across x
            val tube = TestScenes.scene(SectionSolids.tube())
            val inside = cut(tube, contour(ContourKeep.Inside, axis = 0))
            val outside = cut(tube, contour(ContourKeep.Outside, axis = 0))
            volume(inside) + volume(outside) shouldBe (480.0 plusOrMinus 1e-6)
            openEdges(inside, 1e-7 * diagonal) shouldBe 0
            openEdges(outside, 1e-7 * diagonal) shouldBe 0
            inside.uncapped.shouldBeEmpty()
            outside.uncapped.shouldBeEmpty()
        }

        "a clockwise contour cuts the same".config(timeout = 60.seconds) {
            val reversed = DoubleArray(L.size) { L[(L.size / 2 - 1 - it / 2) * 2 + it % 2] }
            volume(cut(cube, contour(ContourKeep.Inside, points = reversed))) shouldBe (270.0 plusOrMinus 1e-6)
        }

        "caps lie exactly on the polygon walls, face the removed side and outline only real edges".config(
            timeout = 60.seconds,
        ) {
            for (keep in ContourKeep.entries) {
                val result = cut(cube, contour(keep))
                val c = result.mesh.mesh.coordinates
                for (t in 0 until result.mesh.mesh.triangleCount) {
                    val p = List(3) { point(c, t, it) }
                    val inWall =
                        onOutline((p[0][0] + p[1][0] + p[2][0]) / 3, (p[0][1] + p[1][1] + p[2][1]) / 3) &&
                            p.all { onOutline(it[0], it[1]) } &&
                            abs(cross(minus(p[1], p[0]), minus(p[2], p[0]))[2]) < 1e-9
                    isCap(result, t) shouldBe inWall
                    if (inWall) {
                        // a step along the normal leaves the body that is kept
                        val n = cross(minus(p[1], p[0]), minus(p[2], p[0]))
                        val length = sqrt(n[0] * n[0] + n[1] * n[1])
                        val u = (p[0][0] + p[1][0] + p[2][0]) / 3 + 0.01 * n[0] / length
                        val v = (p[0][1] + p[1][1] + p[2][1]) / 3 + 0.01 * n[1] / length
                        val inL = u in 2.0..8.0 && v in 2.0..8.0 && !(u > 5.0 && v > 5.0)
                        inL shouldBe (keep == ContourKeep.Outside)
                    }
                    for (k in 0 until 3) {
                        if (result.capFlags[t].toInt() and (2 shl k) == 0) continue
                        val a = p[k]
                        val b = p[(k + 1) % 3]
                        val middle = DoubleArray(3) { (a[it] + b[it]) / 2 }
                        onOutline(middle[0], middle[1]) shouldBe true
                    }
                }
            }
        }

        "a part the contour does not touch stays whole or goes as a whole".config(timeout = 60.seconds) {
            val inner = SectionSolids.box(3.0, 3.0, 0.0, 4.5, 4.5, 1.0)
            val far = SectionSolids.box(8.5, 8.5, 0.0, 9.5, 9.5, 1.0)
            val scene = TestScenes.scene(inner, far)
            // the L of the face 0..10
            val frame = SectionFrame(DoubleArray(3), doubleArrayOf(10.0, 10.0, 10.0))
            val inside = sectionScene(scene.first, scene.second, frame, contour(ContourKeep.Inside))
            inside.pickParts!!.parts.map { it.triangleCount } shouldBe listOf(12, 0)
            val outside = sectionScene(scene.first, scene.second, frame, contour(ContourKeep.Outside))
            outside.pickParts!!.parts.map { it.triangleCount } shouldBe listOf(0, 12)
            inside.uncapped.shouldBeEmpty()
            outside.uncapped.shouldBeEmpty()
        }

        "the source mesh and its table stay as they are".config(timeout = 60.seconds) {
            val coordinates =
                cube.first.mesh.coordinates
                    .copyOf()
            val owners = cube.second.triangleToPartArray().copyOf()
            cut(cube, contour(ContourKeep.Outside))
            cube.first.mesh.coordinates
                .contentEquals(coordinates) shouldBe true
            cube.second.triangleToPartArray().contentEquals(owners) shouldBe true
            cube.second.parts
                .single()
                .bboxMax[0] shouldBe 10.0
        }

        "an open mesh is cut without any cap".config(timeout = 60.seconds) {
            val open = TestScenes.scene(SectionSolids.cube().copyOfRange(18, 108))
            for (keep in ContourKeep.entries) {
                val result = cut(open, contour(keep, axis = 0))
                result.uncappedReason shouldBe mapOf(0 to UncapReason.OPEN_MESH)
                result.capFlags.count { it.toInt() and SectionResult.CAP != 0 } shouldBe 0
                (result.mesh.mesh.triangleCount > 0) shouldBe true
            }
        }

        "a star with 64 corners".config(timeout = 120.seconds) {
            val star =
                DoubleArray(128) {
                    val angle = 2.0 * Math.PI * (it / 2) / 64
                    val radius = if ((it / 2) % 2 == 0) 45.0 else 20.0
                    50.0 + radius * if (it % 2 == 0) cos(angle) else sin(angle)
                }
            val checked = (ContourRules.validate(star) as ContourCheck.Ok)
            val inside = cut(cube, contour(ContourKeep.Inside, points = star))
            val outside = cut(cube, contour(ContourKeep.Outside, points = star))
            volume(inside) shouldBe (checked.areaPercent * 10.0 plusOrMinus 1e-5)
            volume(inside) + volume(outside) shouldBe (1000.0 plusOrMinus 1e-5)
            openEdges(inside, 1e-7 * diagonal) shouldBe 0
            openEdges(outside, 1e-7 * diagonal) shouldBe 0
            inside.uncapped.shouldBeEmpty()
            outside.uncapped.shouldBeEmpty()
        }

        "an empty contour cuts nothing, hidden parts are left out and a cancel comes through".config(
            timeout = 60.seconds,
        ) {
            val none = SectionState(SectionMode.Contour)
            none.cuts shouldBe false
            cut(cube, none).mesh.mesh.triangleCount shouldBe 12
            cut(cube, contour(ContourKeep.Outside), hidden = booleanArrayOf(true)).mesh.mesh.triangleCount shouldBe 0
            var calls = 0
            shouldThrow<InterruptedException> {
                cut(cube, contour(ContourKeep.Outside), check = { if (++calls > 5) throw InterruptedException() })
            }
        }

        "a face without size cannot be cut".config(timeout = 60.seconds) {
            val flat = TestScenes.scene(TestScenes.triangle(0.0, 0.0, 0.0))
            shouldThrow<IllegalStateException> { cut(flat, contour(ContourKeep.Outside, axis = 0)) }
        }
    })
