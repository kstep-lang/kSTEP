@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.pick.SectionFrame
import dev.kstep.desktop.pick.SectionMachine
import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionSolids
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.TestScenes
import dev.kstep.desktop.pick.sectionScene
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private fun SceneClock.described(text: String): SemanticsNode =
    nodes().first { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true }

private fun SemanticsNode.state(): String? = config.getOrNull(SemanticsProperties.StateDescription)

/** Waits for the background computation without a fixed sleep. */
private fun SceneClock.until(condition: () -> Boolean) {
    val end = System.nanoTime() + 20_000_000_000L
    while (!condition()) {
        check(System.nanoTime() < end) { "timed out" }
        Thread.sleep(5)
        Snapshot.sendApplyNotifications()
        frame()
    }
}

private fun withScene(
    content: @androidx.compose.runtime.Composable () -> Unit,
    block: (SceneClock) -> Unit,
) {
    val scene = ImageComposeScene(width = 300, height = 60, density = Density(1f))
    try {
        scene.setContent { MaterialTheme { content() } }
        val clock = SceneClock(scene)
        clock.frame()
        block(clock)
    } finally {
        scene.close()
    }
}

class SectionSceneTest :
    StringSpec({
        "controls name their state, the flip button is large enough and disabled ones say why".config(
            timeout = 60.seconds,
        ) {
            var state by mutableStateOf(SectionState(SectionMode.X, 40.0))
            var reason by mutableStateOf<String?>(null)
            withScene({
                SectionControls(state, reason, {}, {}, {}, { state = SectionMachine.flipped(state) })
            }) { clock ->
                clock.described("Section mode").state() shouldBe "Cut X"
                clock.described("Section position").state() shouldBe "X 40 %"
                val flip = clock.described("Flip section side")
                flip.state() shouldBe "keeps below"
                flip.size.width.toFloat() shouldBeGreaterThanOrEqual 24f
                flip.size.height.toFloat() shouldBeGreaterThanOrEqual 24f
                state = SectionState(SectionMode.Box, boxMinPercent = doubleArrayOf(0.0, 25.0, 25.0))
                Snapshot.sendApplyNotifications()
                clock.frame()
                clock.described("Box size").state() shouldBe "Custom box"
                clock.described("Flip section side").state() shouldBe "A section box keeps its inside"
                reason = "No geometry shown"
                Snapshot.sendApplyNotifications()
                clock.frame()
                val mode = clock.described("Section mode")
                mode.state() shouldBe "No geometry shown"
                (mode.config.getOrNull(SemanticsProperties.Disabled) != null) shouldBe true
            }
        }

        "arrow keys move by 1 percent, page keys by 10".config(timeout = 60.seconds) {
            var state by mutableStateOf(SectionState(SectionMode.Y, 50.0))
            withScene({
                SectionSlider(state, true, { state = state.copy(positionPercent = it) }, {})
            }) { clock ->
                val slider = clock.described("Section position")
                slider.config
                    .getOrNull(SemanticsActions.RequestFocus)
                    ?.action
                    ?.invoke()
                clock.advance(100)

                fun press(key: Key) {
                    clock.pressKey(key)
                    Snapshot.sendApplyNotifications()
                    clock.frame()
                }
                press(Key.DirectionRight)
                state.positionPercent shouldBe 51.0
                press(Key.DirectionLeft)
                press(Key.DirectionLeft)
                state.positionPercent shouldBe 49.0
                press(Key.PageUp)
                state.positionPercent shouldBe 59.0
                press(Key.PageDown)
                press(Key.PageDown)
                state.positionPercent shouldBe 39.0
            }
        }

        "the cut is computed off the composition, the newest setting wins and another file starts off".config(
            timeout = 60.seconds,
        ) {
            val (mesh, parts) = TestScenes.scene(SectionSolids.cube())
            val frame = SectionFrame.of(mesh.mesh, parts)!!
            val calls = AtomicInteger()
            val cancelled = AtomicInteger()
            var state by mutableStateOf(SectionState.OFF)
            var unrelated by mutableStateOf(0)
            var openCount by mutableStateOf(1)
            var run: SectionRun? = null
            var held = SectionState.OFF
            var write: (SectionState) -> Unit = {}
            val computation: SectionComputation = { m, p, f, s, h, check ->
                calls.incrementAndGet()
                // the first setting stays busy until it is cancelled
                if (s.positionPercent == 10.0) {
                    try {
                        while (true) {
                            check()
                            Thread.sleep(2)
                        }
                    } finally {
                        cancelled.incrementAndGet()
                    }
                }
                sectionScene(m, p, f, s, h, check)
            }
            withScene({
                val holder = rememberSectionState(openCount)
                held = holder.value
                write = { holder.value = it }
                unrelated.toString()
                run = rememberSectionResult(mesh, parts, frame, state, null, computation)
            }) { clock ->
                run!!.result shouldBe null
                run!!.computing shouldBe false

                fun set(next: SectionState) {
                    state = next
                    Snapshot.sendApplyNotifications()
                    clock.frame()
                }
                set(SectionState(SectionMode.X, 10.0))
                clock.until { calls.get() == 1 }
                run!!.computing shouldBe true
                run!!.result shouldBe null
                set(SectionState(SectionMode.X, 40.0))
                clock.until { run!!.computing.not() && cancelled.get() == 1 }
                run!!
                    .result!!
                    .pickParts!!
                    .parts[0]
                    .bboxMax[0] shouldBe 4.0
                unrelated++
                Snapshot.sendApplyNotifications()
                clock.frame()
                calls.get() shouldBe 2

                write(SectionState(SectionMode.Z))
                Snapshot.sendApplyNotifications()
                clock.frame()
                held.mode shouldBe SectionMode.Z
                openCount = 2
                Snapshot.sendApplyNotifications()
                clock.frame()
                held shouldBe SectionState.OFF
                set(SectionState.OFF)
                run!!.result shouldBe null
            }
        }
    })
