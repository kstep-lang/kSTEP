package dev.kstep.geometry

import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain

/**
 * Wave 8c (ADR-0183): every rule of `helix(...)` / [OcctKernel.makeHelix] is checked before any native call. The
 * rejections are asserted by message only; the accepted boundary case is asserted without depending on OCCT.
 */
class HelixValidationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun message(block: () -> Unit): String = shouldThrow<IllegalArgumentException> { block() }.message!!

        "NaN, infinite, zero and negative radius, pitch and height are rejected, naming the argument" {
            listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY).forEach { bad ->
                message { helix(bad, 1.0, 5.0) } shouldContain "radius"
                message { helix(1.0, bad, 5.0) } shouldContain "pitch"
                message { helix(1.0, 1.0, bad) } shouldContain "height"
            }
        }

        "more than 1000 turns are rejected and exactly 1000 pass validation" {
            message { helix(1.0, 1.0, 1000.0001) } shouldContain "turns"
            message { OcctKernel.makeHelix(1.0, 0.5, 500.0001) } shouldContain "at most 1000"
            // 1000 turns: passes validation; without OCCT the first thing that can fail is availability.
            if (available) {
                OcctKernel.makeHelix(1.0, 0.5, 500.0).close()
            } else {
                shouldThrow<OcctUnavailableException> { OcctKernel.makeHelix(1.0, 0.5, 500.0) }
            }
        }

        "a coordinate beyond 1e7 or not finite is rejected" {
            message { helix(1.0, 1.0, 5.0, center = Point3(2.0e7, 0.0, 0.0)) } shouldContain "x"
            message { helix(1.0, 1.0, 5.0, center = Point3(0.0, -2.0e7, 0.0)) } shouldContain "y"
            message { helix(1.0, 1.0, 5.0, center = Point3(0.0, 0.0, Double.NaN)) } shouldContain "z"
            shouldThrow<IllegalArgumentException> {
                helix(1.0, 1.0, 5.0, center = Point3(Double.POSITIVE_INFINITY, 0.0, 0.0))
            }
        }

        "a zero or non-finite axis is rejected" {
            shouldThrow<IllegalArgumentException> { Direction3(0.0, 0.0, 0.0) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeHelix(
                    1.0,
                    1.0,
                    5.0,
                    dirX = 0.0,
                    dirY = 0.0,
                    dirZ = 0.0,
                )
            }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeHelix(1.0, 1.0, 5.0, dirX = Double.NaN, dirY = 0.0, dirZ = 1.0)
            }
        }

        "makeHelix fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> { OcctKernel.makeHelix(1.0, 1.0, 5.0) }
        }
    })
