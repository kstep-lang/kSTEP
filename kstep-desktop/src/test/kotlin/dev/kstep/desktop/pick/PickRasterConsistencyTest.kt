package dev.kstep.desktop.pick

import dev.kstep.render.mesh.Camera
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.raster.DepthRasterizer
import dev.kstep.render.raster.RasterBatch
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.util.Random
import kotlin.time.Duration.Companion.seconds

private const val WIDTH = 800
private const val HEIGHT = 600

/** A closed box with outward facing triangles (the rasterizer input is back face culled, picking hits both faces). */
private fun box(
    x0: Double,
    y0: Double,
    z0: Double,
    x1: Double,
    y1: Double,
    z1: Double,
): DoubleArray {
    fun v(i: Int) =
        doubleArrayOf(if (i and 1 == 0) x0 else x1, if (i and 2 == 0) y0 else y1, if (i and 4 == 0) z0 else z1)
    val faces =
        listOf(
            intArrayOf(0, 2, 3, 1),
            intArrayOf(4, 5, 7, 6),
            intArrayOf(0, 1, 5, 4),
            intArrayOf(2, 6, 7, 3),
            intArrayOf(0, 4, 6, 2),
            intArrayOf(1, 3, 7, 5),
        )
    return faces
        .flatMap { f -> listOf(f[0], f[1], f[2], f[0], f[2], f[3]).flatMap { v(it).asList() } }
        .toDoubleArray()
}

/** What the depth buffer shows at a pixel is what ray casting picks there (ADR-0105). */
class PickRasterConsistencyTest :
    StringSpec({
        "the rasterized front part matches the picked part".config(timeout = 60.seconds) {
            val (mesh, table) =
                TestScenes.scene(box(-20.0, -15.0, 0.0, 20.0, 15.0, 2.0), box(-25.0, -2.0, 6.0, 25.0, 2.0, 9.0))
            val index = PickIndex(mesh, table)
            val poses = listOf(Camera.ISOMETRIC, Camera.of(80.0, 25.0), Camera.of(-120.0, 55.0))
            for (camera in poses) {
                val framed = MeshProjection.projectFramed(mesh, WIDTH.toDouble(), HEIGHT.toDouble(), camera)
                val frame = framed.frame.shouldNotBeNull()
                val batch = RasterBatch()
                for (t in framed.triangles) {
                    batch.add(
                        t.ax.toFloat(),
                        t.ay.toFloat(),
                        t.bx.toFloat(),
                        t.by.toFloat(),
                        t.cx.toFloat(),
                        t.cy.toFloat(),
                        t.az,
                        t.bz,
                        t.cz,
                        -1,
                        -1,
                        -1,
                        translucent = false,
                        id = t.sourceIndex,
                    )
                }
                batch.finish()
                val ids = IntArray(WIDTH * HEIGHT)
                DepthRasterizer.renderIds(batch, WIDTH, HEIGHT, ids)

                fun partAt(
                    x: Int,
                    y: Int,
                ): Int {
                    val id = ids[y * WIDTH + x]
                    if (id < 0) return -1
                    return table.parts.indexOfFirst { id in it.firstTriangle until it.firstTriangle + it.triangleCount }
                }

                // 200 fixed pixels inside the drawn silhouette's bounding box, away from part edges
                val random = Random(42)
                val minX = framed.triangles.minOf { minOf(it.ax, it.bx, it.cx) }.toInt()
                val maxX = framed.triangles.maxOf { maxOf(it.ax, it.bx, it.cx) }.toInt()
                val minY = framed.triangles.minOf { minOf(it.ay, it.by, it.cy) }.toInt()
                val maxY = framed.triangles.maxOf { maxOf(it.ay, it.by, it.cy) }.toInt()
                var evaluated = 0
                var agreed = 0
                var attempts = 0
                while (evaluated < 200 && attempts++ < 5_000) {
                    val x = minX + random.nextInt(maxX - minX)
                    val y = minY + random.nextInt(maxY - minY)
                    if (x !in 1 until WIDTH - 1 || y !in 1 until HEIGHT - 1) continue
                    val part = partAt(x, y)
                    if ((-1..1).any { dx -> (-1..1).any { dy -> partAt(x + dx, y + dy) != part } }) continue
                    evaluated++
                    val picked = index.pick(rayFor(frame, x + 0.5, y + 0.5, index.sceneRadius)) ?: -1
                    if (picked == part) agreed++
                }
                (evaluated >= 150) shouldBe true
                (agreed * 100 >= evaluated * 99) shouldBe true
            }
        }
    })
