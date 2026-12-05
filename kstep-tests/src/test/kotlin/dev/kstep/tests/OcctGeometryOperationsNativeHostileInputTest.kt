package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.occt.OcctBridge
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.lang.reflect.InvocationTargetException

/**
 * Welle J (ADR-0029), the T-19 analogue: every new `native*` function is called DIRECTLY via
 * reflection with hostile input that OcctKernel's own Kotlin validation would never let through,
 * proving the native side re-validates independently and that nothing crashes the JVM.
 */
class OcctGeometryOperationsNativeHostileInputTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val dbl = java.lang.Double.TYPE
        val lng = java.lang.Long.TYPE
        val int = Integer.TYPE

        fun method(
            name: String,
            vararg types: Class<*>,
        ) = OcctBridge::class.java.getDeclaredMethod(name, *types)

        fun cause(block: () -> Any?): Throwable? = shouldThrow<InvocationTargetException> { block() }.cause

        "hostile inputs to the cone, sphere and revolve-about-line functions never crash".config(enabled = available) {
            val d = DoubleArray::class.java
            val i = IntArray::class.java
            val maps = Array<IntArray?>::class.java

            fun rejected(block: () -> Any?) {
                val c = cause(block)
                (c is IllegalArgumentException || c is IllegalStateException || c is NullPointerException) shouldBe true
            }
            val cone = method("nativeMakeCone", *Array(9) { dbl })
            val good = arrayOf<Any>(1.0, 2.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
            val badCone =
                listOf(
                    mapOf(0 to Double.NaN),
                    mapOf(1 to Double.POSITIVE_INFINITY),
                    mapOf(0 to -1.0),
                    mapOf(0 to 2.0),
                    mapOf(0 to 0.0, 1 to 0.0),
                    mapOf(2 to 0.0),
                    mapOf(2 to 1e7),
                    mapOf(3 to 1e300),
                    mapOf(8 to 0.0),
                    mapOf(6 to Double.NaN),
                )
            badCone.forEach { change ->
                val args = good.copyOf().also { a -> change.forEach { (k, v) -> a[k] = v } }
                rejected { cone.invoke(OcctBridge, *args) }
            }
            val sphere = method("nativeMakeSphere", dbl, dbl, dbl, dbl)
            listOf(0.0, -1.0, Double.NaN, 6e6, 1e300).forEach { r ->
                rejected { sphere.invoke(OcctBridge, r, 0.0, 0.0, 0.0) }
            }
            rejected { sphere.invoke(OcctBridge, 1.0, 1e300, 0.0, 0.0) }

            val square = doubleArrayOf(1.0, 0.0, 2.0, 0.0, 2.0, 1.0, 1.0, 1.0)
            val profile = method("nativeRevolveProfileLine", d, dbl, dbl, dbl, dbl, dbl)
            val profileNamed = method("nativeRevolveProfileLineNamed", d, dbl, dbl, dbl, dbl, dbl, d, d, maps)
            val region = method("nativeRevolveRegionLine", i, i, d, dbl, dbl, dbl, dbl, dbl)
            val regionNamed = method("nativeRevolveRegionLineNamed", i, i, d, dbl, dbl, dbl, dbl, dbl, d, d, maps)
            val sizes = intArrayOf(1)
            val kinds = intArrayOf(2)
            val circle = doubleArrayOf(10.0, 0.0, 2.0, 0.0, 0.0, 0.0)
            // originX, originY, dirX, dirY
            val lines =
                listOf(
                    listOf(0.0, 0.0, 0.0, 0.0),
                    listOf(0.0, 0.0, Double.NaN, 1.0),
                    listOf(0.0, 0.0, 0.0, Double.POSITIVE_INFINITY),
                    listOf(0.0, 0.0, Double.MAX_VALUE, Double.MAX_VALUE),
                    listOf(1e300, 0.0, 0.0, 1.0),
                    listOf(Double.NaN, 0.0, 0.0, 1.0),
                )
            lines.forEach { (ox, oy, dx, dy) ->
                rejected { profile.invoke(OcctBridge, square, 360.0, ox, oy, dx, dy) }
                rejected {
                    profileNamed.invoke(
                        OcctBridge,
                        square,
                        360.0,
                        ox,
                        oy,
                        dx,
                        dy,
                        DoubleArray(0),
                        DoubleArray(0),
                        arrayOfNulls<IntArray>(1),
                    )
                }
                rejected { region.invoke(OcctBridge, sizes, kinds, circle, 360.0, ox, oy, dx, dy) }
                rejected {
                    regionNamed.invoke(
                        OcctBridge,
                        sizes,
                        kinds,
                        circle,
                        360.0,
                        ox,
                        oy,
                        dx,
                        dy,
                        DoubleArray(0),
                        DoubleArray(0),
                        arrayOfNulls<IntArray>(1),
                    )
                }
            }
            // crossing profile and region, bad angle, bad arrays
            rejected { profile.invoke(OcctBridge, square, 360.0, 1.5, 0.0, 0.0, 1.0) }
            rejected { region.invoke(OcctBridge, sizes, kinds, circle, 360.0, 10.0, 0.0, 0.0, 1.0) }
            rejected { profile.invoke(OcctBridge, square, Double.NaN, 0.0, 0.0, 0.0, 1.0) }
            rejected { region.invoke(OcctBridge, sizes, kinds, circle, 400.0, 0.0, 0.0, 0.0, 1.0) }
            rejected { profile.invoke(OcctBridge, DoubleArray(7), 360.0, 0.0, 0.0, 0.0, 1.0) }
            rejected { profile.invoke(OcctBridge, null, 360.0, 0.0, 0.0, 0.0, 1.0) }
            rejected { region.invoke(OcctBridge, null, kinds, circle, 360.0, 0.0, 0.0, 0.0, 1.0) }
            rejected {
                profileNamed.invoke(OcctBridge, square, 360.0, 0.0, 0.0, 0.0, 1.0, null, null, null)
            }

            // the coordinate-axis functions still refuse an unknown axis with their old message
            val oldProfile = method("nativeRevolveProfile", d, dbl, int)
            cause { oldProfile.invoke(OcctBridge, square, 360.0, 2) }!!.message shouldBe
                "nativeRevolveProfile: axis must be 0 (X) or 1 (Y), got 2"
            val oldRegion = method("nativeRevolveRegion", i, i, d, dbl, int)
            cause { oldRegion.invoke(OcctBridge, sizes, kinds, circle, 360.0, 2) }!!.message shouldBe
                "nativeRevolveRegion: axis must be 0 (X) or 1 (Y), got 2"

            val box = OcctBridge.nativeMakeBox(1.0, 1.0, 1.0)
            (box != 0L) shouldBe true
            OcctBridge.nativeReleaseShape(box)
        }

        "hostile inputs to every new native function yield documented exceptions, never a crash".config(
            enabled = available,
        ) {
            val handle = OcctBridge.nativeMakeBox(1.0, 1.0, 1.0)
            try {
                val transform = method("nativeTransformShape", lng, DoubleArray::class.java)
                val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
                (cause { transform.invoke(OcctBridge, handle, null) } is NullPointerException) shouldBe true
                (cause { transform.invoke(OcctBridge, handle, DoubleArray(11)) } is IllegalArgumentException) shouldBe
                    true
                val scaled = identity.copyOf().also { it[0] = 2.0 }
                (cause { transform.invoke(OcctBridge, handle, scaled) } is IllegalArgumentException) shouldBe true
                val mirrored = identity.copyOf().also { it[0] = -1.0 }
                (cause { transform.invoke(OcctBridge, handle, mirrored) } is IllegalArgumentException) shouldBe true
                val nan = identity.copyOf().also { it[3] = Double.NaN }
                (cause { transform.invoke(OcctBridge, handle, nan) } is IllegalArgumentException) shouldBe true
                val far = identity.copyOf().also { it[3] = 1e12 }
                (cause { transform.invoke(OcctBridge, handle, far) } is IllegalArgumentException) shouldBe true
                (cause { transform.invoke(OcctBridge, 987654321L, identity) } is IllegalStateException) shouldBe true

                val cylinder = method("nativeMakeCylinder", dbl, dbl, dbl, dbl, dbl, dbl, dbl, dbl)
                (
                    cause {
                        cylinder.invoke(OcctBridge, Double.NaN, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
                    } is IllegalArgumentException
                ) shouldBe
                    true
                (
                    cause {
                        cylinder.invoke(
                            OcctBridge,
                            1.0,
                            1e12,
                            0.0,
                            0.0,
                            0.0,
                            0.0,
                            0.0,
                            1.0,
                        )
                    } is IllegalArgumentException
                ) shouldBe
                    true
                (
                    cause {
                        cylinder.invoke(
                            OcctBridge,
                            1.0,
                            1.0,
                            1e12,
                            0.0,
                            0.0,
                            0.0,
                            0.0,
                            1.0,
                        )
                    } is IllegalArgumentException
                ) shouldBe
                    true
                (
                    cause {
                        cylinder.invoke(
                            OcctBridge,
                            1.0,
                            1.0,
                            0.0,
                            0.0,
                            0.0,
                            0.0,
                            0.0,
                            0.0,
                        )
                    } is IllegalArgumentException
                ) shouldBe
                    true

                val boolOp = method("nativeBooleanOp", int, lng, lng)
                (cause { boolOp.invoke(OcctBridge, 7, handle, handle) } is IllegalArgumentException) shouldBe true
                (cause { boolOp.invoke(OcctBridge, -1, handle, handle) } is IllegalArgumentException) shouldBe true
                (cause { boolOp.invoke(OcctBridge, 0, handle, 987654321L) } is IllegalStateException) shouldBe true
                (cause { boolOp.invoke(OcctBridge, 0, 987654321L, handle) } is IllegalStateException) shouldBe true

                val revolve = method("nativeRevolveProfile", DoubleArray::class.java, dbl, int)
                val tri = doubleArrayOf(1.0, 0.0, 2.0, 0.0, 1.0, 1.0)
                (cause { revolve.invoke(OcctBridge, null, 90.0, 1) } is NullPointerException) shouldBe true
                (
                    cause {
                        revolve.invoke(
                            OcctBridge,
                            doubleArrayOf(1.0, 0.0, 2.0),
                            90.0,
                            1,
                        )
                    } is IllegalArgumentException
                ) shouldBe
                    true
                (cause { revolve.invoke(OcctBridge, tri, Double.NaN, 1) } is IllegalArgumentException) shouldBe true
                (cause { revolve.invoke(OcctBridge, tri, 0.0, 1) } is IllegalArgumentException) shouldBe true
                (cause { revolve.invoke(OcctBridge, tri, 361.0, 1) } is IllegalArgumentException) shouldBe true
                (cause { revolve.invoke(OcctBridge, tri, 90.0, 5) } is IllegalArgumentException) shouldBe true
                val crossing = doubleArrayOf(-1.0, 0.0, 1.0, 0.0, 1.0, 1.0)
                (cause { revolve.invoke(OcctBridge, crossing, 90.0, 1) } is IllegalArgumentException) shouldBe true

                val chamfer = method("nativeChamferEdges", lng, IntArray::class.java, dbl)
                (cause { chamfer.invoke(OcctBridge, handle, null, 0.1) } is NullPointerException) shouldBe true
                (cause { chamfer.invoke(OcctBridge, handle, IntArray(0), 0.1) } is IllegalArgumentException) shouldBe
                    true
                (cause { chamfer.invoke(OcctBridge, handle, IntArray(513), 0.1) } is IllegalArgumentException) shouldBe
                    true
                (cause { chamfer.invoke(OcctBridge, handle, intArrayOf(0), 1e12) } is IllegalArgumentException) shouldBe
                    true
                (
                    cause {
                        chamfer.invoke(
                            OcctBridge,
                            handle,
                            intArrayOf(0),
                            Double.NaN,
                        )
                    } is IllegalArgumentException
                ) shouldBe
                    true
                (cause { chamfer.invoke(OcctBridge, handle, intArrayOf(-1), 0.1) } is IllegalArgumentException) shouldBe
                    true
                (
                    cause {
                        chamfer.invoke(
                            OcctBridge,
                            handle,
                            intArrayOf(9999),
                            0.1,
                        )
                    } is IllegalArgumentException
                ) shouldBe
                    true
                (cause { chamfer.invoke(OcctBridge, 987654321L, intArrayOf(0), 0.1) } is IllegalStateException) shouldBe
                    true
            } finally {
                OcctBridge.nativeReleaseShape(handle)
            }
            OcctKernel.occtVersion() shouldNotBe ""
        }
    })
