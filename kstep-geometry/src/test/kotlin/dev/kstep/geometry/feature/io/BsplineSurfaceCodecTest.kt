package dev.kstep.geometry.feature.io

import dev.kstep.geometry.BsplineKnots
import dev.kstep.geometry.feature.BsplineSurfaceFeature
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Wave 8b (ADR-0182): the `bspline-surface` history record, structure only; geometry rules are the kernel's. */
class BsplineSurfaceCodecTest :
    StringSpec({
        val patch =
            BsplineSurfaceFeature(
                List(3) { i -> List(3) { j -> Point3(i.toDouble(), j.toDouble(), 0.0) } },
                2,
                2,
                List(3) { List(3) { 1.5 } },
                BsplineKnots(listOf(0.0, 1.0), listOf(3, 3)),
                null,
            )

        fun text(f: BsplineSurfaceFeature = patch) = FeatureHistoryFormat.encode(FeatureSequence(listOf(f)))

        "a patch with weights and one knot vector round-trips; absent options stay null" {
            val t = text()
            t shouldContain "\"kind\": \"bspline-surface\""
            FeatureHistoryFormat.decode(t) shouldBe FeatureSequence(listOf(patch))
            val bare = patch.copy(weights = null, uKnots = null)
            FeatureHistoryFormat.decode(text(bare)) shouldBe FeatureSequence(listOf(bare))
        }

        "an unknown key is rejected" {
            val t = text().replace("\"degreeU\"", "\"extra\": 1,\n \"degreeU\"")
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(t) }.kind shouldBe
                FeatureHistoryFormatErrorKind.UNKNOWN_FIELD
        }

        "wrong types are rejected with a path" {
            val asObject = Regex("\"controlPoints\": \\[").replace(text(), "\"controlPoints\": {\"a\": [")
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(asObject) }
            val quoted = text().replace("\"degreeU\": 2", "\"degreeU\": \"2\"")
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(quoted) }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.WRONG_TYPE
            ex.path shouldBe "/features/0/degreeU"
        }

        "a row that is a number instead of an array is rejected at its index" {
            val t = text()
            val firstRow = t.indexOf("[", t.indexOf("\"controlPoints\"") + 16)
            val bad = t.substring(0, firstRow + 1) + "7," + t.substring(firstRow + 1)
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(bad) }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.WRONG_TYPE
        }

        "an unknown key inside the knots is rejected" {
            val t = text().replace("\"multiplicities\"", "\"mult\"")
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(t) }
        }
    })
