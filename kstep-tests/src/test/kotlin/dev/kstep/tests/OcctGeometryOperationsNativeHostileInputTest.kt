package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.occt.OcctBridge
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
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

        "hostile inputs to the sweep and loft native functions never crash".config(enabled = available) {
            val d = DoubleArray::class.java
            val i = IntArray::class.java
            val sweep = method("nativeSweepRegion", i, i, d, d, i, d)
            val loft = method("nativeLoft", i, i, d, d, java.lang.Boolean.TYPE)

            fun circles(vararg radii: Double) =
                DoubleArray(radii.size * 6).also { a -> radii.forEachIndexed { k, r -> a[k * 6 + 2] = r } }

            fun line(
                x: Double,
                z: Double,
            ) = doubleArrayOf(0.0, 0.0, 0.0, x, 0.0, z)

            fun arc(
                mx: Double,
                mz: Double,
                x: Double,
                z: Double,
            ) = doubleArrayOf(mx, 0.0, mz, x, 0.0, z)
            val one = intArrayOf(1)
            val kind = intArrayOf(2)
            val disc = circles(2.0)
            val start = doubleArrayOf(0.0, 0.0, 0.0)
            val before = OcctBridge.nativeLiveShapeCount()

            fun swept(vararg args: Any?) = cause { sweep.invoke(OcctBridge, *args) }
            (swept(null, kind, disc, start, intArrayOf(0), line(0.0, 5.0)) is NullPointerException) shouldBe true
            (swept(one, kind, disc, null, intArrayOf(0), line(0.0, 5.0)) is NullPointerException) shouldBe true
            val badPaths =
                listOf(
                    intArrayOf(0) to DoubleArray(5),
                    intArrayOf() to DoubleArray(0),
                    IntArray(65) to DoubleArray(390),
                    intArrayOf(0) to line(Double.NaN, 5.0),
                    intArrayOf(0) to line(0.0, Double.POSITIVE_INFINITY),
                    intArrayOf(2) to line(0.0, 5.0),
                    intArrayOf(-1) to line(0.0, 5.0),
                    intArrayOf(0) to line(0.0, 1e-5),
                    intArrayOf(0) to line(3.0, 5.0),
                    intArrayOf(0, 0) to line(0.0, 5.0) + line(5.0, 10.0),
                    intArrayOf(1) to arc(0.0, 2.0, 0.0, 4.0),
                    // radius 1 with a profile reach of 2
                    intArrayOf(1) to arc(0.2929, 0.7071, 1.0, 1.0),
                    intArrayOf(0) to line(0.0, 5000.0),
                )
            badPaths.forEach { (kinds, data) ->
                (swept(one, kind, disc, start, kinds, data) is IllegalArgumentException) shouldBe true
            }
            // A profile with a 1e-5 hole crashes OCCT with SIGSEGV: the native size check must stop it.
            (
                swept(intArrayOf(1, 1), intArrayOf(2, 2), circles(10.0, 1e-5), start, intArrayOf(0), line(0.0, 5.0))
                    is IllegalArgumentException
            ) shouldBe true
            // A loop crossing itself passes the native per-segment checks; only the self-interference check sees it.
            val crossing =
                line(0.0, 10.0) + arc(8.5355339059, 13.5355339059, 5.0, 5.0) + line(-5.0, 5.0)
            swept(one, kind, circles(1.0), start, intArrayOf(0, 1, 0), crossing)!!.message!! shouldContain
                "intersects itself"

            fun lofted(
                sizes: IntArray?,
                kinds: IntArray,
                data: DoubleArray,
                zs: DoubleArray,
            ) = cause { loft.invoke(OcctBridge, sizes, kinds, data, zs, false) }
            val two = intArrayOf(1, 1)
            val twoKinds = intArrayOf(2, 2)
            (lofted(null, twoKinds, circles(1.0, 1.0), doubleArrayOf(0.0, 1.0)) is NullPointerException) shouldBe true
            val bad =
                listOf(
                    lofted(one, kind, disc, doubleArrayOf(0.0)),
                    lofted(IntArray(17) { 1 }, IntArray(17) { 2 }, DoubleArray(102), DoubleArray(17) { it.toDouble() }),
                    lofted(two, twoKinds, circles(1.0, 1.0), doubleArrayOf(1.0, 0.0)),
                    lofted(two, twoKinds, circles(1.0, 1.0), doubleArrayOf(0.0, Double.NaN)),
                    lofted(two, twoKinds, circles(1.0, Double.NaN), doubleArrayOf(0.0, 1.0)),
                    lofted(two, twoKinds, circles(1.0, 1e-5), doubleArrayOf(0.0, 1.0)),
                    lofted(two, twoKinds, circles(0.01, 100.0), doubleArrayOf(0.0, 1.0)),
                    lofted(two, twoKinds, circles(1.0, 1.0), doubleArrayOf(0.0, 5000.0)),
                    lofted(two, twoKinds, circles(1.0), doubleArrayOf(0.0, 1.0)),
                    lofted(intArrayOf(1, -1), twoKinds, circles(1.0, 1.0), doubleArrayOf(0.0, 1.0)),
                    // an open section
                    lofted(
                        two,
                        intArrayOf(0, 2),
                        doubleArrayOf(0.0, 0.0, 1.0, 0.0, 0.0, 0.0) + circles(1.0),
                        doubleArrayOf(0.0, 1.0),
                    ),
                )
            bad.forEach { (it is IllegalArgumentException) shouldBe true }
            OcctBridge.nativeLiveShapeCount() shouldBe before
        }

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

            val torus = method("nativeMakeTorus", dbl, dbl, dbl, dbl, dbl, dbl, dbl, dbl)
            listOf(
                listOf(10.0, 0.0),
                listOf(10.0, Double.NaN),
                listOf(6e6, 1e4),
                listOf(2.0, 2.0),
                listOf(1.0, 2.0),
                listOf(1001.0, 1.0),
            ).forEach { (rMajor, rMinor) ->
                rejected { torus.invoke(OcctBridge, rMajor, rMinor, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0) }
            }
            rejected { torus.invoke(OcctBridge, 10.0, 2.0, 1e300, 0.0, 0.0, 0.0, 0.0, 1.0) }
            rejected { torus.invoke(OcctBridge, 10.0, 2.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0) }

            // ADR-0182: B-spline surface patch.
            val bs =
                method(
                    "nativeMakeBsplineSurface",
                    int,
                    int,
                    DoubleArray::class.java,
                    DoubleArray::class.java,
                    int,
                    int,
                    DoubleArray::class.java,
                    IntArray::class.java,
                    DoubleArray::class.java,
                    IntArray::class.java,
                )
            val poles = doubleArrayOf(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0)
            val ends = doubleArrayOf(0.0, 1.0)
            val mults = intArrayOf(2, 2)

            fun bsplineCall(
                rows: Int = 2,
                cols: Int = 2,
                p: DoubleArray? = poles,
                w: DoubleArray? = null,
                du: Int = 1,
                dv: Int = 1,
                uk: DoubleArray? = ends,
                um: IntArray? = mults,
                vk: DoubleArray? = ends,
                vm: IntArray? = mults,
            ) = bs.invoke(OcctBridge, rows, cols, p, w, du, dv, uk, um, vk, vm)
            // The unmodified call must work and yield a handle; closing it keeps the registry clean.
            val handle = bsplineCall() as Long
            handle shouldNotBe 0L
            OcctBridge.nativeReleaseShape(handle)
            rejected { bsplineCall(p = null) }
            rejected { bsplineCall(uk = null) }
            rejected { bsplineCall(um = null) }
            rejected { bsplineCall(vk = null) }
            rejected { bsplineCall(vm = null) }
            rejected { bsplineCall(p = DoubleArray(11)) }
            rejected { bsplineCall(p = DoubleArray(13)) }
            rejected { bsplineCall(rows = 65536, cols = 65536) }
            rejected { bsplineCall(rows = Int.MAX_VALUE, cols = Int.MAX_VALUE) }
            rejected { bsplineCall(rows = 1) }
            rejected { bsplineCall(rows = -1) }
            rejected {
                bsplineCall(
                    p = doubleArrayOf(0.0, 0.0, Double.NaN, 0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0),
                )
            }
            rejected { bsplineCall(p = DoubleArray(12) { 1e300 }) }
            rejected { bsplineCall(w = doubleArrayOf(1.0, 0.0, 1.0, 1.0)) }
            rejected { bsplineCall(w = doubleArrayOf(1.0, 1.0, 1.0)) }
            rejected { bsplineCall(w = doubleArrayOf(1.0, Double.NaN, 1.0, 1.0)) }
            rejected { bsplineCall(w = doubleArrayOf(1.0, 1e4, 1.0, 1.0)) }
            rejected { bsplineCall(du = 9) }
            rejected { bsplineCall(du = 0) }
            rejected { bsplineCall(du = 2) }
            rejected { bsplineCall(uk = doubleArrayOf(1.0, 0.0)) }
            rejected { bsplineCall(uk = doubleArrayOf(0.0, 1e-12)) }
            rejected { bsplineCall(uk = doubleArrayOf(0.0, Double.NaN)) }
            rejected { bsplineCall(um = intArrayOf(2, 3)) }
            rejected { bsplineCall(um = intArrayOf(1, 2)) }
            rejected { bsplineCall(um = intArrayOf(2, 2, 2)) }
            rejected { bsplineCall(uk = doubleArrayOf(0.0, 0.5, 1.0), um = intArrayOf(2, 1, 2)) }
            rejected { bsplineCall(uk = doubleArrayOf(0.0, 0.5, 1.0), um = intArrayOf(2, 2, 2)) }
            rejected { bsplineCall(vk = doubleArrayOf(0.0, 1.0, 2.0)) }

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
