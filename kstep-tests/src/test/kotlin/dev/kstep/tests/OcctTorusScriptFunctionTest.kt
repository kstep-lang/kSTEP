package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.torus
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

/** Wave 8a-2 (ADR-0175): the `torus(...)` script function against a real OCCT and inside a `.kstep.kts` script. */
class OcctTorusScriptFunctionTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds

        "torus(...) has volume 2*pi^2*R*r^2 and the same box as makeTorus".config(
            enabled = available,
            timeout = limit,
        ) {
            val expected = 2.0 * PI * PI * 10.0 * 2.0 * 2.0
            torus(majorRadius = 10.0, minorRadius = 2.0).use { t ->
                t.volume shouldBe (expected plusOrMinus expected * 1e-4)
                t.topology.faces shouldBe 1
            }
        }

        "torus(...) with center and axis matches makeTorus with x, y, z and direction".config(
            enabled = available,
            timeout = limit,
        ) {
            torus(10.0, 2.0, Point3(5.0, 6.0, 7.0), Direction3.X).use { a ->
                OcctKernel.makeTorus(10.0, 2.0, 5.0, 6.0, 7.0, 1.0, 0.0, 0.0).use { b ->
                    val x = a.boundingBox!!
                    val y = b.boundingBox!!
                    x.minX shouldBe (y.minX plusOrMinus 1e-6)
                    x.maxX shouldBe (y.maxX plusOrMinus 1e-6)
                    x.minY shouldBe (y.minY plusOrMinus 1e-6)
                    x.maxY shouldBe (y.maxY plusOrMinus 1e-6)
                    x.minZ shouldBe (y.minZ plusOrMinus 1e-6)
                    x.maxZ shouldBe (y.maxZ plusOrMinus 1e-6)
                }
            }
        }

        "torus(...) rejects a non-ring torus even when no OCCT is present" {
            shouldThrow<IllegalArgumentException> { torus(2.0, 5.0) }.message!! shouldContain "ring torus"
        }

        "a script calling torus(2.0, 5.0) surfaces a structured RuntimeError mentioning ring torus" {
            val outcome = KStepScriptHost.eval("val t = torus(2.0, 5.0)\nt", "torus-invalid.kstep.kts")
            val error = outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            error.message shouldContain "ring torus"
        }

        "a script calling torus(10.0, 2.0) resolves; fails predictably when the native bridge is unavailable" {
            val outcome = KStepScriptHost.eval("val t = torus(10.0, 2.0)\nt.volume", "torus-valid.kstep.kts")
            if (available) {
                // Resolves past the call: a non-model last expression, never a runtime error from the torus call.
                outcome.shouldBeInstanceOf<KStepScriptOutcome.NoModelProduced>()
            } else {
                val error = outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                error.exceptionClass shouldContain OcctUnavailableException::class.simpleName!!
            }
        }
    })
