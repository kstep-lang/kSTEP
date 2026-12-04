package dev.kstep.viewer.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ImageInfo

/** Pins the channel order of the int-to-N32 copy used by the canvas (ADR-0105): red must stay red. */
class SkiaBitmapChannelOrderProbeTest :
    StringSpec({
        "ARGB ints copied into an N32 bitmap keep their channels" {
            val bitmap = Bitmap()
            try {
                bitmap.allocPixels(ImageInfo.makeN32Premul(2, 2)) shouldBe true
                val pixels = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0)
                RasterImage.copy(pixels, bitmap, 2, 2)
                bitmap.getColor(0, 0) shouldBe 0xFFFF0000.toInt()
                bitmap.getColor(1, 0) shouldBe 0xFF00FF00.toInt()
                bitmap.getColor(0, 1) shouldBe 0xFF0000FF.toInt()
                bitmap.getColor(1, 1) shouldBe 0
            } finally {
                bitmap.close()
            }
        }
    })
