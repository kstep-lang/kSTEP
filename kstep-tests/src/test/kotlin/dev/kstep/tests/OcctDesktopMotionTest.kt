package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.RenderFormat
import dev.kstep.shape.kinematics.JointPosition
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

/** The precomputed motion of the desktop preview on the linear axis of ADR-0218, with real geometry (ADR-0225). */
class OcctDesktopMotionTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val workDir = Files.createTempDirectory("kstep-desktop-motion").toFile().canonicalFile
        val text = OcctDesktopMotionTest::class.java.getResource("/linear-axis.kstep.kts")!!.readText()
        val script = File(workDir, "axis.kstep.kts").apply { writeText(text) }

        afterSpec { workDir.deleteRecursively() }

        fun rendered(
            includeMotion: Boolean,
            at: JointPosition? = null,
        ): PreviewOutcome.Rendered =
            PreviewRenderer
                .render(
                    PreviewRequest(
                        PreviewSource.ScriptFile(script),
                        RenderFormat.GLB,
                        at = at,
                        includeMotion = includeMotion,
                    ),
                ).shouldBeInstanceOf<PreviewOutcome.Rendered>()

        "only asked for, and only in the start position".config(enabled = available, timeout = 180.seconds) {
            rendered(false).motion.shouldBeNull()
            rendered(true, JointPosition("slide", 10.0)).motion.shouldBeNull()
        }

        "the carriage goes along X, the spindle turns, bed and stop stay".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            val outcome = rendered(true)
            val parts = outcome.parts!!
            val motion = outcome.motion.shouldNotBeNull()
            val freedom = motion.freedoms.single()
            freedom.joint shouldBe "slide"
            freedom.partGroup.size shouldBe parts.size
            freedom.partGroup.count { it == -1 } shouldBe 2
            val carriage =
                parts.indexOfFirst {
                    val m = it.placement.rowMajor3x4()
                    abs(m[7] - 10.0) < 1e-9 && abs(m[11] - 21.0) < 1e-9
                }
            val stop = freedom.stops.single { it.v == 1.0 }
            val end = freedom.stops.last()
            end.v shouldBe 250.0
            val moved = end.matrices[freedom.partGroup[carriage]]
            moved.toList().forEachIndexed { i, value ->
                val expected =
                    if (i == 3) {
                        250.0
                    } else if (i % 5 == 0) {
                        1.0
                    } else {
                        0.0
                    }
                value shouldBe (expected plusOrMinus 1e-9)
            }
            freedom.joints.single { it.id == "spindle" }.perUnit shouldBe (-72.0 plusOrMinus 1e-9)
            val turning = (0 until freedom.groups).single { it != freedom.partGroup[carriage] }
            val angle = Math.toRadians(-72.0)
            val turned = stop.matrices[turning]
            turned[0] shouldBe (1.0 plusOrMinus 1e-9)
            turned[5] shouldBe (cos(angle) plusOrMinus 1e-9)
            turned[9] shouldBe (sin(angle) plusOrMinus 1e-9)
        }
    })
