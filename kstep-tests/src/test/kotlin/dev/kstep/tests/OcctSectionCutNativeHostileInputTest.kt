package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.occt.OcctBridge
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.lang.reflect.InvocationTargetException

/**
 * ADR-0176: `nativeSectionCut` is called DIRECTLY with hostile input that [OcctKernel.sectionCut] would never let
 * through; the native side must re-validate independently and never crash the JVM or leak a handle.
 */
class OcctSectionCutNativeHostileInputTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val method =
            OcctBridge::class.java.getDeclaredMethod(
                "nativeSectionCut",
                java.lang.Long.TYPE,
                DoubleArray::class.java,
                java.lang.Double.TYPE,
                Integer.TYPE,
                Integer.TYPE,
                Array<DoubleArray?>::class.java,
            )

        fun call(
            handle: Long,
            axes: DoubleArray?,
            chord: Double = 0.1,
            faces: Int = 100,
            points: Int = 1000,
            holder: Array<DoubleArray?>? = arrayOfNulls(1),
        ): Throwable? =
            shouldThrow<InvocationTargetException> {
                method.invoke(OcctBridge, handle, axes, chord, faces, points, holder)
            }.cause

        val good = doubleArrayOf(0.0, 5.0, 0.0, 0.0, -1.0, 0.0, 1.0, 0.0, 0.0)

        "hostile inputs are rejected with defined exceptions and leak nothing".config(enabled = available) {
            val handle = OcctBridge.nativeMakeBox(10.0, 10.0, 10.0)
            try {
                val before = OcctBridge.nativeLiveShapeCount()
                (call(handle, null) is NullPointerException) shouldBe true
                (call(handle, good, holder = null) is NullPointerException) shouldBe true
                (call(handle, good, holder = arrayOfNulls(0)) is IllegalArgumentException) shouldBe true
                (call(handle, good.copyOf(8)) is IllegalArgumentException) shouldBe true
                (call(handle, good.copyOf(10)) is IllegalArgumentException) shouldBe true
                (call(handle, good, chord = 0.0) is IllegalArgumentException) shouldBe true
                (call(handle, good, chord = Double.NaN) is IllegalArgumentException) shouldBe true
                (call(handle, good, faces = 0) is IllegalArgumentException) shouldBe true
                (call(handle, good, points = 0) is IllegalArgumentException) shouldBe true
                val nan = good.copyOf().also { it[0] = Double.NaN }
                (call(handle, nan) is IllegalArgumentException) shouldBe true
                val far = good.copyOf().also { it[1] = 1e9 }
                (call(handle, far) is IllegalArgumentException) shouldBe true
                val nonUnit = good.copyOf().also { it[4] = -2.0 }
                (call(handle, nonUnit) is IllegalArgumentException) shouldBe true
                val skew =
                    good.copyOf().also {
                        it[6] = 0.0
                        it[7] = -1.0
                    }
                (call(handle, skew) is IllegalArgumentException) shouldBe true
                (call(0L, good) is IllegalStateException) shouldBe true
                (call(Long.MAX_VALUE, good) is IllegalStateException) shouldBe true
                (call(handle, good, faces = 3) is IllegalArgumentException) shouldBe true
                OcctBridge.nativeLiveShapeCount() shouldBe before
            } finally {
                OcctBridge.nativeReleaseShape(handle)
            }
        }
    })
