package dev.kstep.geometry

import dev.kstep.geometry.feature.EdgeMergeGuard
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.Point3
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.math.PI

/** ADR-0160: the pure "does the shared result edge reach beyond the followed edges" rule, no OCCT. */
class EdgeMergeGuardTest :
    StringSpec({
        fun edge(
            kind: EdgeKind,
            length: Double,
            start: Point3,
            end: Point3,
        ) = EdgeInfo(0, kind, length, start, end, start, null, null, null, false, false, emptyList())

        fun line(
            from: Double,
            to: Double,
            y: Double = 0.0,
        ) = edge(EdgeKind.LINE, kotlin.math.abs(to - from), Point3(from, y, 0.0), Point3(to, y, 0.0))

        fun arc(length: Double) = edge(EdgeKind.CIRCLE, length, Point3(30.0, 0.0, 0.0), Point3(-30.0, 0.0, 0.0))

        "a lengthened line is a merge" {
            EdgeMergeGuard.extendsBeyond(line(0.0, 60.0), listOf(line(0.0, 40.0))) shouldBe true
        }

        "an equally long coincident line is not, whichever way it runs" {
            EdgeMergeGuard.extendsBeyond(line(0.0, 40.0), listOf(line(0.0, 40.0))) shouldBe false
            EdgeMergeGuard.extendsBeyond(line(40.0, 0.0), listOf(line(0.0, 40.0))) shouldBe false
        }

        "a trimmed line is not" {
            EdgeMergeGuard.extendsBeyond(line(0.0, 20.0), listOf(line(0.0, 40.0))) shouldBe false
        }

        "two followed pieces that are joined are not a merge with a foreign edge" {
            EdgeMergeGuard.extendsBeyond(line(0.0, 40.0), listOf(line(0.0, 10.0), line(10.0, 40.0))) shouldBe false
        }

        "a shorter line that leaves the followed segment is a merge (end check)" {
            EdgeMergeGuard.extendsBeyond(line(20.0, 50.0), listOf(line(0.0, 40.0))) shouldBe true
            EdgeMergeGuard.extendsBeyond(line(0.0, 40.0, y = 1.0), listOf(line(0.0, 40.0))) shouldBe true
        }

        "rounding noise is tolerated" {
            EdgeMergeGuard.extendsBeyond(line(-1e-9, 40.0 + 1e-9), listOf(line(0.0, 40.0))) shouldBe false
        }

        "mixed kinds, no followed edge and a NaN length fail closed" {
            EdgeMergeGuard.extendsBeyond(line(0.0, 10.0), listOf(arc(94.0))) shouldBe true
            EdgeMergeGuard.extendsBeyond(line(0.0, 10.0), emptyList()) shouldBe true
            EdgeMergeGuard.extendsBeyond(arc(Double.NaN), listOf(arc(94.0))) shouldBe true
        }

        "two half circles joined to a full one are a merge, a coincident half circle is not" {
            EdgeMergeGuard.extendsBeyond(arc(60.0 * PI), listOf(arc(30.0 * PI))) shouldBe true
            EdgeMergeGuard.extendsBeyond(arc(30.0 * PI), listOf(arc(30.0 * PI))) shouldBe false
        }

        // Known gap (ADR-0160 "Not covered"): for curves only the length decides.
        "a trimmed arc extended by a shorter foreign piece is not detected" {
            EdgeMergeGuard.extendsBeyond(arc(80.0), listOf(arc(94.0))) shouldBe false
        }
    })
