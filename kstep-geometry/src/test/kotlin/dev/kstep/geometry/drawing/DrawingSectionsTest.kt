package dev.kstep.geometry.drawing

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class DrawingSectionsTest :
    StringSpec({
        fun s(
            n: String,
            a: SectionAxis,
            o: Double,
        ) = DrawingSection(n, a, o)

        "an empty list and up to four distinct sections are valid" {
            DrawingSections.validate(emptyList()) shouldBe null
            DrawingSections.validate(listOf(s("A", SectionAxis.Y, 0.0))) shouldBe null
            DrawingSections.validate(
                listOf(
                    s("A", SectionAxis.Y, 0.0),
                    s("B", SectionAxis.X, 0.0),
                    s("C", SectionAxis.Z, 1.0),
                    s("D", SectionAxis.Y, 1.0),
                ),
            ) shouldBe null
        }

        "a fifth section is rejected" {
            val five = listOf("A", "B", "C", "D", "E").mapIndexed { i, n -> s(n, SectionAxis.Y, i.toDouble()) }
            DrawingSections.validate(five)!! shouldContain "at most 4 sections"
        }

        "a duplicate name is rejected" {
            DrawingSections.validate(listOf(s("A", SectionAxis.Y, 0.0), s("A", SectionAxis.X, 1.0)))!! shouldContain
                "section A is declared twice"
        }

        "a duplicate plane is rejected" {
            DrawingSections.validate(listOf(s("A", SectionAxis.Y, 12.5), s("B", SectionAxis.Y, 12.5)))!! shouldContain
                "sections A and B use the same plane y = 12.5"
        }
    })
