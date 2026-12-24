package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.HelixFeature
import dev.kstep.geometry.helix
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

/** Wave 8c (ADR-0183): the helical edge against a real OCCT. */
class OcctHelixTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds

        fun expectedLength(
            r: Double,
            pitch: Double,
            height: Double,
        ) = height / pitch * sqrt(Math.pow(2 * PI * r, 2.0) + pitch * pitch)

        fun length(s: OcctShape) = s.edges.sumOf { it.length }

        "length matches turns * sqrt((2 pi r)^2 + pitch^2) for several helices".config(
            enabled = available,
            timeout = limit,
        ) {
            listOf(
                Triple(5.0, 2.0, 10.0),
                Triple(1.0, 0.5, 20.0),
                Triple(3.0, 1.5, 7.0), // 4.67 turns, not an integer
                Triple(10.0, 40.0, 10.0), // a quarter turn
            ).forEach { (r, pitch, height) ->
                OcctKernel.makeHelix(r, pitch, height).use { s ->
                    val e = expectedLength(r, pitch, height)
                    length(s) shouldBe (e plusOrMinus e * 1e-3)
                }
            }
        }

        "bounding box spans +-r in x/y and 0..height in z, also for a moved center and an X axis".config(
            enabled = available,
            timeout = limit,
        ) {
            val tol = 1e-6 * 5.0 + 1e-6
            OcctKernel.makeHelix(5.0, 2.0, 10.0).use { s ->
                val b = s.boundingBox!!
                b.minX shouldBe (-5.0 plusOrMinus tol)
                b.maxX shouldBe (5.0 plusOrMinus tol)
                b.minY shouldBe (-5.0 plusOrMinus tol)
                b.maxY shouldBe (5.0 plusOrMinus tol)
                b.minZ shouldBe (0.0 plusOrMinus tol)
                b.maxZ shouldBe (10.0 plusOrMinus tol)
            }
            OcctKernel.makeHelix(5.0, 2.0, 10.0, 1.0, 2.0, 3.0).use { s ->
                val b = s.boundingBox!!
                b.minX shouldBe (-4.0 plusOrMinus tol)
                b.maxX shouldBe (6.0 plusOrMinus tol)
                b.minY shouldBe (-3.0 plusOrMinus tol)
                b.maxY shouldBe (7.0 plusOrMinus tol)
                b.minZ shouldBe (3.0 plusOrMinus tol)
                b.maxZ shouldBe (13.0 plusOrMinus tol)
            }
            // Axis along X: the extent along X is the height, the others are +-r.
            OcctKernel.makeHelix(5.0, 2.0, 10.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0).use { s ->
                val b = s.boundingBox!!
                b.minX shouldBe (0.0 plusOrMinus tol)
                b.maxX shouldBe (10.0 plusOrMinus tol)
                b.minY shouldBe (-5.0 plusOrMinus tol)
                b.maxY shouldBe (5.0 plusOrMinus tol)
                b.minZ shouldBe (-5.0 plusOrMinus tol)
                b.maxZ shouldBe (5.0 plusOrMinus tol)
            }
            // A diagonal axis keeps the length.
            OcctKernel.makeHelix(5.0, 2.0, 10.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0).use { s ->
                val e = expectedLength(5.0, 2.0, 10.0)
                length(s) shouldBe (e plusOrMinus e * 1e-3)
            }
        }

        "left and right helices have equal length and mirrored end points".config(
            enabled = available,
            timeout = limit,
        ) {
            // A quarter turn (pitch 4, height 1): the end lies at angle 90 degrees.
            OcctKernel.makeHelix(5.0, 4.0, 1.0, leftHanded = false).use { right ->
                OcctKernel.makeHelix(5.0, 4.0, 1.0, leftHanded = true).use { left ->
                    length(left) shouldBe (length(right) plusOrMinus 1e-6)
                    val r = right.edges.single()
                    val l = left.edges.single()
                    r.start.x shouldBe (5.0 plusOrMinus 1e-5)
                    r.start.y shouldBe (0.0 plusOrMinus 1e-5)
                    l.start.x shouldBe (5.0 plusOrMinus 1e-5)
                    r.end.x shouldBe (0.0 plusOrMinus 1e-5)
                    r.end.y shouldBe (5.0 plusOrMinus 1e-5)
                    l.end.x shouldBe (0.0 plusOrMinus 1e-5)
                    l.end.y shouldBe (-5.0 plusOrMinus 1e-5)
                    r.end.z shouldBe (1.0 plusOrMinus 1e-5)
                    l.end.z shouldBe (1.0 plusOrMinus 1e-5)
                }
            }
        }

        "the result is one edge, no face, no solid, volume 0".config(enabled = available, timeout = limit) {
            OcctKernel.makeHelix(5.0, 2.0, 10.0).use { s ->
                s.topology.edges shouldBe 1
                s.topology.faces shouldBe 0
                s.topology.solids shouldBe 0
                s.edges.size shouldBe 1
                s.faces.isEmpty() shouldBe true
                s.volume shouldBe 0.0
                OcctKernel.surfaceTypeCounts(s) shouldBe emptyMap()
            }
        }

        "a helix triangulates to an empty preview mesh without throwing".config(enabled = available, timeout = limit) {
            OcctKernel.makeHelix(5.0, 2.0, 10.0).use { s -> s.triangulateForPreview().triangleCount shouldBe 0 }
        }

        "1000 turns build within the limit".config(enabled = available, timeout = limit) {
            val t0 = System.nanoTime()
            OcctKernel.makeHelix(2.0, 0.5, 500.0).use { s ->
                val e = expectedLength(2.0, 0.5, 500.0)
                length(s) shouldBe (e plusOrMinus e * 1e-3)
                println("MEASURED helix 1000 turns: ${(System.nanoTime() - t0) / 1_000_000} ms")
            }
        }

        "STEP export writes the curve and the import keeps the edge length".config(
            enabled = available,
            timeout = limit,
        ) {
            OcctKernel.makeHelix(5.0, 2.0, 10.0).use { s ->
                val file = Files.createTempFile("kstep-helix", ".step")
                try {
                    s.writeStepFile(file)
                    val bytes = Files.readAllBytes(file)
                    String(bytes) shouldContain "GEOMETRIC_CURVE_SET"
                    OcctKernel.readStep(bytes).use { doc ->
                        val node = doc.nodes.single { it.kind == XcafNodeKind.PART }
                        doc.partShape(node.index).use { back ->
                            back.edges.size shouldBe 1
                            back.faces.isEmpty() shouldBe true
                            val e = expectedLength(5.0, 2.0, 10.0)
                            length(back) shouldBe (e plusOrMinus e * 1e-3)
                        }
                    }
                } finally {
                    Files.deleteIfExists(file)
                }
            }
        }

        "a helix feature rebuilds, changes and undoes".config(enabled = available, timeout = limit) {
            val history = FeatureHistory()
            history.add(HelixFeature(5.0, 2.0, 10.0))
            history.rebuild().use { length(it.final) shouldBe (expectedLength(5.0, 2.0, 10.0) plusOrMinus 0.2) }
            history.update(0) { (it as HelixFeature).copy(radius = 8.0) }
            history.rebuild().use { length(it.final) shouldBe (expectedLength(8.0, 2.0, 10.0) plusOrMinus 0.2) }
            history.undo()
            history.rebuild().use { length(it.final) shouldBe (expectedLength(5.0, 2.0, 10.0) plusOrMinus 0.2) }
            history.redo()
            history.rebuild().use { length(it.final) shouldBe (expectedLength(8.0, 2.0, 10.0) plusOrMinus 0.2) }
        }

        "the script function helix returns the same length as makeHelix".config(enabled = available, timeout = limit) {
            helix(5.0, 2.0, 10.0, Point3(1.0, 1.0, 1.0), Direction3.Z, leftHanded = true).use { s ->
                OcctKernel.makeHelix(5.0, 2.0, 10.0, 1.0, 1.0, 1.0, leftHanded = true).use { t ->
                    length(s) shouldBe (length(t) plusOrMinus 1e-9)
                }
            }
        }

        "solid-only operations reject a helix with a clear message".config(enabled = available, timeout = limit) {
            OcctKernel.makeHelix(5.0, 2.0, 10.0).use { s ->
                shouldThrow<IllegalArgumentException> { OcctKernel.shell(s, listOf(0), 1.0) }.message!! shouldContain
                    "exactly one solid"
            }
        }

        "hostile input to nativeMakeHelix is rejected without a crash".config(enabled = available, timeout = limit) {
            val dbl = java.lang.Double.TYPE
            val m =
                OcctBridge::class.java.getDeclaredMethod(
                    "nativeMakeHelix",
                    dbl,
                    dbl,
                    dbl,
                    dbl,
                    dbl,
                    dbl,
                    dbl,
                    dbl,
                    dbl,
                    java.lang.Boolean.TYPE,
                )
            val good = doubleArrayOf(1.0, 1.0, 5.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
            val before = OcctBridge.nativeLiveShapeCount()

            fun rejected(vararg change: Pair<Int, Double>) {
                val a = good.copyOf().also { arr -> change.forEach { (k, v) -> arr[k] = v } }
                val ex =
                    shouldThrow<InvocationTargetException> {
                        m.invoke(OcctBridge, a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], false)
                    }
                (ex.cause is IllegalArgumentException) shouldBe true
            }
            listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.0, 1e300).forEach { bad ->
                rejected(0 to bad)
                rejected(1 to bad)
                rejected(2 to bad)
            }
            rejected(1 to 0.001) // 5000 turns
            rejected(1 to -2.0)
            rejected(3 to 1e300)
            rejected(4 to Double.NaN)
            rejected(6 to 0.0, 7 to 0.0, 8 to 0.0) // null axis
            rejected(6 to Double.NaN)
            OcctBridge.nativeLiveShapeCount() shouldBe before
        }
    })
