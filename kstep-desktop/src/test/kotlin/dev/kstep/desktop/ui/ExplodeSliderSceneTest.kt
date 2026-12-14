package dev.kstep.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Density
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

private const val WIDTH = 100
private const val HEIGHT = 40

/** The exploded view slider composed headlessly: look, mouse, keyboard and the lifetime of its value. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ExplodeSliderSceneTest :
    StringSpec({
        fun draw(enabled: Boolean): List<List<Color>> {
            val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f))
            try {
                scene.setContent {
                    MaterialTheme {
                        Box(Modifier.fillMaxSize().background(Color.White), Alignment.Center) {
                            ExplodeSlider(step = 5, enabled = enabled, onStep = {})
                        }
                    }
                }
                scene.render()
                val pixels = scene.render(400_000_000).toComposeImageBitmap().toPixelMap()
                return List(WIDTH) { x -> List(HEIGHT) { y -> pixels[x, y] } }
            } finally {
                scene.close()
            }
        }

        listOf(true, false).forEach { enabled ->
            "no tick dots and a centred handle (enabled=$enabled)".config(timeout = 60.seconds) {
                val columns = draw(enabled)
                columns.map { it[20] }.zipWithNext().count { (a, b) -> a != b } shouldBeInRange 2..12
                val heights =
                    columns.indices
                        .associateWith { x -> (0 until HEIGHT).filter { columns[x][it] != Color.White } }
                        .filterValues { it.isNotEmpty() }
                val handle = heights.values.maxBy { it.size }
                val track = heights.getValue(heights.keys.max() - 5)
                handle.size shouldBeGreaterThanOrEqual 10
                abs((handle.first() + handle.last()) - (track.first() + track.last())) shouldBeLessThanOrEqual 1
            }
        }

        "a disabled slider is drawn differently".config(timeout = 60.seconds) {
            (draw(true) == draw(false)) shouldBe false
        }

        listOf(true, false).forEach { enabled ->
            "a press sets the step only when enabled (enabled=$enabled)".config(timeout = 60.seconds) {
                val steps = mutableListOf<Int>()
                val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f))
                try {
                    scene.setContent {
                        MaterialTheme {
                            Box(Modifier.fillMaxSize(), Alignment.Center) {
                                ExplodeSlider(step = 0, enabled = enabled, onStep = { steps += it })
                            }
                        }
                    }
                    scene.render()
                    // the track spans x 10..90: 74 is at about 80 %
                    scene.sendPointerEvent(PointerEventType.Press, Offset(74f, 20f))
                    scene.render(100_000_000)
                    scene.sendPointerEvent(PointerEventType.Release, Offset(74f, 20f))
                    scene.render(400_000_000)
                    if (enabled) {
                        steps.last() shouldBeInRange 14..18
                    } else {
                        steps.shouldBeEmpty()
                    }
                } finally {
                    scene.close()
                }
            }
        }

        "arrows move by one step, Home and End jump to the ends".config(timeout = 60.seconds) {
            var step by mutableStateOf(8)
            var focus: FocusManager? = null
            val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f))
            try {
                scene.setContent {
                    MaterialTheme {
                        focus = LocalFocusManager.current
                        ExplodeSlider(step = step, enabled = true, onStep = { step = it })
                    }
                }
                val clock = SceneClock(scene)
                clock.frame()
                focus!!.moveFocus(FocusDirection.Next)
                clock.frame()

                fun press(key: Key) {
                    scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                    clock.frame()
                    scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                    clock.frame()
                }
                press(Key.DirectionRight)
                step shouldBe 9
                press(Key.DirectionLeft)
                press(Key.DirectionLeft)
                step shouldBe 7
                press(Key.MoveHome)
                step shouldBe 0
                press(Key.MoveEnd)
                step shouldBe 20
            } finally {
                scene.close()
            }
        }

        "the step survives recomposition and is 0 for another file".config(timeout = 60.seconds) {
            var openCount by mutableStateOf(1)
            var unrelated by mutableStateOf(0)
            var seen = -1
            var write: (Int) -> Unit = {}
            val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f))
            try {
                scene.setContent {
                    val state = rememberExplodeStep(openCount)
                    unrelated.toString()
                    seen = state.value
                    write = { state.value = it }
                }
                val clock = SceneClock(scene)
                clock.frame()
                write(8)
                // state written outside composition: deliver it before the frame, not whenever the dispatcher runs
                Snapshot.sendApplyNotifications()
                clock.frame()
                unrelated++
                Snapshot.sendApplyNotifications()
                clock.frame()
                seen shouldBe 8
                openCount = 2
                Snapshot.sendApplyNotifications()
                clock.frame()
                seen shouldBe 0
            } finally {
                scene.close()
            }
        }
    })
