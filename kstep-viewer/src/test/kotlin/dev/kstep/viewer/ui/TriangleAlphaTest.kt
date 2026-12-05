package dev.kstep.viewer.ui

import dev.kstep.render.raster.RasterAlpha
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The effective alpha of the interactive canvas (ADR-0106). */
class TriangleAlphaTest :
    StringSpec({
        val visible = CanvasVisibility.VISIBLE
        val transparent = CanvasVisibility.TRANSPARENT

        fun effective(
            a: Double,
            mode: Int,
            slider: Int = 64,
            selected: Boolean = false,
        ) = TriangleAlpha.effective(a, mode, slider, selected)

        "a manually transparent part takes the lower opacity" {
            effective(0.5, transparent, 64) shouldBe 64
            effective(0.1, transparent, 153) shouldBe 26
            effective(1.0, transparent, 64) shouldBe 64
            effective(0.0, transparent, 13) shouldBe 13
        }

        "floors of a visible part" {
            effective(0.0, visible) shouldBe 13
            effective(0.0, visible, selected = true) shouldBe 64
            effective(0.5, visible, selected = true) shouldBe 128
            effective(1.0, visible) shouldBe 255
            effective(1.0, visible, selected = true) shouldBe 255
        }

        "selection does not raise a manually transparent part" {
            effective(0.0, transparent, 13, selected = true) shouldBe 13
        }

        "a manually transparent part is never more opaque than its STEP colour, except for the floor" {
            for (i in 0..100) {
                val a = i / 100.0
                for (slider in 13..153) {
                    val e = effective(a, transparent, slider)
                    (e <= RasterAlpha.byteOf(a) || e == TriangleAlpha.FLOOR) shouldBe true
                    (e <= maxOf(slider, TriangleAlpha.FLOOR)) shouldBe true
                }
            }
        }

        "the floors are the slider's 5 % and 25 %" {
            CanvasVisibility(intArrayOf(), byteArrayOf(), 0.05f).alphaByte shouldBe TriangleAlpha.FLOOR
            CanvasVisibility(intArrayOf(), byteArrayOf(), 0.25f).alphaByte shouldBe TriangleAlpha.SELECT_FLOOR
        }
    })
