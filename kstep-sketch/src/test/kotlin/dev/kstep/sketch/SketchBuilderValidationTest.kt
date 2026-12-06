package dev.kstep.sketch

import dev.kstep.constraints.PlaneGcsSolver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun kindOf(block: () -> Unit): SketchErrorKind = shouldThrow<SketchException> { block() }.kind

class SketchBuilderValidationTest :
    StringSpec({
        "a reference from another builder is rejected" {
            var foreign: SketchPointRef? = null
            sketch { foreign = point(0.0, 0.0) }
            kindOf {
                sketch {
                    val mine = point(1.0, 1.0)
                    line(mine, foreign!!)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(1.0, 0.0)
                    distance(a, foreign!!, 1.0)
                    horizontal(a, b)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "a foreign line reference is rejected too" {
            var foreignLine: SketchLineRef? = null
            sketch {
                foreignLine = line(point(0.0, 0.0), point(1.0, 0.0))
            }
            kindOf {
                sketch {
                    val l = line(point(0.0, 0.0), point(0.0, 1.0))
                    parallel(l, foreignLine!!)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "a point reference from another sketch is rejected by SolvedSketch.point" {
            var a: SketchPointRef? = null
            var own: SketchPointRef? = null
            sketch { a = point(1.0, 2.0) }
            val solvedB = sketch { own = point(5.0, 6.0) }.solve(requireFullyConstrained = false)
            solvedB.point(own!!).x shouldBe 5.0
            shouldThrow<SketchException> { solvedB.point(a!!) }.kind shouldBe SketchErrorKind.INVALID_INPUT
        }

        "non-finite and out-of-range coordinates are rejected" {
            kindOf { sketch { point(Double.NaN, 0.0) } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { point(0.0, Double.POSITIVE_INFINITY) } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { point(2e7, 0.0) } } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "dimensions must be finite and positive" {
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(1.0, 0.0)
                    distance(a, b, 0.0)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(1.0, 0.0)
                    distance(a, b, -3.0)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(1.0, 0.0)
                    distance(a, b, Double.NaN)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { rectangle(0.0, 0.0, 0.0, 5.0) } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { circle(point(0.0, 0.0), 0.0) } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { circle(point(0.0, 0.0), Double.NaN) } } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "point names are limited to 64 printable ASCII characters" {
            sketch { point(0.0, 0.0, name = "a".repeat(64)) }
            kindOf { sketch { point(0.0, 0.0, name = "a".repeat(65)) } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { point(0.0, 0.0, name = "bad\u0007name") } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { point(0.0, 0.0, name = "umlautä") } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { point(0.0, 0.0, name = "line\nbreak") } } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "more than 64 points are rejected with LIMIT_EXCEEDED" {
            sketch { repeat(PlaneGcsSolver.MAX_POINTS) { point(it.toDouble(), 0.0) } }
            kindOf { sketch { repeat(PlaneGcsSolver.MAX_POINTS + 1) { point(it.toDouble(), 0.0) } } } shouldBe
                SketchErrorKind.LIMIT_EXCEEDED
        }

        "more than 128 constraints are rejected with LIMIT_EXCEEDED" {
            val build: SketchBuilder.(Int) -> Unit = { n ->
                val a = point(0.0, 0.0)
                val b = point(1.0, 0.0)
                repeat(n) { horizontal(a, b) }
            }
            sketch { build(PlaneGcsSolver.MAX_CONSTRAINTS) }
            kindOf { sketch { build(PlaneGcsSolver.MAX_CONSTRAINTS + 1) } } shouldBe SketchErrorKind.LIMIT_EXCEEDED
        }

        "more than 128 segments are rejected with LIMIT_EXCEEDED" {
            kindOf {
                sketch {
                    val c = point(0.0, 0.0)
                    repeat(SketchBuilder.MAX_SEGMENTS + 1) { circle(c, 1.0) }
                }
            } shouldBe SketchErrorKind.LIMIT_EXCEEDED
        }

        "degenerate arguments are rejected" {
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    line(a, a)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    horizontal(a, a)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(1.0, 0.0)
                    arc(a, b, b, 1.0)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "an arc adds two implicit radius constraints" {
            val s =
                sketch {
                    val c = point(0.0, 0.0, fixed = true)
                    val a = point(5.0, 0.0)
                    val b = point(0.0, 5.0)
                    arc(c, a, b, 5.0)
                }
            s.constraintCount shouldBe 2
            s.pointCount shouldBe 3
        }

        "a rectangle with a fixed corner has 4 points, 6 constraints and no freedom" {
            val s = sketch { rectangle(0.0, 0.0, 40.0, 20.0) }
            s.pointCount shouldBe 4
            s.constraintCount shouldBe 6
            val analysis = s.analyzeStart()
            analysis.degreesOfFreedom shouldBe 0
            analysis.redundantConstraints shouldBe emptyList()
        }

        "a rectangle with a free corner keeps two translational degrees of freedom" {
            val analysis = sketch { rectangle(0.0, 0.0, 40.0, 20.0, fixCorner = false) }.analyzeStart()
            analysis.degreesOfFreedom shouldBe 2
        }

        "offset adds a construction point only when both offsets are non-zero" {
            fun count(
                dx: Double,
                dy: Double,
            ): Int =
                sketch {
                    val from = point(0.0, 0.0, fixed = true)
                    val to = point(dx, dy)
                    offset(from, to, dx, dy)
                }.pointCount
            count(5.0, 3.0) shouldBe 3
            count(5.0, 0.0) shouldBe 2
            count(0.0, 3.0) shouldBe 2
            count(0.0, 0.0) shouldBe 2
        }

        "offset fully constrains its target point (no redundancy)" {
            for ((dx, dy) in listOf(5.0 to 3.0, 5.0 to 0.0, 0.0 to 3.0, -5.0 to -3.0, 0.0 to 0.0)) {
                val analysis =
                    sketch {
                        val from = point(0.0, 0.0, fixed = true)
                        val to = point(dx, dy)
                        offset(from, to, dx, dy)
                    }.analyzeStart()
                analysis.degreesOfFreedom shouldBe 0
                analysis.redundantConstraints shouldBe emptyList()
            }
        }

        "constraints between two distinct fixed points solve without a free point" {
            val s =
                sketch {
                    val a = point(0.0, 0.0, fixed = true)
                    val b = point(3.0, 4.0, fixed = true)
                    line(a, b)
                }
            s.solve().degreesOfFreedom shouldBe 0
        }

        "the exception message of a limit error names the limit" {
            shouldThrow<SketchException> { sketch { repeat(65) { point(0.0, 0.0) } } }.message!! shouldContain "64"
        }

        "angle(a, b) and coordinate constraints validate their input" {
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    angle(a, a, 10.0)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val a = point(1.0, 1.0)
                    val b = point(1.0, 1.0)
                    angle(a, b, 10.0)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            for (bad in listOf(Double.NaN, 180.0001, -180.0, Double.POSITIVE_INFINITY)) {
                kindOf {
                    sketch {
                        val a = point(0.0, 0.0)
                        val b = point(1.0, 0.0)
                        angle(a, b, bad)
                    }
                } shouldBe SketchErrorKind.INVALID_INPUT
            }
            // 180 is allowed
            sketch {
                val a = point(0.0, 0.0)
                val b = point(1.0, 0.0)
                angle(a, b, 180.0)
            }
            for (bad in listOf(Double.NaN, 1e7 + 1, Double.NEGATIVE_INFINITY)) {
                kindOf { sketch { coordinateX(point(0.0, 0.0), bad) } } shouldBe SketchErrorKind.INVALID_INPUT
                kindOf { sketch { coordinateY(point(0.0, 0.0), bad) } } shouldBe SketchErrorKind.INVALID_INPUT
            }
        }

        "a foreign point in angle or coordinate constraints is rejected" {
            var foreign: SketchPointRef? = null
            sketch { foreign = point(0.0, 0.0) }
            kindOf {
                sketch {
                    val a = point(1.0, 1.0)
                    angle(a, foreign!!, 10.0)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { coordinateX(foreign!!, 1.0) } } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf { sketch { coordinateY(foreign!!, 1.0) } } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "tangentAtEnd rejects shapes without a shared end point" {
            val e =
                shouldThrow<SketchException> {
                    sketch {
                        val a = point(0.0, 0.0)
                        val b = point(10.0, 0.0)
                        val c = point(10.0, 5.0)
                        val s = point(15.0, 5.0)
                        val t = point(10.0, 10.0)
                        val l = line(a, b)
                        val arc = arc(c, s, t, 5.0)
                        tangentAtEnd(l, arc)
                    }
                }
            e.kind shouldBe SketchErrorKind.INVALID_INPUT
            e.message!! shouldContain "share no end point"
        }

        "tangentAtEnd rejects two shared end points, the same arc twice and foreign refs" {
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(10.0, 0.0)
                    val c = point(5.0, 5.0)
                    val l = line(a, b)
                    val arc = arc(c, a, b, 7.0)
                    tangentAtEnd(l, arc)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val c = point(0.0, 0.0)
                    val s = point(5.0, 0.0)
                    val t = point(0.0, 5.0)
                    val arc = arc(c, s, t, 5.0)
                    tangentAtEnd(arc, arc)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            var foreign: SketchArcRef? = null
            sketch {
                foreign = arc(point(0.0, 0.0), point(5.0, 0.0), point(0.0, 5.0), 5.0)
            }
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(10.0, 0.0)
                    tangentAtEnd(line(a, b), foreign!!)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "tangentAtEnd rejects a centre equal to a line end point and equal arc centres" {
            kindOf {
                sketch {
                    val a = point(0.0, 0.0)
                    val b = point(10.0, 0.0)
                    val e = point(10.0, 5.0)
                    val l = line(a, b)
                    // centre = a, shared end = b
                    val arc = arc(a, b, e, 10.0)
                    tangentAtEnd(l, arc)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
            kindOf {
                sketch {
                    val c = point(0.0, 0.0)
                    val p = point(5.0, 0.0)
                    val q = point(0.0, 5.0)
                    val r = point(-5.0, 0.0)
                    val a1 = arc(c, p, q, 5.0)
                    val a2 = arc(c, q, r, 5.0)
                    tangentAtEnd(a1, a2)
                }
            } shouldBe SketchErrorKind.INVALID_INPUT
        }

        "tangentAtEnd with coincident start coordinates of a line is rejected before the solver" {
            kindOf {
                sketch {
                    val a = point(10.0, 0.0)
                    val b = point(10.0, 0.0)
                    val e = point(15.0, 5.0)
                    val c = point(10.0, 5.0)
                    val l = line(a, b)
                    tangentAtEnd(l, arc(c, b, e, 5.0))
                }.solve(requireFullyConstrained = false)
            } shouldBe SketchErrorKind.INVALID_INPUT
        }
    })
