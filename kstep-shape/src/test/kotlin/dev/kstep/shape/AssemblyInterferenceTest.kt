package dev.kstep.shape

import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.productDefinitionOccurrence
import dev.kstep.core.getOrThrow
import dev.kstep.geometry.BodyRelation
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.UndeterminedReason
import dev.kstep.shape.PlacementFixtures.pd
import dev.kstep.shape.PlacementFixtures.usage
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

private fun cube(
    x: Double,
    y: Double = 0.0,
    z: Double = 0.0,
    size: Double = 1.0,
) = BoundingBox(x, y, z, x + size, y + size, z + size)

/** Pair selection, judgement and the unchecked components of the interference check (ADR-0216), without OCCT. */
class AssemblyInterferenceTest :
    StringSpec({
        "the gap of two boxes is 0 for overlap and contact, else the diagonal distance" {
            AssemblyInterference.boxGap(cube(0.0), cube(0.5)) shouldBe 0.0
            AssemblyInterference.boxGap(cube(0.0), cube(1.0)) shouldBe 0.0
            AssemblyInterference.boxGap(cube(0.0), cube(4.0, 5.0)) shouldBe (5.0 plusOrMinus 1e-12)
            AssemblyInterference.boxGap(cube(4.0, 5.0), cube(0.0)) shouldBe (5.0 plusOrMinus 1e-12)
        }

        "far pairs are counted and never related" {
            val asked = ArrayList<Pair<Int, Int>>()
            val result =
                AssemblyInterference.check(listOf(cube(0.0), cube(2.0), cube(100.0)), 0.0, { true }) { i, j ->
                    asked += i to j
                    BodyRelation.Separate(1.0)
                }
            asked shouldBe listOf(0 to 1)
            result.boxSeparatedPairs shouldBe 2
            result.boxSeparatedMinimumMm shouldBe 10.0
        }

        "a clearance above 10 mm widens the pre-filter" {
            val result =
                AssemblyInterference.check(listOf(cube(0.0), cube(20.0)), 50.0, { true }) { _, _ ->
                    BodyRelation.Separate(19.0)
                }
            result.boxSeparatedPairs shouldBe 0
            result.boxSeparatedMinimumMm shouldBe 50.0
            result.pairs.single().finding shouldBe true
        }

        "a contact is a finding only with a clearance, an overlap always" {
            val boxes = listOf(cube(0.0), cube(1.0))

            fun finding(
                clearance: Double,
                relation: BodyRelation,
            ) = AssemblyInterference
                .check(boxes, clearance, { true }) { _, _ -> relation }
                .pairs
                .single()
                .finding
            finding(0.0, BodyRelation.Contact) shouldBe false
            finding(0.5, BodyRelation.Contact) shouldBe true
            finding(0.0, BodyRelation.Overlap(1.0)) shouldBe true
            finding(0.0, BodyRelation.Overlap(null)) shouldBe true
            finding(0.5, BodyRelation.Separate(0.4)) shouldBe true
            finding(0.5, BodyRelation.Separate(0.5)) shouldBe false
            finding(0.0, BodyRelation.Separate(0.4)) shouldBe false
        }

        "a declared contact excuses contact and clearance, never an overlap" {
            val boxes = listOf(cube(0.0), cube(1.0))

            fun pair(
                relation: BodyRelation,
                declared: Boolean,
            ) = AssemblyInterference
                .check(
                    boxes,
                    2.0,
                    { true },
                    { _, _ -> declared },
                ) { _, _ -> relation }
                .pairs
                .single()

            pair(BodyRelation.Contact, true).finding shouldBe false
            pair(BodyRelation.Separate(1.0), true).finding shouldBe false
            pair(BodyRelation.Overlap(1.0), true).finding shouldBe true
            pair(BodyRelation.Contact, true).contactDeclared shouldBe true
            pair(BodyRelation.Contact, false).finding shouldBe true
            pair(BodyRelation.Contact, false).contactDeclared shouldBe false
        }

        "a geometry error, an undetermined pair and a used-up time budget are not checked, never clear" {
            val boxes = listOf(cube(0.0), cube(1.0), cube(2.0))
            var calls = 0
            val result =
                AssemblyInterference.check(boxes, 0.0, { calls < 2 }) { _, _ ->
                    if (calls++ == 0) throw OcctGeometryException("boom")
                    BodyRelation.Undetermined(UndeterminedReason.CONTRADICTION)
                }
            result.pairs.map { it.relation } shouldBe
                listOf(
                    PairRelation.NotChecked("geometry_error"),
                    PairRelation.NotChecked("contradiction"),
                    PairRelation.NotChecked("time_budget"),
                )
        }

        "too many near pairs or instances are refused before anything is related" {
            val crowded = List(65) { cube(0.0) }
            var asked = 0
            shouldThrow<InterferenceLimitException> {
                AssemblyInterference.check(crowded, 0.0, { true }) { _, _ ->
                    asked++
                    BodyRelation.Contact
                }
            }
            shouldThrow<InterferenceLimitException> {
                AssemblyInterference.check(List(257) { cube(it * 100.0) }, 0.0, { true }) { _, _ ->
                    BodyRelation.Contact
                }
            }
            asked shouldBe 0
        }

        "a leaf without a shape is named, a shapeless sub-assembly is not" {
            val top = pd("TOP")
            val sub = pd("SUB")
            val leaf = pd("LEAF")
            val grease = pd("GREASE")
            val roots: List<Any> =
                listOf(usage("U-SUB", top, sub), usage("U-LEAF", sub, leaf), usage("U-GREASE", top, grease))
            val unchecked = AssemblyInterference.uncheckedUsages(roots, listOf(leaf))
            unchecked.map { Triple(it.label, it.partNumber, it.reason) } shouldBe
                listOf(Triple("U-GREASE", "GREASE", "no_shape"))
            AssemblyInterference.uncheckedUsages(roots, listOf(leaf, grease)).shouldBeEmpty()
        }

        "only the placement of a component with sketches and no body is left out" {
            val top = pd("TOP")
            val sub = pd("SUB")
            val part = pd("PART")
            val drawing = pd("DRAWING")
            val sketch = pd("SKETCH")
            val empty = pd("EMPTY")
            val uSub = usage("U-SUB", top, sub)
            val uDrawing = usage("U-DRAWING", top, drawing)
            val uEmpty = usage("U-EMPTY", top, empty)
            val roots: List<Any> =
                listOf(uSub, usage("U-PART", sub, part), uDrawing, usage("U-SKETCH", drawing, sketch), uEmpty)
            val placements = listOf(uSub, uDrawing, uEmpty).map { UsagePlacement(it, RigidPlacement.IDENTITY) }
            AssemblyInterference
                .bodyPlacements(roots, listOf(part), listOf(sub, sketch), placements)
                .map { it.usage.id } shouldBe listOf("U-SUB", "U-EMPTY")
        }

        "a cycle of components without a body is refused" {
            val top = pd("TOP")
            val a = pd("SA")
            val b = pd("SB")
            val roots: List<Any> = listOf(usage("U1", top, a), usage("U2", a, b), usage("U3", b, a))
            shouldThrow<ShapeExportException> { AssemblyInterference.rejectUsageCycles(roots) }
            AssemblyInterference.rejectUsageCycles(roots.dropLast(1))
        }

        "a usage with an occurrence is unsupported" {
            val top = pd("TOP")
            val part = pd("PART")
            val occurrence = productDefinitionOccurrence("O") { definition = part }.getOrThrow()
            val usage =
                nextAssemblyUsageOccurrence("U-O") {
                    name = "U-O"
                    relatingProductDefinition = top
                    relatedProductDefinition = occurrence
                }.getOrThrow()
            val entry = AssemblyInterference.uncheckedUsages(listOf(usage, usage), listOf(part)).single()
            entry.label shouldBe "U-O"
            entry.partNumber shouldBe null
            entry.reason shouldBe "unsupported_usage"
        }
    })
