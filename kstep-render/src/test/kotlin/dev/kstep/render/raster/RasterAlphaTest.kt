package dev.kstep.render.raster

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class RasterAlphaTest :
    StringSpec({
        "the byte is rounded half up and anything not below 1 is opaque" {
            RasterAlpha.byteOf(1.0) shouldBe 255
            RasterAlpha.byteOf(1.5) shouldBe 255
            RasterAlpha.byteOf(Double.NaN) shouldBe 255
            RasterAlpha.byteOf(0.5) shouldBe 128
            RasterAlpha.byteOf(0.1) shouldBe 26
            RasterAlpha.byteOf(0.0) shouldBe 0
        }

        "a value just below 1 is translucent although its byte is opaque" {
            RasterAlpha.byteOf(0.999) shouldBe 255
            RasterAlpha.isTranslucent(0.999) shouldBe true
            RasterAlpha.isTranslucent(1.0) shouldBe false
            RasterAlpha.isTranslucent(Double.NaN) shouldBe false
        }
    })
