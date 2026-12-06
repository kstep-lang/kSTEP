package dev.kstep.sketch

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** Validation and native-free paths of [SolvedSketch.drag]; the solver itself is covered in kstep-tests. */
class SketchDragValidationTest :
    StringSpec({
        class Held(
            val solved: SolvedSketch,
            val p: SketchPointRef,
        )

        /** A point pinned by both coordinates (rank 0), plus a fixed point. */
        fun held(): Held {
            lateinit var p: SketchPointRef
            val s =
                sketch {
                    p = point(1.0, 2.0)
                    coordinateX(p, 1.0)
                    coordinateY(p, 2.0)
                    point(5.0, 5.0, fixed = true)
                }
            return Held(SolvedSketch(s, doubleArrayOf(1.0, 2.0, 5.0, 5.0), 0), p)
        }

        fun kindOf(block: () -> Unit): SketchErrorKind = shouldThrow<SketchException>(block).kind

        "non-finite and oversized targets are rejected" {
            val h = held()
            listOf(
                Double.NaN to 0.0,
                0.0 to Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY to 0.0,
                1e7 + 1.0 to 0.0,
                0.0 to -1e7 - 1.0,
            ).forEach { (x, y) -> kindOf { h.solved.drag(h.p, x, y) } shouldBe SketchErrorKind.INVALID_INPUT }
        }

        "the coordinate limit itself is accepted (a held point is simply blocked)" {
            val h = held()
            h.solved.drag(h.p, 1e7, -1e7).status shouldBe DragStatus.BLOCKED
        }

        "a foreign point reference is rejected" {
            val h = held()
            lateinit var other: SketchPointRef
            sketch { other = point(0.0, 0.0) }
            kindOf { h.solved.drag(other, 0.0, 0.0) } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "a fixed point cannot be dragged" {
            lateinit var f: SketchPointRef
            val s = sketch { f = point(5.0, 5.0, fixed = true) }
            val solved = SolvedSketch(s, doubleArrayOf(5.0, 5.0), 0)
            val e = shouldThrow<SketchException> { solved.drag(f, 6.0, 6.0) }
            e.kind shouldBe SketchErrorKind.INVALID_INPUT
            e.message!!.contains("fixed") shouldBe true
        }

        "maxIterations outside the solver range is rejected" {
            val h = held()
            kindOf { h.solved.drag(h.p, 0.0, 0.0, maxIterations = 0) } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { h.solved.drag(h.p, 0.0, 0.0, maxIterations = PlaneGcsSolver.MAX_ITERATIONS + 1) } shouldBe
                SketchErrorKind.INVALID_INPUT
        }

        "a sketch at the constraint limit cannot be dragged" {
            lateinit var p: SketchPointRef
            val s =
                sketch {
                    p = point(0.0, 0.0)
                    repeat(PlaneGcsSolver.MAX_CONSTRAINTS) { coordinateX(p, 0.0) }
                }
            val solved = SolvedSketch(s, doubleArrayOf(0.0, 0.0), 0)
            kindOf { solved.drag(p, 1.0, 1.0) } shouldBe SketchErrorKind.LIMIT_EXCEEDED
        }

        "a fully held point is BLOCKED with the same instance and no solver call" {
            val h = held()
            val r = h.solved.drag(h.p, 40.0, 40.0)
            r.status shouldBe DragStatus.BLOCKED
            (r.solved === h.solved) shouldBe true
            r.achieved.x shouldBe 1.0
            r.achieved.y shouldBe 2.0
            r.requested.x shouldBe 40.0
        }

        "a drag that needs the solver fails predictably without the native bridge, else succeeds" {
            lateinit var p: SketchPointRef
            val s = sketch { p = point(1.0, 1.0) }
            val solved = SolvedSketch(s, doubleArrayOf(1.0, 1.0), 2)
            val result = runCatching { solved.drag(p, 3.0, 4.0) }
            if (PlaneGcsSolver.availability() is PlaneGcsAvailability.Available) {
                result.getOrThrow().status shouldBe DragStatus.REACHED
            } else {
                result.exceptionOrNull().shouldBeInstanceOf<SketchSolverUnavailableException>()
            }
        }
    })
