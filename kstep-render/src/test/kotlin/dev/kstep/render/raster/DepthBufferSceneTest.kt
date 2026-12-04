package dev.kstep.render.raster

import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.image.TriangleRasterizer
import dev.kstep.render.mesh.MeshProjection
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

/** A closed prism with outward faces from z0 to z1 around the z axis. */
private fun prism(
    radius: Double,
    z0: Double,
    z1: Double,
    sides: Int,
): TriangleMesh {
    val out = ArrayList<Double>()

    fun point(
        i: Int,
        z: Double,
    ) = listOf(radius * cos(2 * Math.PI * i / sides), radius * sin(2 * Math.PI * i / sides), z)

    for (i in 0 until sides) {
        val a = point(i, z0)
        val b = point(i + 1, z0)
        val c = point(i + 1, z1)
        val d = point(i, z1)
        for (p in listOf(a, b, c, a, c, d)) out.addAll(p)
        for (p in listOf(listOf(0.0, 0.0, z1), d, c)) out.addAll(p)
        for (p in listOf(listOf(0.0, 0.0, z0), b, a)) out.addAll(p)
    }
    return TriangleMesh(out.toDoubleArray())
}

/** Gearbox-like regression: a long thin shaft standing on a large disc must not be painted over by the disc. */
class DepthBufferSceneTest :
    StringSpec({
        "the shaft colour is visible in front of the large disc".config(timeout = 60.seconds) {
            val mesh =
                MeshComposition.mergeColored(
                    listOf(
                        PlacedMesh(prism(10.0, 0.0, 1.0, 8), color = MeshColor(1.0, 0.0, 0.0)),
                        PlacedMesh(prism(1.0, 1.0, 20.0, 8), color = MeshColor(0.0, 0.0, 1.0)),
                    ),
                )
            val framed = MeshProjection.projectFramed(mesh, 600.0, 600.0)
            val image = TriangleRasterizer.render(framed.triangles, 600, 600)
            val shaft = framed.triangles.filter { it.color.b == 1.0 }
            (shaft.size > 0) shouldBe true
            // every visible shaft triangle shows blue at its centroid, except for slivers narrower than a few pixels
            var probes = 0
            for (t in shaft) {
                val area = kotlin.math.abs((t.bx - t.ax) * (t.cy - t.ay) - (t.by - t.ay) * (t.cx - t.ax)) / 2
                if (area < 500.0) continue
                val x = ((t.ax + t.bx + t.cx) / 3).toInt()
                val y = ((t.ay + t.by + t.cy) / 3).toInt()
                val rgb = image.getRGB(x, y)
                ((rgb and 0xFF) > 20 && ((rgb shr 16) and 0xFF) < 5) shouldBe true
                probes++
            }
            (probes >= 4) shouldBe true
        }
    })
