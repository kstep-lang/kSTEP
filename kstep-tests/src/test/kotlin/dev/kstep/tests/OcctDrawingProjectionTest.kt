package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0166 (wave 7a): exact hidden-line projection of real OCCT shapes. Needs the native bridge (the class name
 * carries `Occt` for the CI skip gate); tolerances are relative, never byte comparisons across platforms.
 */
class OcctDrawingProjectionTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 60.seconds
        val tol = 1e-6

        fun ProjectedView.visiblePoints(): List<Pair<Double, Double>> =
            polylines.filter { it.kind == LineKind.VISIBLE }.flatMap { p ->
                (0 until p.pointCount).map { p.xy[2 * it] to p.xy[2 * it + 1] }
            }

        fun ProjectedView.allPoints(): List<Pair<Double, Double>> =
            polylines.flatMap { p -> (0 until p.pointCount).map { p.xy[2 * it] to p.xy[2 * it + 1] } }

        fun ProjectedView.visibleBox(): DoubleArray {
            val pts = visiblePoints()
            return doubleArrayOf(
                pts.minOf { it.first },
                pts.maxOf { it.first },
                pts.minOf { it.second },
                pts.maxOf { it.second },
            )
        }

        "box 10x20x30: bounding boxes of front, top and side views match the dimensions".config(
            enabled = available,
            timeout = timeout,
        ) {
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                val views =
                    box.projectHiddenLines(
                        listOf(ViewDirection.FRONT, ViewDirection.TOP, ViewDirection.RIGHT, ViewDirection.LEFT),
                    )
                val (front, top, right, left) = views
                (front.maxX - front.minX).shouldBe(10.0.plusOrMinus(tol))
                (front.maxY - front.minY).shouldBe(30.0.plusOrMinus(tol))
                (top.maxX - top.minX).shouldBe(10.0.plusOrMinus(tol))
                (top.maxY - top.minY).shouldBe(20.0.plusOrMinus(tol))
                (right.maxX - right.minX).shouldBe(20.0.plusOrMinus(tol))
                (right.maxY - right.minY).shouldBe(30.0.plusOrMinus(tol))
                right.minX.shouldBe(0.0.plusOrMinus(tol))
                left.maxX.shouldBe(0.0.plusOrMinus(tol))
                (left.maxX - left.minX).shouldBe(20.0.plusOrMinus(tol))
                // The back edges of a box project onto the front ones: hidden duplicates, drawn under the visible lines.
                front.visibleCount shouldBe 4
            }
        }

        "orientation: a pin on the +X/+Y top corner lands where the conventions say".config(
            enabled = available,
            timeout = timeout,
        ) {
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                OcctKernel.makeCylinder(2.0, 5.0, 8.0, 18.0, 30.0).use { pin ->
                    OcctKernel.union(box, pin).use { part ->
                        val (front, top, right, left) =
                            part.projectHiddenLines(
                                listOf(ViewDirection.FRONT, ViewDirection.TOP, ViewDirection.RIGHT, ViewDirection.LEFT),
                            )
                        // Front: view x = world X, view y = world Z -- the pin sits above the box at large x.
                        val frontPin = front.allPoints().filter { it.second > 30.0 + 1e-6 }
                        frontPin.isNotEmpty() shouldBe true
                        frontPin.minOf { it.first }.shouldBe(6.0.plusOrMinus(1e-3))
                        frontPin.maxOf { it.first }.shouldBe(10.0.plusOrMinus(1e-3))
                        // Top: view x = world X, view y = world Y -- the pin circle is centred at (8, 18).
                        val ring = top.allPoints().filter { abs(hypot(it.first - 8.0, it.second - 18.0) - 2.0) < 0.05 }
                        (ring.size >= 8) shouldBe true
                        ring.map { it.first }.average().shouldBe(8.0.plusOrMinus(0.3))
                        ring.map { it.second }.average().shouldBe(18.0.plusOrMinus(0.3))
                        // Right: view x = world Y (to the right for a viewer at +X); left: view x = -world Y.
                        val rightPin = right.allPoints().filter { it.second > 30.0 + 1e-6 }
                        rightPin.minOf { it.first }.shouldBe(16.0.plusOrMinus(1e-3))
                        rightPin.maxOf { it.first }.shouldBe(20.0.plusOrMinus(1e-3))
                        val leftPin = left.allPoints().filter { it.second > 30.0 + 1e-6 }
                        leftPin.minOf { it.first }.shouldBe((-20.0).plusOrMinus(1e-3))
                        leftPin.maxOf { it.first }.shouldBe((-16.0).plusOrMinus(1e-3))
                    }
                }
            }
        }

        "a blind hole from the back is hidden in the front view and does not change the visible extent".config(
            enabled = available,
            timeout = timeout,
        ) {
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                OcctKernel.makeCylinder(2.0, 8.0, 5.0, 20.0, 15.0, 0.0, -1.0, 0.0).use { drill ->
                    OcctKernel.cut(box, drill).use { part ->
                        val front = part.projectHiddenLines(listOf(ViewDirection.FRONT)).single()
                        front.hiddenCount shouldBeGreaterThan 0
                        val b = front.visibleBox()
                        b[0].shouldBe(0.0.plusOrMinus(tol))
                        b[1].shouldBe(10.0.plusOrMinus(tol))
                        b[2].shouldBe(0.0.plusOrMinus(tol))
                        b[3].shouldBe(30.0.plusOrMinus(tol))
                        // Seen from the back the same hole is a visible ring, so nothing is hidden there.
                        val hiddenPts =
                            front.polylines.filter { it.kind == LineKind.HIDDEN }.flatMap { p ->
                                (0 until p.pointCount).map { p.xy[2 * it] to p.xy[2 * it + 1] }
                            }
                        // The hole's hidden circle: points at radius 2 around (5, 15), i.e. inside the outline.
                        (hiddenPts.count { abs(hypot(it.first - 5.0, it.second - 15.0) - 2.0) < 0.05 } >= 8) shouldBe
                            true
                    }
                }
            }
        }

        "a cylinder shows its two silhouette lines in the front view".config(enabled = available, timeout = timeout) {
            OcctKernel.makeCylinder(5.0, 20.0).use { cyl ->
                val front = cyl.projectHiddenLines(listOf(ViewDirection.FRONT)).single()
                val vertical =
                    front.polylines.filter { p ->
                        p.kind == LineKind.VISIBLE &&
                            p.pointCount == 2 &&
                            kotlin.math.abs(p.xy[0] - p.xy[2]) < 1e-6 &&
                            kotlin.math.abs(kotlin.math.abs(p.xy[3] - p.xy[1]) - 20.0) < 1e-6
                    }
                (vertical.size >= 2) shouldBe true
                vertical.map { kotlin.math.abs(it.xy[0]) }.forEach { it.shouldBe(5.0.plusOrMinus(1e-6)) }
            }
        }

        "two projections of the same shape agree".config(enabled = available, timeout = timeout) {
            OcctKernel.makeCylinder(5.0, 20.0).use { cyl ->
                val a = cyl.projectHiddenLines(listOf(ViewDirection.ISOMETRIC, ViewDirection.TOP))
                val b = cyl.projectHiddenLines(listOf(ViewDirection.ISOMETRIC, ViewDirection.TOP))
                a.zip(b).forEach { (x, y) ->
                    x.polylines.size shouldBe y.polylines.size
                    x.minX.shouldBe(y.minX.plusOrMinus(tol))
                    x.maxY.shouldBe(y.maxY.plusOrMinus(tol))
                }
            }
        }

        "caps and closed shapes fail with the documented exceptions".config(enabled = available, timeout = timeout) {
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                box.projectHiddenLines(listOf(ViewDirection.FRONT)).size shouldBe 1
                val faceCap =
                    shouldThrow<IllegalArgumentException> {
                        box.projectHiddenLines(
                            listOf(ViewDirection.FRONT),
                            null,
                            1,
                            1000,
                        )
                    }
                faceCap.message!!.contains("faces") shouldBe true
                val pointCap =
                    shouldThrow<IllegalArgumentException> {
                        box.projectHiddenLines(
                            listOf(ViewDirection.FRONT),
                            null,
                            100,
                            3,
                        )
                    }
                pointCap.message!!.contains("points") shouldBe true
                shouldThrow<IllegalArgumentException> { box.projectHiddenLines(emptyList()) }
                shouldThrow<IllegalArgumentException> {
                    box.projectHiddenLines(
                        listOf(ViewDirection.FRONT, ViewDirection.FRONT),
                    )
                }
                shouldThrow<IllegalArgumentException> { box.projectHiddenLines(listOf(ViewDirection.FRONT), 0.0) }
            }
            val closed = OcctKernel.makeBox(1.0, 1.0, 1.0)
            closed.close()
            shouldThrow<IllegalStateException> { closed.projectHiddenLines(listOf(ViewDirection.FRONT)) }
        }

        "projectHiddenLines fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.makeBox(10.0, 20.0, 30.0).use { it.projectHiddenLines(listOf(ViewDirection.FRONT)) }
            }
        }
    })
