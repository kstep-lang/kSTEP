package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctEmptyResultException
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.ProfilePoint
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.system.measureTimeMillis
import kotlin.time.Duration.Companion.seconds

/**
 * Welle H1b (ADR-0125): a boolean with a tiny operand is verified against the operands; a tool that OCCT silently
 * dropped is rejected, every valid small case is unchanged. In-process: a rejection is an exception, never a crash.
 */
class OcctBooleanConsistencyGuardTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun cube(
            edge: Double,
            x: Double,
            y: Double,
            z: Double,
        ): OcctShape = OcctKernel.makeBox(edge, edge, edge).use { OcctKernel.translate(it, x, y, z) }

        // The tool is centred on the body corner (1, 1, 1), so only an eighth of it overlaps the body.
        fun cornerTool(s: Double) = cube(s, 1.0 - s / 2, 1.0 - s / 2, 1.0 - s / 2)

        "cut with a 1e-5 tool strictly inside is rejected instead of returning the unchanged body".config(
            enabled = available,
            timeout = 60.seconds,
        ) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                cube(1e-5, 0.5, 0.5, 0.5).use { tool ->
                    val e = shouldThrow<OcctGeometryException> { OcctKernel.cut(body, tool) }
                    e.message shouldContain "contradicts the operands"
                }
            }
        }

        "cut with a 1e-6 corner tool is rejected (the volume of the result left the possible range)".config(
            enabled = available,
            timeout = 60.seconds,
        ) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                cornerTool(1e-6).use { tool ->
                    shouldThrow<OcctGeometryException> { OcctKernel.cut(body, tool) }
                }
            }
        }

        "all three native entry points reject a lost tool".config(enabled = available, timeout = 60.seconds) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                cube(1e-5, 0.5, 0.5, 0.5).use { inside ->
                    shouldThrow<OcctGeometryException> { OcctKernel.boolean(BooleanOperation.CUT, body, inside) }
                    shouldThrow<OcctGeometryException> {
                        OcctKernel.booleanWithHistory(
                            BooleanOperation.CUT,
                            body,
                            inside,
                        )
                    }
                    shouldThrow<OcctGeometryException> {
                        OcctKernel.booleanNamed(BooleanOperation.CUT, body, inside, listOf(BooleanSection))
                    }
                }
                cornerTool(1e-6).use { corner ->
                    shouldThrow<OcctGeometryException> { OcctKernel.boolean(BooleanOperation.CUT, body, corner) }
                    shouldThrow<OcctGeometryException> {
                        OcctKernel.booleanWithHistory(
                            BooleanOperation.CUT,
                            body,
                            corner,
                        )
                    }
                    shouldThrow<OcctGeometryException> {
                        OcctKernel.booleanNamed(BooleanOperation.CUT, body, corner, listOf(BooleanSection))
                    }
                }
            }
        }

        "a valid 1e-4 corner cut and corner fuse are accepted with the exact volume and face count".config(
            enabled = available,
            timeout = 60.seconds,
        ) {
            val s = 1e-4
            val overlap = (s / 2) * (s / 2) * (s / 2)
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                cornerTool(s).use { tool ->
                    OcctKernel.cut(body, tool).use {
                        it.volume shouldBe (1.0 - overlap).plusOrMinus(1e-9)
                        it.faces.size shouldBe 9
                    }
                    OcctKernel.union(body, tool).use {
                        it.volume shouldBe (1.0 + s * s * s - overlap).plusOrMinus(1e-9)
                        it.faces.size shouldBe 12
                    }
                }
            }
        }

        "a 1e-4 hole in a unit body and in a 1000 body is accepted (a thin long tool must not raise a false alarm)"
            .config(
                enabled = available,
                timeout = 60.seconds,
            ) {
                val d = 1e-4
                OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                    OcctKernel.hole(body, d, 1.0, 0.5, 0.5, 1.0).use {
                        it.volume shouldBe (1.0 - PI * (d / 2) * (d / 2)).plusOrMinus(1e-9)
                        it.faces.size shouldBe 7
                    }
                }
                OcctKernel.makeBox(1000.0, 1000.0, 1000.0).use { body ->
                    OcctKernel.hole(body, d, 1000.0, 500.0, 500.0, 1000.0).use { it.faces.size shouldBe 7 }
                }
            }

        "a large curved cut is not verified and unchanged (cylinder of radius 10 through a cube of 100)".config(
            enabled = available,
            timeout = 60.seconds,
        ) {
            OcctKernel.makeBox(100.0, 100.0, 100.0).use { body ->
                OcctKernel.makeCylinder(10.0, 120.0, 50.0, 50.0, -10.0, 0.0, 0.0, 1.0).use { tool ->
                    OcctKernel.cut(body, tool).use {
                        it.volume shouldBe (1e6 - PI * 100.0 * 100.0).plusOrMinus(1e-3)
                        it.faces.size shouldBe 7
                    }
                }
            }
        }

        "a tiny fuse tool fully inside the body is rejected or unchanged, never a wrong volume".config(
            enabled = available,
            timeout = 60.seconds,
        ) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                cube(1e-3, 0.5, 0.5, 0.5).use { tool ->
                    OcctKernel.union(body, tool).use {
                        it.volume shouldBe (1.0).plusOrMinus(1e-9)
                        it.faces.size shouldBe 6
                    }
                }
            }
        }

        "a tiny tool that only touches or misses the body does not raise a false alarm".config(
            enabled = available,
            timeout = 60.seconds,
        ) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                // sits on the top face, outside the body
                cube(1e-4, 0.5, 0.5, 1.0).use { touching ->
                    OcctKernel.cut(body, touching).use {
                        it.volume shouldBe (1.0).plusOrMinus(1e-9)
                        it.faces.size shouldBe 6
                    }
                }
                // far away
                cube(1e-4, 5.0, 5.0, 5.0).use { far ->
                    OcctKernel.cut(body, far).use { it.volume shouldBe (1.0).plusOrMinus(1e-9) }
                }
            }
        }

        "the empty-result rules still take precedence over the consistency check".config(
            enabled = available,
            timeout = 60.seconds,
        ) {
            cube(1e-4, 0.0, 0.0, 0.0).use { tiny ->
                shouldThrow<OcctEmptyResultException> { OcctKernel.cut(tiny, tiny) }
            }
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { body ->
                shouldThrow<OcctEmptyResultException> { OcctKernel.cut(body, body) }
            }
        }

        "boolean with a tiny tool on a 200-face body stays fast (the extra check runs on a few points only)".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val n = 99
            val ring =
                (0 until n).map {
                    val a = 2.0 * PI * it / n
                    ProfilePoint(50.0 * cos(a), 50.0 * sin(a))
                }
            OcctKernel.extrudeProfile(ring, 10.0).use { body ->
                cube(1e-4, 49.0, 0.0, 9.9999).use { tool ->
                    var result: OcctShape? = null
                    val ms = measureTimeMillis { result = OcctKernel.cut(body, tool) }
                    result!!.use { it.faces.size shouldBe body.faces.size + 5 }
                    (ms < 5_000L) shouldBe true
                }
            }
        }
    })
