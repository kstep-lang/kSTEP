package dev.kstep.geometry.drawing

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class DrawingScaleTest :
    StringSpec({
        "the standard series is strictly sorted by factor and 1:1 is exactly 1.0" {
            val f = DrawingScale.STANDARD.map { it.factor }
            f.zipWithNext().all { (a, b) -> a > b } shouldBe true
            DrawingScale.ONE.factor shouldBe 1.0
            DrawingScale.STANDARD.first().toString() shouldBe "50:1"
            DrawingScale.STANDARD.last().toString() shouldBe "1:10000"
            DrawingScale.STANDARD.size shouldBe 18
        }

        "standard ratios parse and compare by value" {
            DrawingScale.parse("1:2") shouldBe DrawingScale.STANDARD.first { it.toString() == "1:2" }
            DrawingScale.parse("2:1")!!.factor shouldBe 2.0
            DrawingScale.parse("1:10000")!!.factor shouldBe 1.0 / 10000
            DrawingScale.standardIds().forEach { DrawingScale.parse(it)!!.toString() shouldBe it }
        }

        "hostile and non-standard scale strings are rejected" {
            val bad =
                listOf(
                    "",
                    "0:1",
                    "1:0",
                    "-1:2",
                    "1:-2",
                    "+1:2",
                    "1:2:3",
                    " 1:2",
                    "1:2 ",
                    "1:2\n",
                    "1.5:1",
                    "\uFF11:2",
                    "1:99999999999999999999",
                    "1e3:1",
                    "1:3",
                    "3:1",
                    "1:25",
                    "10:10",
                    "AUTO",
                    "auto ",
                    "1:",
                    ":2",
                    "x".repeat(10_000),
                )
            for (s in bad) DrawingScale.parse(s) shouldBe null
        }

        "auto parses case-insensitively, ratios become Fixed, garbage is null" {
            ScaleChoice.parse("auto") shouldBe ScaleChoice.Auto
            ScaleChoice.parse("Auto") shouldBe ScaleChoice.Auto
            ScaleChoice.parse("1:2") shouldBe ScaleChoice.Fixed(DrawingScale.parse("1:2")!!)
            ScaleChoice.parse("auto ") shouldBe null
            ScaleChoice.parse("1:3") shouldBe null
        }

        "sheet sizes and orientations" {
            val a4 = DrawingSheet(SheetSize.A4)
            (a4.widthMm to a4.heightMm) shouldBe (297.0 to 210.0)
            val a0p = DrawingSheet(SheetSize.A0, SheetOrientation.PORTRAIT)
            (a0p.widthMm to a0p.heightMm) shouldBe (841.0 to 1189.0)
            a4.label shouldBe "A4 landscape"
            SheetSize.parse("a3") shouldBe SheetSize.A3
            SheetSize.parse("A5") shouldBe null
            SheetSize.parse("A3 ") shouldBe null
            SheetSize.parse("A3\u0000") shouldBe null
            SheetOrientation.parse("Portrait") shouldBe SheetOrientation.PORTRAIT
            SheetOrientation.parse("diagonal") shouldBe null
        }
    })
