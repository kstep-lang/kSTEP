package dev.kstep.geometry.drawing

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class SectionLoopsDecodeTest :
    StringSpec({
        val square = doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0)

        "empty payload" {
            decodeSectionLoops(doubleArrayOf(0.0)) shouldBe emptyList()
        }

        "one face with an outer loop and a hole" {
            val raw = doubleArrayOf(1.0, 2.0, 4.0, *square, 3.0, 0.2, 0.2, 0.4, 0.2, 0.3, 0.4)
            val faces = decodeSectionLoops(raw)
            faces.size shouldBe 1
            faces[0].loops.map { it.size / 2 } shouldBe listOf(4, 3)
        }

        "rejects malformed payloads" {
            val bad =
                listOf(
                    doubleArrayOf(),
                    doubleArrayOf(1.0),
                    doubleArrayOf(1.0, 1.0, 4.0, 0.0, 0.0),
                    doubleArrayOf(Double.NaN),
                    doubleArrayOf(-1.0),
                    doubleArrayOf(0.5),
                    doubleArrayOf(1.0, 1.0, 2.0, 0.0, 0.0, 1.0, 1.0),
                    doubleArrayOf(1.0, 0.0),
                    doubleArrayOf(1.0, 1.0, 4.0, *square, 9.0),
                    doubleArrayOf(1.0, 1.0, 4.0, 0.0, 0.0, 1.0, 0.0, Double.POSITIVE_INFINITY, 1.0, 0.0, 1.0),
                    doubleArrayOf(2_000.0),
                    doubleArrayOf(1.0, 1.0, 1e9),
                )
            for (b in bad) shouldThrow<IllegalStateException> { decodeSectionLoops(b) }
        }

        "point cap is enforced over all loops" {
            val n = DrawingLimits.MAX_SECTION_LOOP_POINTS / 2 + 1
            val loop = DoubleArray(n * 2) { it.toDouble() }
            val raw = doubleArrayOf(1.0, 2.0, n.toDouble(), *loop, n.toDouble(), *loop)
            shouldThrow<IllegalStateException> { decodeSectionLoops(raw) }
        }
    })
