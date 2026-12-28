package dev.kstep.desktop.pick

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

private const val MS = 1_000_000L
private const val SECOND = 1_000_000_000L

/** The pure part of playing a motion (ADR-0227): time, ends, rest and stops. The range is 0 to 250 mm in 5 s. */
class MotionPlayTest :
    StringSpec({
        val axis = MotionScenes.linearAxis()

        // frames at [hz] from the start position until exactly [until]
        fun run(
            hz: Int,
            until: Long,
        ): MotionPlayPhase {
            var phase = playStep(axis, playStart(axis, null, true), 0L)
            var frame = 1L
            while (frame * SECOND / hz < until) {
                phase = playStep(axis, phase, frame * SECOND / hz)
                frame++
            }
            return playStep(axis, phase, until)
        }

        // one frame of 100 ms after the other
        fun after(
            phase: MotionPlayPhase,
            millis: Long,
        ): MotionPlayPhase {
            var next = phase
            var left = millis
            while (left > 0) {
                val step = minOf(left, 100L)
                next = playStep(axis, next, next.lastNanos!! + step * MS)
                left -= step
            }
            return next
        }

        "the same time gives the same position at 30, 60 and 144 Hz".config(timeout = 60.seconds) {
            for (until in listOf(1_234L, 5_100L, 5_400L, 7_300L, 12_345L, 30_000L)) {
                val reference = run(30, until * MS)
                for (hz in listOf(60, 144)) {
                    val other = run(hz, until * MS)
                    other.x shouldBe (reference.x plusOrMinus 0.01)
                    other.forward shouldBe reference.forward
                }
            }
        }

        "it rests 400 ms at both ends and turns".config(timeout = 60.seconds) {
            var phase = playStep(axis, playStart(axis, null, true), 0L)
            phase = after(phase, 2_500)
            phase.x shouldBe (125.0 plusOrMinus 1e-6)
            phase = after(phase, 2_500)
            phase.x shouldBe (250.0 plusOrMinus 1e-6)
            phase = after(phase, 399)
            phase.x shouldBe 250.0
            phase.forward shouldBe false
            phase = after(phase, 101)
            phase.x shouldBe (245.0 plusOrMinus 1e-3)
            phase = after(phase, 4_900)
            phase.x shouldBe (0.0 plusOrMinus 1e-3)
            phase = after(phase, 399)
            phase.x shouldBe (0.0 plusOrMinus 1e-3)
            phase.forward shouldBe true
            phase = after(phase, 101)
            phase.x shouldBe (5.0 plusOrMinus 1e-3)
        }

        "a start at an end leads away from it without resting".config(timeout = 60.seconds) {
            playStart(axis, 250.0, true) shouldBe MotionPlayPhase(250.0, false)
            playStart(axis, null, false) shouldBe MotionPlayPhase(0.0, true)
            playStart(axis, 100.0, false) shouldBe MotionPlayPhase(100.0, false)
            playStart(axis, 999.0, true) shouldBe MotionPlayPhase(250.0, false)
            val moved = after(playStep(axis, playStart(axis, 250.0, true), 0L), 100)
            moved.x shouldBe (245.0 plusOrMinus 1e-6)
        }

        "the first frame only sets the time base, a jump is limited, time never runs back".config(
            timeout = 60.seconds,
        ) {
            val first = playStep(axis, playStart(axis, null, true), 77 * SECOND)
            first.x shouldBe 0.0
            first.lastNanos shouldBe 77 * SECOND
            playStep(axis, first, 100 * SECOND).x shouldBe (5.0 plusOrMinus 1e-6)
            playStep(axis, first, 10 * SECOND).x shouldBe 0.0
        }

        "the value is a stop, null at the start position".config(timeout = 60.seconds) {
            playValue(axis, 0.0).shouldBeNull()
            playValue(axis, 24.0).shouldBeNull()
            playValue(axis, 26.0) shouldBe 50.0
            playValue(axis, 250.0) shouldBe 250.0
            val two = MotionScenes.linearAxis(values = listOf(0.0, 20.0))
            playValue(two, 9.0).shouldBeNull()
            playValue(two, 11.0) shouldBe 20.0
            val through = MotionScenes.linearAxis(values = listOf(-50.0, 0.0, 50.0))
            playValue(through, -40.0) shouldBe -50.0
            playValue(through, 1.0).shouldBeNull()
            playValue(through, 40.0) shouldBe 50.0
        }

        "a range of length zero does not move and gives no NaN".config(timeout = 60.seconds) {
            val none = MotionScenes.linearAxis(values = listOf(0.0))
            var phase = playStart(none, null, true)
            phase = playStep(none, phase, 0L)
            phase = playStep(none, phase, SECOND)
            phase.x shouldBe 0.0
            playValue(none, phase.x).shouldBeNull()
        }
    })
