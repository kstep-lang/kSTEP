package dev.kstep.viewer.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private const val MS = 1_000_000L

class RenderQualityPolicyTest :
    StringSpec({
        "a frame is interactive while the camera changes and for less than 100 ms afterwards" {
            RenderQualityPolicy.interactive(true, null) shouldBe true
            RenderQualityPolicy.interactive(false, null) shouldBe false
            RenderQualityPolicy.interactive(false, 99 * MS) shouldBe true
            RenderQualityPolicy.interactive(false, 120 * MS) shouldBe false
        }

        "supersampling is only used at rest on low density screens" {
            RenderQualityPolicy.samples(true, 1f) shouldBe 1
            RenderQualityPolicy.samples(true, 2f) shouldBe 1
            RenderQualityPolicy.samples(false, 1f) shouldBe 2
            RenderQualityPolicy.samples(false, 2f) shouldBe 1
        }

        "half resolution has hysteresis between 12 and 25 ms" {
            RenderQualityPolicy.nextHalfResolution(false, 26 * MS) shouldBe true
            RenderQualityPolicy.nextHalfResolution(false, 20 * MS) shouldBe false
            RenderQualityPolicy.nextHalfResolution(true, 20 * MS) shouldBe true
            RenderQualityPolicy.nextHalfResolution(true, 12 * MS) shouldBe false
        }

        "half resolution applies to slow interactive frames and to oversized canvases" {
            RenderQualityPolicy.scale(true, true, 800, 600) shouldBe 0.5f
            RenderQualityPolicy.scale(false, true, 800, 600) shouldBe 1f
            RenderQualityPolicy.scale(false, false, 4096, 4096) shouldBe 1f
            RenderQualityPolicy.scale(false, false, 6016, 3384) shouldBe 0.5f
        }
    })
