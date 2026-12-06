package dev.kstep.desktop.feature

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.ScaleFeature
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

/** Named after OCCT on purpose: CI's skip guard (`TEST-*Occt*.xml`) then covers it. */
class FeatureRebuildAdapterOcctTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "an empty sequence never calls the kernel" {
            rebuildOutcome(FeatureSequence(emptyList())) shouldBe RebuildOutcome.Success
        }

        "a structurally invalid sequence yields a failed outcome instead of throwing" {
            val seq = FeatureSequence(listOf(ScaleFeature(0, 2.0)))
            rebuildOutcome(seq).shouldBeInstanceOf<RebuildOutcome.Failed>()
        }

        "a valid box with a fillet rebuilds".config(enabled = available, timeout = 60.seconds) {
            val seq = FeatureSequence(listOf(BoxFeature(20.0, 20.0, 20.0), FilletFeature(0, listOf(0), 2.0)))
            rebuildOutcome(seq) shouldBe RebuildOutcome.Success
        }

        "a fillet radius that is too large fails at the fillet".config(enabled = available, timeout = 60.seconds) {
            val seq = FeatureSequence(listOf(BoxFeature(10.0, 10.0, 10.0), FilletFeature(0, listOf(0), 500.0)))
            val failed = rebuildOutcome(seq).shouldBeInstanceOf<RebuildOutcome.Failed>()
            failed.featureIndex shouldBe 1
            failed.message.isNotEmpty() shouldBe true
            (failed.message.length <= 200) shouldBe true
        }

        "fails predictably when the native bridge is unavailable".config(enabled = !available) {
            val seq = FeatureSequence(listOf(BoxFeature(1.0, 1.0, 1.0)))
            rebuildOutcome(seq).shouldBeInstanceOf<RebuildOutcome.Unavailable>()
        }
    })
