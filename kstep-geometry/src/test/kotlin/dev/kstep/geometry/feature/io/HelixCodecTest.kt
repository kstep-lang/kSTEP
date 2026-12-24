package dev.kstep.geometry.feature.io

import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.HelixFeature
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Wave 8c (ADR-0183): the `helix` history record, structure only; geometry rules are the kernel's. */
class HelixCodecTest :
    StringSpec({
        val helix = HelixFeature(5.0, 2.0, 10.0, 1.0, 2.0, 3.0, 1.0, 0.0, 0.0, true)

        fun text(f: HelixFeature = helix) = FeatureHistoryFormat.encode(FeatureSequence(listOf(f)))

        "a helix round-trips with leftHanded true and false" {
            val t = text()
            t shouldContain "\"kind\": \"helix\""
            FeatureHistoryFormat.decode(t) shouldBe FeatureSequence(listOf(helix))
            val right = helix.copy(leftHanded = false)
            FeatureHistoryFormat.decode(text(right)) shouldBe FeatureSequence(listOf(right))
        }

        "an unknown key is rejected" {
            val t = text().replace("\"pitch\"", "\"extra\": 1,\n \"pitch\"")
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(t) }.kind shouldBe
                FeatureHistoryFormatErrorKind.UNKNOWN_FIELD
        }

        "wrong types are rejected with a path" {
            val quoted = text().replace("\"leftHanded\": true", "\"leftHanded\": \"true\"")
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(quoted) }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.WRONG_TYPE
            ex.path shouldBe "/features/0/leftHanded"
            val pitch = text().replace("\"pitch\": 2.0", "\"pitch\": \"2\"")
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(pitch) }.kind shouldBe
                FeatureHistoryFormatErrorKind.WRONG_TYPE
        }

        "a missing key is rejected with a path" {
            val t = text().replace("\"leftHanded\": true", "\"other\": true")
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(t) }
            val noPitch = Regex("\"pitch\": [0-9.]+,").replace(text(), "")
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(noPitch) }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.MISSING_FIELD
            ex.path shouldBe "/features/0/pitch"
        }
    })
