package dev.kstep.desktop.ui

import dev.kstep.desktop.pick.ContourRules
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

private fun error(text: String) = parseContourText(text).shouldBeInstanceOf<ContourTextResult.Error>()

private fun points(text: String) = parseContourText(text).shouldBeInstanceOf<ContourTextResult.Ok>().points.toList()

class ContourTextTest :
    StringSpec({
        "one pair per line, blanks and tabs, empty lines ignored" {
            points("10 10\n\n  90\t10 \r\n50 90.5\n") shouldBe listOf(10.0, 10.0, 90.0, 10.0, 50.0, 90.5)
        }

        "a bad line is named with its number" {
            listOf("50", "50 90 1", "50 NaN", "50 101", "50,5 90", "0x1p3 9", "50 9d").forEach {
                val e = error("10 10\n90 10\n$it")
                e.line shouldBe 3
                e.message shouldBe "line 3: ${ContourRules.BAD_VALUE}"
            }
        }

        "a whole contour error has no line" {
            error("10 10\n90 10").message shouldBe ContourRules.BAD_COUNT
        }

        "too long is refused before a number is read" {
            error("x\n".repeat(65)).reason shouldBe ContourRules.BAD_COUNT
            error("x".repeat(4097)).reason shouldBe ContourRules.BAD_COUNT
        }

        "format and parse agree" {
            val values = doubleArrayOf(0.0, 10.0, 90.3, 10.0, 50.0, 100.0)
            formatContourText(values) shouldBe "0 10\n90.3 10\n50 100"
            points(formatContourText(values)) shouldBe values.toList()
        }
    })
