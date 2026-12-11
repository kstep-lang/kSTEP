package dev.kstep.shape

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

// ADR-0144 D1: a sketch product takes part in placement only when a placement or colour targets it (opt-in).
class PlacedSketchesTest :
    StringSpec({
        val asm = PlacementFixtures.pd("ASM")
        val a = PlacementFixtures.pd("A")
        val b = PlacementFixtures.pd("B")
        val ua = PlacementFixtures.usage("U-A", asm, a)
        val ub = PlacementFixtures.usage("U-B", asm, b)
        val sa = SketchAssignment(a, SketchFixtures.rectangle(10.0, 10.0))
        val sb = SketchAssignment(b, SketchFixtures.rectangle(5.0, 5.0))
        val at = RigidPlacement.IDENTITY
        val red =
            dev.kstep.geometry.style.StepColour
                .rgb(1.0, 0.0, 0.0)

        "without placements or colours no sketch is placed" {
            PlacedSketches.definitions(listOf(sa, sb), emptyList(), emptyList()).shouldBeEmpty()
        }

        "a placement on the usage of one sketch marks only that sketch" {
            val found = PlacedSketches.definitions(listOf(sa, sb), listOf(UsagePlacement(ub, at)), emptyList())
            found.size shouldBe 1
            (found[0] === b) shouldBe true
        }

        "a colour marks the sketch too and the result follows the sketch order, without duplicates" {
            val found =
                PlacedSketches.definitions(
                    listOf(sa, sb),
                    listOf(UsagePlacement(ub, at)),
                    listOf(UsageStyle(ua, red), UsageStyle(ub, red)),
                )
            found.size shouldBe 2
            (found[0] === a) shouldBe true
            (found[1] === b) shouldBe true
            PlacedSketches.count(listOf(sa, sb), listOf(UsagePlacement(ub, at)), listOf(UsageStyle(ua, red))) shouldBe 2
        }

        "an entry on a usage whose child is not a sketch marks nothing" {
            val other = PlacementFixtures.pd("OTHER")
            val uo = PlacementFixtures.usage("U-O", asm, other)
            PlacedSketches
                .definitions(listOf(sa), listOf(UsagePlacement(uo, at)), listOf(UsageStyle(uo, red)))
                .shouldBeEmpty()
        }
    })
