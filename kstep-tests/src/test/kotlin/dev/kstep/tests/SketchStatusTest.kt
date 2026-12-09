package dev.kstep.tests

import dev.kstep.script.SketchStatus
import dev.kstep.script.status
import dev.kstep.shape.SketchAssignment
import dev.kstep.sketch.SketchErrorKind
import dev.kstep.sketch.SketchException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The sketch status vocabulary and the DOF carried by a sketch assignment (L3, ADR-0133). */
class SketchStatusTest :
    StringSpec({
        "no free degrees of freedom is fully constrained" {
            SketchStatus.ofDegreesOfFreedom(0) shouldBe SketchStatus.FULLY_CONSTRAINED
        }

        "free degrees of freedom are under-constrained" {
            SketchStatus.ofDegreesOfFreedom(1) shouldBe SketchStatus.UNDER_CONSTRAINED
            SketchStatus.ofDegreesOfFreedom(7) shouldBe SketchStatus.UNDER_CONSTRAINED
        }

        "the status ids are the stable contract strings" {
            SketchStatus.entries.map { it.id } shouldBe
                listOf("fully_constrained", "under_constrained", "over_constrained", "failed")
        }

        "every error kind maps to a status" {
            SketchErrorKind.entries.forEach { kind ->
                val expected =
                    when (kind) {
                        SketchErrorKind.OVER_CONSTRAINED -> SketchStatus.OVER_CONSTRAINED
                        SketchErrorKind.UNDER_CONSTRAINED -> SketchStatus.UNDER_CONSTRAINED
                        else -> SketchStatus.FAILED
                    }
                SketchException(kind, "x").status() shouldBe expected
            }
        }

        "the degrees of freedom are carried by the assignment and default to 0" {
            val pd = AssemblyTestModel().pd("SK")
            SketchAssignment(pd, emptyList()).degreesOfFreedom shouldBe 0
            SketchAssignment(pd, emptyList(), degreesOfFreedom = 3).degreesOfFreedom shouldBe 3
        }

        "a negative degreesOfFreedom is rejected" {
            shouldThrow<IllegalArgumentException> {
                SketchAssignment(
                    productDefinition = AssemblyTestModel().pd("SK"),
                    curves = emptyList(),
                    degreesOfFreedom = -1,
                )
            }
        }
    })
