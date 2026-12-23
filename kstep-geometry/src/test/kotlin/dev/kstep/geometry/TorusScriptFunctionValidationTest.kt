package dev.kstep.geometry

import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain

/** Wave 8a-2 (ADR-0175): every rule of the `torus(...)` script function is checked before any native call, so no OCCT is needed. */
class TorusScriptFunctionValidationTest :
    StringSpec({
        fun message(block: () -> Unit): String = shouldThrow<IllegalArgumentException> { block() }.message!!

        "major radius smaller than, equal to or barely above the minor radius is rejected as not a ring torus" {
            message { torus(1.0, 2.0) } shouldContain "ring torus"
            message { torus(2.0, 2.0) } shouldContain "ring torus"
        }

        "a major radius above the kernel limit is rejected" {
            message { torus(6.0e6, 5.0e6) } shouldContain "at most"
        }

        "a too slender torus is rejected" {
            message { torus(2000.0, 1.0) } shouldContain "times minorRadius"
        }

        "zero, negative, NaN and infinite radii are rejected" {
            listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY).forEach { bad ->
                shouldThrow<IllegalArgumentException> { torus(bad, 1.0) }
                shouldThrow<IllegalArgumentException> { torus(10.0, bad) }
            }
        }

        "a non-finite center coordinate is rejected" {
            shouldThrow<IllegalArgumentException> { torus(10.0, 2.0, center = Point3(Double.NaN, 0.0, 0.0)) }
            shouldThrow<IllegalArgumentException> {
                torus(
                    10.0,
                    2.0,
                    center = Point3(0.0, Double.POSITIVE_INFINITY, 0.0),
                )
            }
        }

        "a zero-length axis is rejected by Direction3 itself" {
            shouldThrow<IllegalArgumentException> { Direction3(0.0, 0.0, 0.0) }
        }
    })
