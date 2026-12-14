package dev.kstep.render.raster

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

private const val SIZE = 60
private const val GREY = 0xFFC8C8C8.toInt()
private const val DARK_GREY = 0xFF969696.toInt()
private const val BLACK = 0xFF000000.toInt()

private fun draw(
    pattern: Int,
    marking: RasterPattern,
    samples: Int = 1,
    reversed: Boolean = false,
    translucent: Boolean = false,
): IntArray {
    val batch = RasterBatch(2)
    val colour = if (translucent) 0x80C8C8C8.toInt() else GREY
    // a right triangle with a = (0, 0), b = (60, 0), c = (0, 60); reversed swaps b and c
    val b = if (reversed) 0f to 60f else 60f to 0f
    val c = if (reversed) 60f to 0f else 0f to 60f
    batch.add(
        0f,
        0f,
        b.first,
        b.second,
        c.first,
        c.second,
        1.0,
        1.0,
        1.0,
        colour,
        colour,
        colour,
        translucent,
        pattern = pattern,
        lineArgb = BLACK,
    )
    val out = IntArray(SIZE * SIZE)
    DepthRasterizer.render(batch, SIZE, SIZE, samples, 0, out, pattern = marking)
    return out
}

class RasterPatternTest :
    StringSpec({
        val marking = RasterPattern(period = 6f, stripe = 2f, line = 1f)

        "without marking bits the picture is byte identical".config(timeout = 60.seconds) {
            listOf(1, 2).forEach { samples ->
                draw(0, marking, samples).contentEquals(draw(0, RasterPattern.NONE, samples)) shouldBe true
            }
            // and bits without sizes draw nothing either
            draw(15, RasterPattern.NONE).contentEquals(draw(0, RasterPattern.NONE)) shouldBe true
        }

        "the hatch is a diagonal stripe of the given period and width at factor 1 and 2".config(timeout = 60.seconds) {
            listOf(1, 2).forEach { factor ->
                val sizes = RasterPattern(6f * factor, 2f * factor, 1f * factor)
                val out = draw(RasterBatch.PATTERN_HATCH, sizes)
                var dark = 0
                for (y in 0 until SIZE) {
                    for (x in 0 until SIZE) {
                        val pixel = out[y * SIZE + x]
                        if (pixel == 0) continue
                        // sample centres are at + 0.5, so the diagonal coordinate of a pixel is x + y + 1
                        val stripe = (x + y + 1) % (6 * factor) < 2 * factor
                        pixel shouldBe (if (stripe) DARK_GREY else GREY)
                        if (stripe) dark++
                    }
                }
                (dark > 0) shouldBe true
            }
        }

        "an edge line follows its edge for both windings".config(timeout = 60.seconds) {
            listOf(false, true).forEach { reversed ->
                // edge a-b is the top edge, or the left edge when b and c are swapped
                val out = draw(RasterBatch.PATTERN_EDGE_AB, RasterPattern(line = 2f), reversed = reversed)
                val top = out[10]
                val left = out[10 * SIZE]
                top shouldBe (if (reversed) GREY else BLACK)
                left shouldBe (if (reversed) BLACK else GREY)
                out[10 * SIZE + 10] shouldBe GREY
            }
        }

        "a translucent triangle shows the hatch too".config(timeout = 60.seconds) {
            val out = draw(RasterBatch.PATTERN_HATCH, marking, translucent = true)
            out.filter { it != 0 }.toSet().size shouldBe 2
        }
    })
