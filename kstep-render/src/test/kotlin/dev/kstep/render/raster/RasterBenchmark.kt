package dev.kstep.render.raster

import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/** Synthetic benchmark of [DepthRasterizer]; run with `./gradlew :kstep-render:rasterBenchmark`, not part of `check`. */
private fun scene(
    triangles: Int,
    width: Int,
    height: Int,
): RasterBatch {
    val r = Random(42)
    val batch = RasterBatch(triangles)

    fun add(
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
        cx: Double,
        cy: Double,
        z: Double,
    ) {
        val c = (0xFF shl 24) or r.nextInt(0x1000000)
        batch.add(
            ax.toFloat(),
            ay.toFloat(),
            bx.toFloat(),
            by.toFloat(),
            cx.toFloat(),
            cy.toFloat(),
            z,
            z + r.nextDouble() * 0.01,
            z + r.nextDouble() * 0.01,
            c,
            c,
            c,
            false,
        )
    }
    // a large plate and a few gear caps
    add(width * 0.1, height * 0.1, width * 0.9, height * 0.1, width * 0.9, height * 0.9, 1.0)
    add(width * 0.1, height * 0.1, width * 0.9, height * 0.9, width * 0.1, height * 0.9, 1.0)
    for (gear in 0 until 4) {
        val x = width * (0.2 + 0.2 * gear)
        val y = height * 0.5
        for (i in 0 until 16) {
            val a = 2 * Math.PI * i / 16
            val b = 2 * Math.PI * (i + 1) / 16
            val radius = height * 0.2
            add(x, y, x + radius * cos(a), y + radius * sin(a), x + radius * cos(b), y + radius * sin(b), 0.5)
        }
    }
    // many small tooth faces
    while (batch.count < triangles) {
        val x = width * (0.1 + 0.8 * r.nextDouble())
        val y = height * (0.2 + 0.6 * r.nextDouble())
        val size = height * 0.015
        add(x, y, x + size, y + size * r.nextDouble(), x + size * r.nextDouble(), y + size, r.nextDouble())
    }
    batch.finish()
    return batch
}

private fun measure(
    batch: RasterBatch,
    width: Int,
    height: Int,
    s: Int,
) {
    val out = IntArray(width * height)
    val scratch = RasterScratch()
    repeat(5) { DepthRasterizer.render(batch, width, height, s, -1, out, scratch = scratch) }
    val times =
        DoubleArray(15) {
            val start = System.nanoTime()
            DepthRasterizer.render(batch, width, height, s, -1, out, scratch = scratch)
            (System.nanoTime() - start) / 1e6
        }
    times.sort()
    println(
        "%6d triangles %dx%d s=%d: median %.1f ms, p95 %.1f ms".format(
            batch.count,
            width,
            height,
            s,
            times[times.size / 2],
            times[(times.size * 95) / 100],
        ),
    )
}

fun main() {
    for (triangles in intArrayOf(7_000, 100_000)) {
        for ((width, height) in listOf(1900 to 1000, 3800 to 2000)) {
            val batch = scene(triangles, width, height)
            for (s in 1..2) measure(batch, width, height, s)
        }
        measure(scene(triangles, 1900, 1000), 1900, 1000, 3)
    }
}
