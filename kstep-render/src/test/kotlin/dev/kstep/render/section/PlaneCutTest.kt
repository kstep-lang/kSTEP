package dev.kstep.render.section

import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.image.TriangleRasterizer
import dev.kstep.render.mesh.MeshProjection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

private const val RADIUS = 10.0
private const val HEIGHT = 40.0

/** A closed octahedron with outward faces; [skip] drops that many faces from the start (an open surface). */
private fun solid(skip: Int = 0): ColoredMesh {
    val values = ArrayList<Double>()
    for (sz in listOf(1.0, -1.0)) {
        for (sy in listOf(1.0, -1.0)) {
            for (sx in listOf(1.0, -1.0)) {
                val a = doubleArrayOf(sx * RADIUS, 0.0, 0.0)
                val b = doubleArrayOf(0.0, sy * RADIUS, 0.0)
                val apex = doubleArrayOf(0.0, 0.0, sz * HEIGHT)
                val corners = if (sx * sy * sz > 0) listOf(a, b, apex) else listOf(b, a, apex)
                for (corner in corners) values.addAll(corner.toList())
            }
        }
    }
    val kept = values.drop(skip * 9).toDoubleArray()
    return MeshComposition.mergeColored(listOf(PlacedMesh(TriangleMesh(kept, null))))
}

private val MIN = doubleArrayOf(-RADIUS, -RADIUS, -HEIGHT)

private fun cut(
    mesh: ColoredMesh,
    checkCancelled: () -> Unit = {},
): Pair<Soup, UncapReason?> {
    val cutter = Cutter(MIN, 1e-6, checkCancelled)
    val soup =
        cutter.cut(soupOf(mesh, 0, mesh.mesh.triangleCount, checkCancelled), listOf(Plane.across(2, 10.0, 1.0)))
    return soup to cutter.failure
}

private fun capArea(soup: Soup): Double {
    var area = 0.0
    val c = soup.corners.data
    for (t in 0 until soup.count) {
        if (soup.flags.data[t] and CAP_FLAG == 0) continue
        val o = t * 9
        val u = DoubleArray(3) { c[o + 3 + it] - c[o + it] }
        val w = DoubleArray(3) { c[o + 6 + it] - c[o + it] }
        val nx = u[1] * w[2] - u[2] * w[1]
        val ny = u[2] * w[0] - u[0] * w[2]
        val nz = u[0] * w[1] - u[1] * w[0]
        area += 0.5 * sqrt(nx * nx + ny * ny + nz * nz)
    }
    return area
}

private fun pixels(
    soup: Soup,
    base: ColoredMesh,
    flags: ByteArray?,
): IntArray {
    val mesh = base.derived(soup.corners.toArray(), null, soup.source.data.copyOf(soup.source.size))
    val triangles = MeshProjection.project(mesh, 200.0, 200.0)
    val image = TriangleRasterizer.render(triangles, 200, 200, flags)
    return image.getRGB(0, 0, 200, 200, null, 0, 200)
}

private fun brightness(rgb: IntArray): Long =
    rgb.sumOf { ((it ushr 16) and 0xFF).toLong() + ((it ushr 8) and 0xFF) + (it and 0xFF) }

/** ADR-0155, ADR-0230: the shared plane cut and the marking of caps in the headless rasterizer. */
class PlaneCutTest :
    StringSpec({
        val limit = 60.seconds

        "a closed body gets a cap of the size of its cross section".config(timeout = limit) {
            val (soup, failure) = cut(solid())
            failure shouldBe null
            // at z = 10 the square has half diagonals of 7.5
            capArea(soup) shouldBe (112.5 plusOrMinus 1e-6)
        }

        "an open surface gets no cap and says why".config(timeout = limit) {
            val (soup, failure) = cut(solid(skip = 1))
            failure shouldBe UncapReason.OPEN_MESH
            capArea(soup) shouldBe 0.0
        }

        "an exception of the cancel check passes unchanged".config(timeout = limit) {
            val failure = UnsupportedOperationException("stop")
            val thrown = shouldThrow<UnsupportedOperationException> { cut(solid()) { throw failure } }
            (thrown === failure) shouldBe true
        }

        "no cap flags and all zero flags give the same pixels as before".config(timeout = limit) {
            val base = solid()
            val (soup, _) = cut(base)
            val plain = pixels(soup, base, null)
            pixels(soup, base, ByteArray(soup.count)).toList() shouldBe plain.toList()
        }

        "a marked cap is darker and hatched".config(timeout = limit) {
            val base = solid()
            val (soup, _) = cut(base)
            val flags = ByteArray(soup.count) { soup.flags.data[it].toByte() }
            val plain = pixels(soup, base, null)
            val marked = pixels(soup, base, flags)
            marked.toList() shouldNotBe plain.toList()
            (brightness(marked) < brightness(plain)) shouldBe true
            // stripes and contour: more different colours than the flat picture has
            marked.toSet().size shouldBeGreaterThan plain.toSet().size
        }
    })
