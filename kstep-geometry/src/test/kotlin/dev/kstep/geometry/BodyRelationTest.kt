package dev.kstep.geometry

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private fun raw(vararg values: Double) = doubleArrayOf(*values)

/** The pure decoder of a body relation (ADR-0216). */
class BodyRelationTest :
    StringSpec({
        val nan = Double.NaN

        "the four states are decoded" {
            decodeBodyRelation(raw(0.0, nan, 2.5, 0.0)) shouldBe BodyRelation.Separate(2.5)
            decodeBodyRelation(raw(1.0, nan, 0.0, 0.0)) shouldBe BodyRelation.Contact
            decodeBodyRelation(raw(2.0, 8.0, nan, 0.0)) shouldBe BodyRelation.Overlap(8.0)
            decodeBodyRelation(raw(2.0, nan, nan, 0.0)) shouldBe BodyRelation.Overlap(null)
            UndeterminedReason.entries.forEachIndexed { i, reason ->
                decodeBodyRelation(raw(3.0, nan, nan, i + 1.0)) shouldBe BodyRelation.Undetermined(reason)
            }
        }

        "a wrong length, an unknown state and a bad number are errors, never a relation" {
            val bad =
                listOf(
                    raw(),
                    raw(0.0, nan, 1.0),
                    raw(0.0, nan, 1.0, 0.0, 0.0),
                    raw(4.0, nan, 1.0, 0.0),
                    raw(nan, nan, 1.0, 0.0),
                    raw(0.0, nan, nan, 0.0),
                    raw(0.0, nan, -1.0, 0.0),
                    raw(0.0, nan, Double.POSITIVE_INFINITY, 0.0),
                    raw(1.0, nan, nan, 0.0),
                    raw(2.0, -1.0, nan, 0.0),
                    raw(2.0, Double.POSITIVE_INFINITY, nan, 0.0),
                    raw(3.0, nan, nan, 0.0),
                    raw(3.0, nan, nan, 9.0),
                    raw(3.0, nan, nan, 1.5),
                )
            for (values in bad) shouldThrow<IllegalStateException> { decodeBodyRelation(values) }
        }
    })
