package dev.kstep.render.raster

import dev.kstep.render.RenderLimits
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.awt.Color
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.util.Random
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

private const val SIZE = 64
private const val RED = 0xFFFF0000.toInt()
private const val GREEN = 0xFF00FF00.toInt()
private const val BLUE = 0xFF0000FF.toInt()
private const val BLACK = 0xFF000000.toInt()
private const val WHITE = -1
private const val HALF_BLUE = 0x800000FF.toInt()

private class Tri(
    val p: FloatArray,
    val z: DoubleArray,
    val colour: IntArray,
    val translucent: Boolean = false,
)

private fun tri(
    colour: Int,
    z: Double,
    vararg p: Float,
    translucent: Boolean = false,
) = Tri(p, doubleArrayOf(z, z, z), intArrayOf(colour, colour, colour), translucent)

private fun quad(
    colour: Int,
    z: Double,
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    translucent: Boolean = false,
) = listOf(
    tri(colour, z, x0, y0, x1, y0, x1, y1, translucent = translucent),
    tri(colour, z, x0, y0, x1, y1, x0, y1, translucent = translucent),
)

/** A quad from x0 to x1 whose depth runs linearly from [zLeft] to [zRight]. */
private fun slopedQuad(
    colour: Int,
    zLeft: Double,
    zRight: Double,
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
) = listOf(
    Tri(floatArrayOf(x0, y0, x1, y0, x1, y1), doubleArrayOf(zLeft, zRight, zRight), intArrayOf(colour, colour, colour)),
    Tri(floatArrayOf(x0, y0, x1, y1, x0, y1), doubleArrayOf(zLeft, zRight, zLeft), intArrayOf(colour, colour, colour)),
)

private fun batchOf(triangles: List<Tri>): RasterBatch {
    val batch = RasterBatch(1)
    for (t in triangles) {
        batch.add(
            t.p[0],
            t.p[1],
            t.p[2],
            t.p[3],
            t.p[4],
            t.p[5],
            t.z[0],
            t.z[1],
            t.z[2],
            t.colour[0],
            t.colour[1],
            t.colour[2],
            t.translucent,
        )
    }
    batch.finish()
    return batch
}

private fun draw(
    triangles: List<Tri>,
    s: Int,
): IntArray {
    val out = IntArray(SIZE * SIZE)
    DepthRasterizer.render(batchOf(triangles), SIZE, SIZE, s, WHITE, out)
    return out
}

private fun IntArray.at(
    x: Int,
    y: Int,
) = this[y * SIZE + x]

private fun near(
    actual: Int,
    expected: Int,
    tolerance: Int = 2,
): Boolean = intArrayOf(16, 8, 0).all { abs(((actual ushr it) and 0xFF) - ((expected ushr it) and 0xFF)) <= tolerance }

private fun randomScene(count: Int): List<Tri> {
    val r = Random(42)
    return List(count) {
        val x = r.nextFloat() * 300f
        val y = r.nextFloat() * 200f
        val p =
            floatArrayOf(
                x,
                y,
                x + r.nextFloat() * 60f - 30f,
                y + r.nextFloat() * 60f - 30f,
                x + r.nextFloat() * 60f - 30f,
                y + r.nextFloat() * 60f - 30f,
            )
        val translucent = it % 7 == 0
        val alpha = if (translucent) 0x60 else 0xFF
        val colour = IntArray(3) { (alpha shl 24) or r.nextInt(0x1000000) }
        Tri(p, DoubleArray(3) { r.nextDouble() }, colour, translucent)
    }
}

/** Behaviour of the depth-buffer rasterizer (ADR-0105): visibility, blending, fill rule, determinism, bounds. */
class DepthRasterizerTest :
    StringSpec({
        for (s in listOf(1, 3)) {
            "s=$s: a long triangle with a farther centroid is still visible where it is nearer" {
                // quad at depth 0.5; blue sliver with 0.1 at the tip (the probe) and 0.9 at both far ends
                val sliver =
                    Tri(
                        floatArrayOf(2f, 32f, 62f, 26f, 62f, 38f),
                        doubleArrayOf(0.1, 0.9, 0.9),
                        intArrayOf(BLUE, BLUE, BLUE),
                    )
                val scene = quad(RED, 0.5, 0f, 0f, 64f, 64f) + sliver
                draw(scene, s).at(12, 32) shouldBe BLUE

                // control: a painter sorted by centroid depth gets the same probe wrong
                val image = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB)
                val g = image.createGraphics()
                for (t in scene.sortedByDescending { it.z.average() }) {
                    val path = Path2D.Float()
                    path.moveTo(t.p[0], t.p[1])
                    path.lineTo(t.p[2], t.p[3])
                    path.lineTo(t.p[4], t.p[5])
                    path.closePath()
                    g.color = Color(t.colour[0])
                    g.fill(path)
                }
                g.dispose()
                image.getRGB(12, 32) shouldBe RED
            }

            "s=$s: interpenetrating surfaces are split along their intersection" {
                val scene =
                    slopedQuad(RED, 0.0, 1.0, 0f, 0f, 64f, 64f) + slopedQuad(BLUE, 1.0, 0.0, 0f, 0f, 64f, 64f)
                val out = draw(scene, s)
                out.at(8, 32) shouldBe RED
                out.at(56, 32) shouldBe BLUE
            }

            "s=$s: three cyclically overlapping strips are each in front of the next" {
                // red along the top, green down the right, blue along the diagonal back to the top left
                fun strip(
                    colour: Int,
                    from: Pair<Float, Float>,
                    to: Pair<Float, Float>,
                    zFrom: Double,
                    zTo: Double,
                ): List<Tri> {
                    val dx = to.first - from.first
                    val dy = to.second - from.second
                    val length = kotlin.math.hypot(dx, dy)
                    val nx = -dy / length * 4f
                    val ny = dx / length * 4f
                    val p0 = floatArrayOf(from.first + nx, from.second + ny)
                    val p1 = floatArrayOf(to.first + nx, to.second + ny)
                    val p2 = floatArrayOf(to.first - nx, to.second - ny)
                    val p3 = floatArrayOf(from.first - nx, from.second - ny)
                    val c = intArrayOf(colour, colour, colour)
                    return listOf(
                        Tri(floatArrayOf(p0[0], p0[1], p1[0], p1[1], p2[0], p2[1]), doubleArrayOf(zFrom, zTo, zTo), c),
                        Tri(
                            floatArrayOf(p0[0], p0[1], p2[0], p2[1], p3[0], p3[1]),
                            doubleArrayOf(zFrom, zTo, zFrom),
                            c,
                        ),
                    )
                }
                val a = 12f to 12f
                val b = 52f to 12f
                val c = 52f to 52f
                // each strip starts near (0.1) and ends far (0.9): at each corner the starting strip wins
                val out =
                    draw(
                        strip(RED, a, b, 0.1, 0.9) + strip(GREEN, b, c, 0.1, 0.9) + strip(BLUE, c, a, 0.1, 0.9),
                        s,
                    )
                out.at(13, 12) shouldBe RED
                out.at(52, 13) shouldBe GREEN
                out.at(51, 51) shouldBe BLUE
            }

            "s=$s: translucent over opaque mixes, translucent behind opaque is invisible" {
                val front = quad(RED, 0.8, 0f, 0f, 64f, 64f) + quad(HALF_BLUE, 0.2, 0f, 0f, 64f, 64f, true)
                near(draw(front, s).at(20, 30), 0xFF7F0080.toInt()) shouldBe true
                val behind = quad(HALF_BLUE, 0.9, 0f, 0f, 64f, 64f, true) + quad(RED, 0.2, 0f, 0f, 64f, 64f)
                draw(behind, s).at(20, 30) shouldBe RED
            }

            "s=$s: a shared edge of translucent triangles is blended exactly once" {
                val out = draw(quad(HALF_BLUE, 0.5, 4f, 4f, 60f, 60f, true), s)
                val inner = out.at(40, 10)
                for (i in 5..58) {
                    for (d in -1..1) out.at(i + d, i) shouldBe inner
                }
            }

            "s=$s: NaN, infinite, degenerate and far away triangles are harmless".config(timeout = 60.seconds) {
                val scene =
                    listOf(
                        tri(RED, 0.5, Float.NaN, 0f, 60f, 0f, 0f, 60f),
                        tri(RED, 0.5, Float.POSITIVE_INFINITY, 0f, 60f, 0f, 0f, 60f),
                        tri(RED, Double.NaN, 0f, 0f, 60f, 0f, 0f, 60f),
                        tri(RED, 0.5, 5f, 5f, 30f, 30f, 55f, 55f),
                        tri(RED, 0.5, 1e9f, 1e9f, 1.1e9f, 1e9f, 1e9f, 1.1e9f),
                        tri(RED, 0.5, -1e9f, -1e9f, -0.9e9f, -1e9f, -1e9f, -0.9e9f),
                    )
                draw(scene, s).all { it == WHITE } shouldBe true
                batchOf(scene).count shouldBe 3
                // a huge triangle covering the viewport is clamped to it
                draw(listOf(tri(RED, 0.5, -1e9f, -1e9f, 1e9f, -1e9f, 0f, 1e9f)), s).all { it == RED } shouldBe true
            }

            "s=$s: corner colours are interpolated" {
                val t =
                    Tri(
                        floatArrayOf(0f, 0f, 64f, 0f, 0f, 64f),
                        doubleArrayOf(0.5, 0.5, 0.5),
                        intArrayOf(RED, GREEN, BLUE),
                    )
                val out = draw(listOf(t), s)
                near(out.at(21, 21), 0xFF555555.toInt(), 4) shouldBe true
                (((out.at(2, 2) ushr 16) and 0xFF) > 230) shouldBe true
            }
        }

        "s=3: a half covered edge pixel has an intermediate value" {
            // the right edge x = 31.5 + 0.3 * (y - 32.5) crosses the centre of pixel (31, 32): 4 of 9 samples inside
            val out = draw(listOf(tri(BLACK, 0.5, 0f, 0f, 21.75f, 0f, 40.95f, 64f)), 3)
            ((out.at(31, 32) and 0xFF) in 100..160) shouldBe true
        }

        "one thread and eight threads give identical bytes".config(timeout = 60.seconds) {
            val batch = batchOf(randomScene(2000))
            val one = IntArray(300 * 200)
            val eight = IntArray(300 * 200)
            DepthRasterizer.render(batch, 300, 200, 3, WHITE, one, threads = 1)
            DepthRasterizer.render(batch, 300, 200, 3, WHITE, eight, threads = 8, scratch = RasterScratch())
            one.contentEquals(eight) shouldBe true
        }

        "band buffers stay within the sample budget for large output".config(timeout = 60.seconds) {
            val width = 4096
            val height = 1952
            (width * height <= RenderLimits.MAX_TOTAL_PIXELS) shouldBe true
            val stats =
                DepthRasterizer.render(
                    batchOf(randomScene(2000)),
                    width,
                    height,
                    3,
                    WHITE,
                    IntArray(width * height),
                    threads = 8,
                )
            (stats.bands > 1) shouldBe true
            val allowed = maxOf(DepthRasterizer.DEFAULT_MAX_SAMPLES, 8 * 8 * width * 9)
            (stats.peakSamplesPerWorker.toLong() * 8 <= allowed) shouldBe true
        }

        "renderIds reports the nearest opaque triangle" {
            val batch = RasterBatch()
            batch.add(0f, 0f, 20f, 0f, 0f, 20f, 1.0, 1.0, 1.0, RED, RED, RED, false, 7)
            batch.add(0f, 0f, 10f, 0f, 0f, 10f, 0.0, 0.0, 0.0, BLUE, BLUE, BLUE, false, 8)
            batch.add(0f, 0f, 20f, 0f, 0f, 20f, -1.0, -1.0, -1.0, HALF_BLUE, HALF_BLUE, HALF_BLUE, true, 9)
            batch.finish()
            val ids = IntArray(SIZE * SIZE)
            DepthRasterizer.renderIds(batch, SIZE, SIZE, ids)
            ids.at(2, 2) shouldBe 8
            ids.at(12, 2) shouldBe 7
            ids.at(40, 40) shouldBe -1
        }
    })
