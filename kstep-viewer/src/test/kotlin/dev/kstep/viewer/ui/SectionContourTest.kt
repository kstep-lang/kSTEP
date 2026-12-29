package dev.kstep.viewer.ui

import dev.kstep.render.section.CapStyle
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe

class SectionContourTest :
    StringSpec({
        "the contour has at least 3 to 1 contrast to every fill (WCAG 1.4.11)" {
            var worst = Double.POSITIVE_INFINITY
            for (r in 0..15) {
                for (g in 0..15) {
                    for (b in 0..15) {
                        val fill = CapStyle.relativeLuminance(r / 15.0, g / 15.0, b / 15.0)
                        val argb = CapStyle.contourArgb(r / 15.0, g / 15.0, b / 15.0)
                        val line = if (argb == -1) 1.0 else 0.0
                        val ratio = (maxOf(fill, line) + 0.05) / (minOf(fill, line) + 0.05)
                        worst = minOf(worst, ratio)
                    }
                }
            }
            worst shouldBeGreaterThanOrEqual 3.0
        }

        "light and mid fills get black, dark fills white" {
            CapStyle.contourArgb(0.9, 0.9, 0.9) shouldBe 0xFF000000.toInt()
            CapStyle.contourArgb(0.6, 0.6, 0.6) shouldBe 0xFF000000.toInt()
            CapStyle.contourArgb(0.2, 0.2, 0.2) shouldBe -1
        }
    })
