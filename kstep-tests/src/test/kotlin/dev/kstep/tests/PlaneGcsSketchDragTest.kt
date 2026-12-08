package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.sketch.DragStatus
import dev.kstep.sketch.Sketch
import dev.kstep.sketch.SketchErrorKind
import dev.kstep.sketch.SketchException
import dev.kstep.sketch.SketchPointRef
import dev.kstep.sketch.SketchSolverUnavailableException
import dev.kstep.sketch.SolvedSketch
import dev.kstep.sketch.sketch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.hypot

/** Welle G8 (ADR-0115): interactive drag of a point of a solved sketch; PlaneGCS only. */
class PlaneGcsSketchDragTest :
    StringSpec({
        val available = PlaneGcsSolver.availability() is PlaneGcsAvailability.Available
        val tol = 1e-7

        class Rect(
            val sketch: Sketch,
            val p0: SketchPointRef,
            val p1: SketchPointRef,
            val p2: SketchPointRef,
            val p3: SketchPointRef,
        )

        /** Bottom-left corner fixed; horizontal/vertical edges; optionally the bottom edge dimensioned. */
        fun rect(width: Double?): Rect {
            lateinit var p0: SketchPointRef
            lateinit var p1: SketchPointRef
            lateinit var p2: SketchPointRef
            lateinit var p3: SketchPointRef
            val s =
                sketch {
                    p0 = point(0.0, 0.0, fixed = true)
                    p1 = point(10.0, 0.0)
                    p2 = point(10.0, 5.0)
                    p3 = point(0.0, 5.0)
                    val l0 = line(p0, p1)
                    val l1 = line(p1, p2)
                    val l2 = line(p2, p3)
                    val l3 = line(p3, p0)
                    horizontal(l0)
                    vertical(l1)
                    horizontal(l2)
                    vertical(l3)
                    if (width != null) length(l0, width)
                }
            return Rect(s, p0, p1, p2, p3)
        }

        /** Fixed centre (0,0), fixed radius 5, free start (-5,0) (a fixed one would make its circle row redundant); the arc end P starts at (5,0). */
        fun circleSlider(): Pair<Sketch, SketchPointRef> {
            lateinit var p: SketchPointRef
            val s =
                sketch {
                    val c = point(0.0, 0.0, fixed = true)
                    val a = point(-5.0, 0.0)
                    p = point(5.0, 0.0)
                    arc(c, a, p, 5.0)
                }
            return s to p
        }

        "rank 2: a rectangle with only horizontal and vertical edges follows the target".config(enabled = available) {
            val r = rect(null)
            val solved = r.sketch.solve(requireFullyConstrained = false)
            solved.degreesOfFreedom shouldBe 2
            val res = solved.drag(r.p2, 7.0, 4.0)
            res.status shouldBe DragStatus.REACHED
            res.reason shouldBe null
            res.shortfall shouldBe (0.0 plusOrMinus tol)
            val s = res.solved
            s.point(r.p0).x shouldBe (0.0 plusOrMinus tol)
            s.point(r.p1).x shouldBe (7.0 plusOrMinus tol)
            s.point(r.p1).y shouldBe (0.0 plusOrMinus tol)
            s.point(r.p2).x shouldBe (7.0 plusOrMinus tol)
            s.point(r.p2).y shouldBe (4.0 plusOrMinus tol)
            s.point(r.p3).x shouldBe (0.0 plusOrMinus tol)
            s.point(r.p3).y shouldBe (4.0 plusOrMinus tol)
            s.degreesOfFreedom shouldBe 2
        }

        "rank 1: a corner of a rectangle with a dimensioned width slides vertically".config(enabled = available) {
            val r = rect(10.0)
            val solved = r.sketch.solve(requireFullyConstrained = false)
            solved.degreesOfFreedom shouldBe 1
            val res = solved.drag(r.p2, 50.0, 9.0)
            res.status shouldBe DragStatus.CONSTRAINED
            res.solved.point(r.p2).x shouldBe (10.0 plusOrMinus tol)
            res.solved.point(r.p2).y shouldBe (9.0 plusOrMinus tol)
            res.solved.point(r.p3).y shouldBe (9.0 plusOrMinus tol)
            res.shortfall shouldBe (40.0 plusOrMinus tol)
            res.reason shouldContain "p2"
        }

        "a point on a circle follows the target on the near branch".config(enabled = available) {
            val (s, p) = circleSlider()
            val solved = s.solve(requireFullyConstrained = false)
            solved.degreesOfFreedom shouldBe 2
            val res = solved.drag(p, 0.0, 3.0)
            res.status shouldBe DragStatus.CONSTRAINED
            res.solved.point(p).x shouldBe (4.0 plusOrMinus tol)
            res.solved.point(p).y shouldBe (3.0 plusOrMinus tol)
        }

        "an unreachable target on a circle ends LIMITED on the circle near its top".config(enabled = available) {
            val (s, p) = circleSlider()
            val res = s.solve(requireFullyConstrained = false).drag(p, 0.0, 8.0)
            res.status shouldBe DragStatus.LIMITED
            val a = res.achieved
            hypot(a.x, a.y) shouldBe (5.0 plusOrMinus 1e-6)
            a.y shouldBe (5.0 plusOrMinus 1e-3)
            res.reason shouldContain "p2"
            res.shortfall shouldBe (hypot(0.0 - a.x, 8.0 - a.y) plusOrMinus tol)
        }

        "a fixed-length line with a free angle swings through the continuation branch".config(enabled = available) {
            lateinit var b: SketchPointRef
            val solved =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    b = point(10.0, 0.0)
                    length(line(a, b), 10.0)
                }.solve(requireFullyConstrained = false)
            val up = solved.drag(b, 0.0, 6.0)
            up.status shouldBe DragStatus.CONSTRAINED
            up.solved.point(b).x shouldBe (8.0 plusOrMinus tol)
            up.solved.point(b).y shouldBe (6.0 plusOrMinus tol)
            val down = solved.drag(b, 0.0, -6.0)
            down.solved.point(b).x shouldBe (8.0 plusOrMinus tol)
            down.solved.point(b).y shouldBe (-6.0 plusOrMinus tol)
        }

        "a fully dimensioned rectangle cannot be dragged: BLOCKED returns the same solution".config(
            enabled = available,
        ) {
            lateinit var corner: SketchPointRef
            val solved =
                sketch {
                    val f = rectangle(0.0, 0.0, 10.0, 5.0)
                    corner = f.topRight
                }.solve()
            solved.degreesOfFreedom shouldBe 0
            val res = solved.drag(corner, 20.0, 20.0)
            res.status shouldBe DragStatus.BLOCKED
            (res.solved === solved) shouldBe true
            res.achieved.x shouldBe (10.0 plusOrMinus tol)
            res.achieved.y shouldBe (5.0 plusOrMinus tol)
            res.reason shouldContain "no remaining freedom"
        }

        "a point held by two distances to fixed points is blocked, never an exception".config(enabled = available) {
            lateinit var p: SketchPointRef
            val solved =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    val b = point(8.0, 0.0, fixed = true)
                    p = point(4.0, 3.0)
                    distance(a, p, 5.0)
                    distance(b, p, 5.0)
                }.solve()
            val res = solved.drag(p, 4.0, -10.0)
            res.status shouldBe DragStatus.BLOCKED
            (res.solved === solved) shouldBe true
        }

        "a drag leaves the original solution and the sketch untouched and is deterministic".config(
            enabled = available,
        ) {
            val r = rect(null)
            val solved = r.sketch.solve(requireFullyConstrained = false)
            val before = listOf(r.p0, r.p1, r.p2, r.p3).map { solved.point(it) }
            val countBefore = r.sketch.constraintCount
            val first = solved.drag(r.p2, 7.0, 4.0)
            val second = solved.drag(r.p2, 7.0, 4.0)
            listOf(r.p0, r.p1, r.p2, r.p3).map { solved.point(it) } shouldBe before
            r.sketch.constraintCount shouldBe countBefore
            listOf(r.p0, r.p1, r.p2, r.p3).forEach {
                first.solved.point(it) shouldBe second.solved.point(it)
            }
            (first.solved === solved) shouldBe false
            val again = r.sketch.solve(requireFullyConstrained = false)
            listOf(r.p0, r.p1, r.p2, r.p3).map { again.point(it) } shouldBe before
        }

        "chained drags compose and 50 alternating drags do not drift".config(enabled = available) {
            val r = rect(null)
            var cur: SolvedSketch = r.sketch.solve(requireFullyConstrained = false)
            cur = cur.drag(r.p2, 8.0, 6.0).solved
            cur = cur.drag(r.p2, 3.0, 3.0).solved
            cur.point(r.p1).x shouldBe (3.0 plusOrMinus tol)
            cur.point(r.p3).y shouldBe (3.0 plusOrMinus tol)
            val slide = cur.drag(r.p1, 12.0, 7.0)
            slide.status shouldBe DragStatus.CONSTRAINED
            cur = slide.solved
            cur.point(r.p1).x shouldBe (12.0 plusOrMinus tol)
            cur.point(r.p1).y shouldBe (0.0 plusOrMinus tol)
            cur.point(r.p2).x shouldBe (12.0 plusOrMinus tol)
            cur.point(r.p2).y shouldBe (3.0 plusOrMinus tol)
            repeat(50) { i ->
                val target = if (i % 2 == 0) 10.0 to 10.0 else 4.0 to 2.0
                cur = cur.drag(r.p2, target.first, target.second).solved
            }
            cur.point(r.p2).x shouldBe (4.0 plusOrMinus 1e-6)
            cur.point(r.p2).y shouldBe (2.0 plusOrMinus 1e-6)
            cur.point(r.p1).y shouldBe (0.0 plusOrMinus 1e-6)
            cur.point(r.p3).x shouldBe (0.0 plusOrMinus 1e-6)
        }

        "a sketch with remaining freedom reports the recomputed degrees of freedom".config(enabled = available) {
            val r = rect(10.0)
            val solved = r.sketch.solve(requireFullyConstrained = false)
            val res = solved.drag(r.p2, 10.0, 8.0)
            res.status shouldBe DragStatus.CONSTRAINED
            res.solved.degreesOfFreedom shouldBe solved.degreesOfFreedom
            res.solved.degreesOfFreedom shouldBe 1
        }

        "a point with a coordinate constraint keeps that coordinate".config(enabled = available) {
            lateinit var p: SketchPointRef
            val solved =
                sketch {
                    p = point(4.0, 1.0)
                    coordinateX(p, 4.0)
                }.solve(requireFullyConstrained = false)
            val res = solved.drag(p, 9.0, 3.0)
            res.status shouldBe DragStatus.CONSTRAINED
            res.solved.point(p).x shouldBe (4.0 plusOrMinus tol)
            res.solved.point(p).y shouldBe (3.0 plusOrMinus tol)
        }

        "a free point accepts targets at the coordinate limit and rejects non-finite ones".config(enabled = available) {
            lateinit var p: SketchPointRef
            val solved =
                sketch {
                    p = point(1.0, 1.0)
                    val q = point(3.0, 1.0, fixed = true)
                    horizontal(p, q)
                }.solve(requireFullyConstrained = false)
            val far = solved.drag(p, 1e7, 1e7)
            far.status shouldBe DragStatus.CONSTRAINED
            far.solved.point(p).x shouldBe (1e7 plusOrMinus 1e-3)
            shouldThrow<SketchException> { solved.drag(p, Double.NaN, 0.0) }.kind shouldBe SketchErrorKind.INVALID_INPUT
            shouldThrow<SketchException> { solved.drag(p, 0.0, 1e7 + 1) }.kind shouldBe SketchErrorKind.INVALID_INPUT
        }

        "a large sketch is dragged within the iteration cap".config(enabled = available) {
            lateinit var tip: SketchPointRef
            val s =
                sketch {
                    // A chain of 60 points: each link horizontal, the first fixed; the last one is dragged.
                    var prev = point(0.0, 0.0, fixed = true)
                    for (i in 1..59) {
                        val next = point(i.toDouble(), 0.0)
                        horizontal(prev, next)
                        prev = next
                    }
                    tip = prev
                }
            val solved = s.solve(requireFullyConstrained = false)
            val started = System.nanoTime()
            val res = solved.drag(tip, 70.0, 1.0)
            val seconds = (System.nanoTime() - started) / 1e9
            res.status shouldNotBe DragStatus.BLOCKED
            seconds shouldBeLessThan 30.0
        }

        "sketch solve fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<SketchSolverUnavailableException> {
                val (s, _) = circleSlider()
                // The sketch is under-constrained on purpose: the solver itself must report the
                // missing bridge, not the up-front degrees-of-freedom check.
                s.solve(requireFullyConstrained = false)
            }
        }
    })
