package dev.kstep.render.drawing

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain

/** ADR-0215: widths and line breaking of the parts list, without any font. */
class PartsListTextTest :
    StringSpec({
        fun wrap(
            text: String,
            usable: Double = 28.0,
        ) = PartsListText.wrap(text, usable, 2.5)

        fun row(
            name: String? = null,
            purchased: String? = null,
            number: String? = "N-1",
        ) = PartsListRow("1", 1, 1, null, number, name, null, purchased, false)

        fun texts(
            row: PartsListRow,
            column: String,
        ) = PartsListGeometry
            .build(PartsListGeometry.measure(PartsListInput(listOf(row))), FrameRect(0.0, 0.0, 400.0, 280.0), 280.0)
            .texts
            .filter { it.id.startsWith("parts-1-$column-") }
            .map { it.text }

        "widths come from the Helvetica tables, unknown characters count one em" {
            PartsListText.widthMm("Geh\u00E4use", 2.5) shouldBe (778 + 556 + 556 + 556 + 556 + 500 + 556) / 1000.0 * 2.5
            PartsListText.widthMm("\u00C4\u00D6\u00DC\u00DF", 1.0) shouldBe (667 + 778 + 722 + 611) / 1000.0
            PartsListText.widthMm("\u0416", 2.5) shouldBe 2.5
            PartsListText.isMeasured("a \u00FC") shouldBe true
            PartsListText.isMeasured("a\u0416") shouldBe false
        }

        "lines break after space, dash, underscore, dot and slash, else at a character" {
            for (separator in listOf(" ", "-", "_", ".", "/")) {
                val lines = wrap("aaaaaaaaaa${separator}bbbbbbbbbb", 20.0)
                lines shouldBe listOf("aaaaaaaaaa$separator".trimEnd(), "bbbbbbbbbb")
            }
            val solid = wrap("W".repeat(40), 20.0)
            solid.joinToString("") shouldBe "W".repeat(40)
            solid.all { PartsListText.widthMm(it, 2.5) <= 20.0 } shouldBe true
        }

        "surrogate pairs are never split and unmeasured lines keep a reserve" {
            val emoji = "\uD83D\uDE00".repeat(30)
            val lines = wrap(emoji)
            lines.joinToString("") shouldBe emoji
            lines.all { it.length % 2 == 0 } shouldBe true
            lines.all { PartsListText.widthMm(it, 2.5) <= 0.85 * 28.0 } shouldBe true
            PartsListText.budgetMm("abc", 28.0) shouldBe 28.0
            PartsListText.budgetMm("\u0416", 28.0) shouldBe 0.85 * 28.0
        }

        "a name takes at most three lines and then ends in three dots" {
            val lines = texts(row(name = "word ".repeat(60)), "name")
            lines.size shouldBe 3
            lines.last() shouldEndWith "..."
            lines.all { PartsListText.widthMm(it, 2.5) <= 33.0 } shouldBe true
            // over 500 code points the text is cut before it is broken
            texts(row(name = "x".repeat(100_000)), "name").size shouldBe 3
        }

        "a purchased designation is never shortened" {
            val long = "Demo bearing ".repeat(9).trim()
            texts(row(purchased = long), "purchased").joinToString(" ") shouldBe long
            texts(row(purchased = long), "purchased").joinToString("") shouldNotContain "..."
            val e =
                io.kotest.assertions.throwables.shouldThrow<DrawingDoesNotFitException> {
                    texts(row(purchased = "W".repeat(100)), "purchased")
                }
            e.message!!.contains("shorten the designation") shouldBe true
            (e.message!!.length < 300) shouldBe true
        }

        "two designations that differ only at the end stay different" {
            val base = "Demo seal ring type with a long designation "
            texts(row(purchased = base + "A"), "purchased") shouldNotBe texts(row(purchased = base + "B"), "purchased")
        }

        "a part number over 500 code points is refused before it is broken" {
            io.kotest.assertions.throwables.shouldThrow<DrawingDoesNotFitException> {
                texts(row(number = "1".repeat(1_000_000)), "number")
            }
        }
    })
