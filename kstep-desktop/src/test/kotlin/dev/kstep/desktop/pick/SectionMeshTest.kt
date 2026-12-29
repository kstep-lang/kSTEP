package dev.kstep.desktop.pick

import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.section.MAX_CAP_LOOP_VERTICES
import dev.kstep.render.section.UncapReason
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

private const val TOLERANCE = 1e-9

private fun cut(
    scene: Pair<ColoredMesh, PartTable>,
    state: SectionState,
    hidden: BooleanArray? = null,
) = sectionScene(scene.first, scene.second, SectionFrame.of(scene.first.mesh, scene.second)!!, state, hidden)

private fun plane(
    mode: SectionMode,
    percent: Double,
    keep: SectionKeep = SectionKeep.Below,
) = SectionState(mode, percent, keep)

private fun corner(
    c: DoubleArray,
    t: Int,
    k: Int,
) = Triple(c[t * 9 + k * 3], c[t * 9 + k * 3 + 1], c[t * 9 + k * 3 + 2])

private fun volume(mesh: ColoredMesh): Double {
    val c = mesh.mesh.coordinates
    var sum = 0.0
    for (t in 0 until mesh.mesh.triangleCount) {
        val (ax, ay, az) = corner(c, t, 0)
        val (bx, by, bz) = corner(c, t, 1)
        val (cx, cy, cz) = corner(c, t, 2)
        sum += ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz) + az * (bx * cy - by * cx)
    }
    return sum / 6.0
}

private fun capArea(result: SectionResult): Double {
    val c = result.mesh.mesh.coordinates
    var sum = 0.0
    for (t in 0 until result.mesh.mesh.triangleCount) {
        if (result.capFlags[t].toInt() and SectionResult.CAP == 0) continue
        val (ax, ay, az) = corner(c, t, 0)
        val (bx, by, bz) = corner(c, t, 1)
        val (cx, cy, cz) = corner(c, t, 2)
        val nx = (by - ay) * (cz - az) - (bz - az) * (cy - ay)
        val ny = (bz - az) * (cx - ax) - (bx - ax) * (cz - az)
        val nz = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        sum += 0.5 * sqrt(nx * nx + ny * ny + nz * nz)
    }
    return sum
}

/** Closed and consistently oriented: every directed edge has exactly one partner in the other direction. */
private fun isClosed(mesh: ColoredMesh): Boolean {
    val c = mesh.mesh.coordinates
    val edges = HashMap<Pair<List<Long>, List<Long>>, Int>()

    fun key(
        t: Int,
        k: Int,
    ) = corner(c, t, k).toList().map { Math.round(it.toString().toDouble() * 1e6) }
    for (t in 0 until mesh.mesh.triangleCount) {
        for (k in 0 until 3) edges.merge(key(t, k) to key(t, (k + 1) % 3), 1, Int::plus)
    }
    return edges.all { (edge, count) -> count == 1 && edges[edge.second to edge.first] == 1 }
}

private fun caps(result: SectionResult) = result.capFlags.count { it.toInt() and SectionResult.CAP != 0 }

class SectionMeshTest :
    StringSpec({
        val cube = TestScenes.scene(SectionSolids.cube())

        "a cube cut across x is closed with exactly one cap of the cross section".config(timeout = 60.seconds) {
            val before =
                cube.first.mesh.coordinates
                    .copyOf()
            val owners = cube.second.triangleToPartArray().copyOf()
            val result = cut(cube, plane(SectionMode.X, 40.0))
            capArea(result) shouldBe (100.0 plusOrMinus TOLERANCE)
            volume(result.mesh) shouldBe (400.0 plusOrMinus TOLERANCE)
            isClosed(result.mesh) shouldBe true
            result.uncapped.shouldBeEmpty()
            val part = result.pickParts!!.parts.single()
            part.triangleCount shouldBe result.mesh.mesh.triangleCount
            part.bboxMax[0] shouldBe (4.0 plusOrMinus TOLERANCE)
            // the source is untouched
            cube.first.mesh.coordinates
                .contentEquals(before) shouldBe true
            cube.second.triangleToPartArray().contentEquals(owners) shouldBe true
            cube.second.parts
                .single()
                .bboxMax[0] shouldBe 10.0
        }

        "keeping the other side gives the rest".config(timeout = 60.seconds) {
            val result = cut(cube, plane(SectionMode.X, 40.0, SectionKeep.Above))
            volume(result.mesh) shouldBe (600.0 plusOrMinus TOLERANCE)
            capArea(result) shouldBe (100.0 plusOrMinus TOLERANCE)
            isClosed(result.mesh) shouldBe true
        }

        "every axis works and the cap winds outwards".config(timeout = 60.seconds) {
            listOf(SectionMode.X, SectionMode.Y, SectionMode.Z).forEach { mode ->
                SectionKeep.entries.forEach { keep ->
                    val result = cut(cube, plane(mode, 25.0, keep))
                    volume(result.mesh) shouldBe
                        ((if (keep == SectionKeep.Below) 250.0 else 750.0) plusOrMinus TOLERANCE)
                    isClosed(result.mesh) shouldBe true
                }
            }
        }

        "a tube gets a cap with a hole".config(timeout = 60.seconds) {
            val tube = TestScenes.scene(SectionSolids.tube())
            val result = cut(tube, plane(SectionMode.X, 50.0))
            result.uncapped.shouldBeEmpty()
            capArea(result) shouldBe ((64.0 - 16.0) plusOrMinus TOLERANCE)
            volume(result.mesh) shouldBe (5.0 * 48.0 plusOrMinus TOLERANCE)
            isClosed(result.mesh) shouldBe true
        }

        "two separate cubes in one part get two caps".config(timeout = 60.seconds) {
            val two =
                TestScenes.scene(
                    SectionSolids.cube(4.0) + SectionSolids.box(0.0, 6.0, 0.0, 4.0, 10.0, 4.0),
                )
            val result = cut(two, plane(SectionMode.X, 50.0))
            capArea(result) shouldBe (32.0 plusOrMinus TOLERANCE)
            // each square outline has eight points (the face diagonals cross it), so six triangles
            caps(result) shouldBe 12
            isClosed(result.mesh) shouldBe true
        }

        "nested solids follow the even-odd rule".config(timeout = 60.seconds) {
            // a hole is a surface wound inwards
            val inner = SectionSolids.box(2.0, 2.0, 2.0, 8.0, 8.0, 8.0)
            val reversed = DoubleArray(inner.size)
            for (t in 0 until inner.size / 9) {
                for (k in 0 until 3) {
                    inner.copyInto(
                        reversed,
                        t * 9 + k * 3,
                        t * 9 + (2 - k) * 3,
                        t * 9 + (2 - k) * 3 + 3,
                    )
                }
            }
            val hollow = TestScenes.scene(SectionSolids.cube() + reversed)
            val result = cut(hollow, plane(SectionMode.Z, 50.0))
            capArea(result) shouldBe (64.0 plusOrMinus TOLERANCE)
            isClosed(result.mesh) shouldBe true
        }

        "an open mesh is clipped but gets no cap".config(timeout = 60.seconds) {
            // without the face y = 0
            val full = SectionSolids.cube()
            val open = TestScenes.scene(full.copyOfRange(0, 36) + full.copyOfRange(54, full.size))
            val result = cut(open, plane(SectionMode.X, 40.0))
            result.uncapped shouldBe listOf(0)
            result.uncappedReason shouldBe mapOf(0 to UncapReason.OPEN_MESH)
            caps(result) shouldBe 0
            result.pickParts!!.parts[0].bboxMax[0] shouldBe (4.0 plusOrMinus TOLERANCE)
        }

        "two cubes sharing an edge are not capped".config(timeout = 60.seconds) {
            val shared =
                TestScenes.scene(
                    SectionSolids.cube(5.0) + SectionSolids.box(0.0, 5.0, 5.0, 5.0, 10.0, 10.0),
                )
            val result = cut(shared, plane(SectionMode.X, 50.0))
            result.uncappedReason shouldBe mapOf(0 to UncapReason.NON_MANIFOLD)
            caps(result) shouldBe 0
        }

        "a section box is closed, holds its volume and marks the edges between its faces".config(timeout = 60.seconds) {
            val result = cut(cube, SectionState(SectionMode.Box))
            volume(result.mesh) shouldBe (125.0 plusOrMinus TOLERANCE)
            isClosed(result.mesh) shouldBe true
            result.uncapped.shouldBeEmpty()
            capArea(result) shouldBe (150.0 plusOrMinus TOLERANCE)
            val c = result.mesh.mesh.coordinates
            var marked = 0
            for (t in 0 until result.mesh.mesh.triangleCount) {
                for (k in 0 until 3) {
                    if (result.capFlags[t].toInt() and (2 shl k) == 0) continue
                    marked++
                    // a marked edge lies on an edge of the box: two coordinates are on a box face at both ends
                    val a = corner(c, t, k).toList()
                    val b = corner(c, t, (k + 1) % 3).toList()

                    fun same(
                        x: Double,
                        y: Double,
                    ) = kotlin.math.abs(x - y) < TOLERANCE
                    (0 until 3).count { same(a[it], b[it]) && (same(a[it], 2.5) || same(a[it], 7.5)) } shouldBe 2
                }
            }
            (marked > 0) shouldBe true
        }

        "a plane on a face of the model draws no face twice".config(timeout = 60.seconds) {
            val all = cut(cube, plane(SectionMode.X, 100.0))
            all.mesh.mesh.triangleCount shouldBe 12
            volume(all.mesh) shouldBe (1000.0 plusOrMinus TOLERANCE)
            isClosed(all.mesh) shouldBe true
            val none = cut(cube, plane(SectionMode.X, 0.0))
            none.mesh.mesh.triangleCount shouldBe 0
            none.pickParts!!
                .parts
                .single()
                .bboxMax[0] shouldBe 10.0
            val rest = cut(cube, plane(SectionMode.X, 0.0, SectionKeep.Above))
            volume(rest.mesh) shouldBe (1000.0 plusOrMinus TOLERANCE)
            isClosed(rest.mesh) shouldBe true
        }

        "hidden parts are not drawn and keep their entry".config(timeout = 60.seconds) {
            val two = TestScenes.scene(SectionSolids.cube(), SectionSolids.box(20.0, 0.0, 0.0, 30.0, 10.0, 10.0))
            val result = cut(two, plane(SectionMode.Z, 50.0), booleanArrayOf(true, false))
            val table = result.pickParts!!
            table.parts.map { it.name } shouldBe listOf("P0", "P1")
            table.parts[0].triangleCount shouldBe 0
            table.parts[1].firstTriangle shouldBe 0
            table.parts[1].triangleCount shouldBe result.mesh.mesh.triangleCount
            volume(result.mesh) shouldBe (500.0 plusOrMinus TOLERANCE)
            result.mesh.colorAt(0) shouldBe TestScenes.colorOf(1)
        }

        "without a part list the whole mesh is one part".config(timeout = 60.seconds) {
            val mesh = cube.first
            val result = sectionScene(mesh, null, SectionFrame.of(mesh.mesh, null)!!, plane(SectionMode.X, 40.0))
            result.pickParts shouldBe null
            volume(result.mesh) shouldBe (400.0 plusOrMinus TOLERANCE)
        }

        "non finite coordinates leave the part as it is".config(timeout = 60.seconds) {
            val broken = SectionSolids.cube().also { it[0] = Double.NaN }
            val scene = ExplodeScenes.scene(SectionSolids.cube(), broken)
            val frame = SectionFrame(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(10.0, 10.0, 10.0))
            val result = sectionScene(scene.first, scene.second, frame, plane(SectionMode.X, 40.0))
            result.uncappedReason shouldBe mapOf(1 to UncapReason.NOT_FINITE)
            result.pickParts!!.parts[1].triangleCount shouldBe 12
            val flat = SectionFrame(DoubleArray(3), DoubleArray(3))
            sectionScene(scene.first, scene.second, flat, plane(SectionMode.X, 40.0))
                .uncappedReason
                .values
                .toSet() shouldBe setOf(UncapReason.NOT_FINITE)
            SectionFrame.of(TriangleMesh(DoubleArray(9) { Double.NaN }), null) shouldBe null
        }

        "vertex normals are kept for all triangles and caps get the plane normal".config(timeout = 60.seconds) {
            val c = SectionSolids.cube()
            val normals = DoubleArray(c.size) { if (it % 3 == 2) 1.0 else 0.0 }
            val mesh =
                MeshComposition.mergeColored(
                    listOf(PlacedMesh(TriangleMesh(c, normals), color = MeshColor.NEUTRAL)),
                )
            val result = sectionScene(mesh, null, SectionFrame.of(mesh.mesh, null)!!, plane(SectionMode.X, 40.0))
            val out = result.mesh.mesh.vertexNormals!!
            out.size shouldBe result.mesh.mesh.coordinates.size
            for (t in 0 until result.mesh.mesh.triangleCount) {
                val expected =
                    if (result.capFlags[t].toInt() and SectionResult.CAP !=
                        0
                    ) {
                        listOf(1.0, 0.0, 0.0)
                    } else {
                        listOf(0.0, 0.0, 1.0)
                    }
                for (k in 0 until 3) corner(out, t, k).toList() shouldBe expected
            }
            cube.first.mesh.vertexNormals shouldBe null
        }

        "an outline with too many points is not capped".config(timeout = 120.seconds) {
            val prism = SectionSolids.openPrism(MAX_CAP_LOOP_VERTICES / 2 + 1)
            val scene = TestScenes.scene(prism)
            val result = cut(scene, plane(SectionMode.X, 50.0))
            result.uncappedReason shouldBe mapOf(0 to UncapReason.TOO_COMPLEX)
        }

        "a large round outline below the limit is capped".config(timeout = 120.seconds) {
            val scene = TestScenes.scene(SectionSolids.openPrism(2000))
            val result = cut(scene, plane(SectionMode.X, 50.0))
            result.uncapped.shouldBeEmpty()
            capArea(result) shouldNotBe 0.0
        }

        "cancelling stops the work".config(timeout = 60.seconds) {
            var calls = 0
            shouldThrow<IllegalStateException> {
                sectionScene(
                    cube.first,
                    cube.second,
                    SectionFrame.of(cube.first.mesh, cube.second)!!,
                    SectionState(SectionMode.Box),
                ) { if (++calls > 3) error("stop") }
            }
            calls shouldBe 4
        }

        "off changes nothing".config(timeout = 60.seconds) {
            val result = cut(cube, SectionState.OFF)
            result.mesh.mesh.coordinates
                .contentEquals(cube.first.mesh.coordinates) shouldBe true
            caps(result) shouldBe 0
        }

        "picking hits the right part and its cap after a cut".config(timeout = 60.seconds) {
            // P0 is hidden, so the triangle numbers of P1 move down
            val two = TestScenes.scene(SectionSolids.cube(), SectionSolids.box(20.0, 0.0, 0.0, 30.0, 10.0, 10.0))
            val result = cut(two, plane(SectionMode.Z, 50.0), booleanArrayOf(true, false))
            val index = PickIndex(result.mesh, result.pickParts!!)
            val down = doubleArrayOf(0.0, 0.0, -1.0)
            index.pick(Ray(doubleArrayOf(25.0, 5.0, 100.0), down)) shouldBe 1
            index.pick(Ray(doubleArrayOf(5.0, 5.0, 100.0), down)) shouldBe null
        }

        "cutting a large model stays fast".config(timeout = 120.seconds) {
            val boxes =
                Array(2000) { i ->
                    val x = (i % 100) * 3.0
                    val y = (i / 100) * 3.0
                    SectionSolids.box(x, y, 0.0, x + 2.0, y + 2.0, 2.0)
                }
            val scene = TestScenes.mesh(boxes.flatMap { it.asIterable() }.toDoubleArray())
            val frame = SectionFrame.of(scene.mesh, null)!!
            val start = System.nanoTime()
            val result = sectionScene(scene, null, frame, SectionState(SectionMode.Box))
            val box = (System.nanoTime() - start) / 1_000_000
            val half = sectionScene(scene, null, frame, plane(SectionMode.Z, 50.0))
            val cutZ = (System.nanoTime() - start) / 1_000_000 - box
            println("section of 24000 triangles: box $box ms, plane $cutZ ms")
            half.uncapped.shouldBeEmpty()
            result.uncapped.shouldBeEmpty()
        }

        "the state is validated with fixed texts" {
            val bad =
                listOf(
                    { SectionMachine.apply(SectionState.OFF, SectionMode.X, position = 100.5) } to
                        SectionMachine.BAD_POSITION,
                    { SectionMachine.apply(SectionState.OFF, SectionMode.X, position = Double.NaN) } to
                        SectionMachine.BAD_POSITION,
                    { SectionMachine.apply(SectionState.OFF, SectionMode.Box, boxMin = DoubleArray(2)) } to
                        SectionMachine.BAD_BOX,
                    {
                        SectionMachine.apply(
                            SectionState.OFF,
                            SectionMode.Box,
                            boxMin = doubleArrayOf(50.0, 0.0, 0.0),
                            boxMax = doubleArrayOf(50.5, 100.0, 100.0),
                        )
                    } to SectionMachine.BAD_SPAN,
                )
            bad.forEach { (call, text) -> shouldThrow<IllegalArgumentException> { call() }.message shouldBe text }
            SectionMachine.apply(SectionState.OFF, SectionMode.Off) shouldBe SectionState.OFF
            SectionMachine.withBoxSize(SectionState.OFF, 60.0).boxSizePercent shouldBe 60.0
            SectionState(boxMinPercent = doubleArrayOf(0.0, 25.0, 25.0)).boxSizePercent shouldBe null
            SectionMachine.flipped(SectionState.OFF).keep shouldBe SectionKeep.Above
            val huge =
                SectionFrame(doubleArrayOf(-Double.MAX_VALUE, 0.0, 0.0), doubleArrayOf(Double.MAX_VALUE, 1.0, 1.0))
            huge.world(0, 50.0) shouldBe 0.0
        }
    })
