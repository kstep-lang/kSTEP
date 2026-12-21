package dev.kstep.geometry

import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.geometry.drawing.decodeHiddenLineViews
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** ADR-0166: the decoder of `nativeHiddenLineViews`' layout, against hand-built arrays (no OCCT). */
class HiddenLineDecodeTest :
    StringSpec({
        val front = listOf(ViewDirection.FRONT)

        // 1 view, 2 polylines: visible (2 pts), hidden (3 pts)
        val valid =
            doubleArrayOf(1.0, 2.0, 0.0, 2.0, 0.0, 0.0, 10.0, 0.0, 1.0, 3.0, 1.0, 1.0, 2.0, 2.0, 3.0, 3.0)

        "a well-formed payload decodes" {
            val view = decodeHiddenLineViews(valid, front).single()
            view.polylines.size shouldBe 2
            view.polylines[0].kind shouldBe LineKind.VISIBLE
            view.polylines[1].kind shouldBe LineKind.HIDDEN
            view.polylines[1].pointCount shouldBe 3
            view.visibleCount shouldBe 1
            view.hiddenCount shouldBe 1
            view.maxX shouldBe 10.0
            view.minY shouldBe 0.0
        }

        "a view without lines is empty, not an error" {
            decodeHiddenLineViews(doubleArrayOf(1.0, 0.0), front).single().isEmpty shouldBe true
        }

        "truncated and over-long payloads are rejected" {
            shouldThrow<IllegalStateException> { decodeHiddenLineViews(valid.copyOf(valid.size - 1), front) }
            shouldThrow<IllegalStateException> { decodeHiddenLineViews(valid + 5.0, front) }
            shouldThrow<IllegalStateException> { decodeHiddenLineViews(DoubleArray(0), front) }
        }

        "the view count must match the request" {
            shouldThrow<IllegalStateException> {
                decodeHiddenLineViews(
                    valid,
                    listOf(ViewDirection.FRONT, ViewDirection.TOP),
                )
            }
        }

        "negative, fractional or non-finite counts are rejected" {
            fun with(
                index: Int,
                value: Double,
            ) = valid.copyOf().also { it[index] = value }
            for (bad in listOf(-1.0, 1.5, Double.NaN, Double.POSITIVE_INFINITY)) {
                shouldThrow<IllegalStateException> { decodeHiddenLineViews(with(1, bad), front) }
                shouldThrow<IllegalStateException> { decodeHiddenLineViews(with(3, bad), front) }
            }
            shouldThrow<IllegalStateException> { decodeHiddenLineViews(with(2, 2.0), front) }
        }

        "a polyline with fewer than two points is rejected" {
            val bad = doubleArrayOf(1.0, 1.0, 0.0, 1.0, 5.0, 5.0)
            shouldThrow<IllegalStateException> { decodeHiddenLineViews(bad, front) }
        }

        "NaN and infinite coordinates are rejected" {
            for (bad in listOf(Double.NaN, Double.NEGATIVE_INFINITY)) {
                val raw = valid.copyOf().also { it[6] = bad }
                shouldThrow<IllegalStateException> { decodeHiddenLineViews(raw, front) }
            }
        }
    })
