@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.model.MotionModel
import dev.kstep.desktop.pick.MotionPause
import dev.kstep.desktop.pick.MotionScenes
import dev.kstep.desktop.pick.MotionSelection
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

private const val LONG_JOINT = "a_very_long_joint_name_of_an_axis"

/** The motion bar on a real scene: forms by width, keys, semantics, targets, fixed height and focus (ADR-0225). */
class MotionBarSceneTest :
    StringSpec({
        class Bar(
            width: Int,
            value: Double? = null,
            pause: MotionPause? = null,
            model: MotionModel = MotionScenes.withRefused(),
            joint: String = "slide",
        ) {
            var barWidth by mutableStateOf(width)
            var selection by mutableStateOf(MotionSelection(joint, value))
            var paused by mutableStateOf(pause)
            var height = -1
            val canvas = FocusRequester()
            val player = MotionPlayer()
            var canvasFocused = false
            val scene = ImageComposeScene(width = 900, height = 700, density = Density(1f))
            val clock = SceneClock(scene)

            init {
                scene.setContent {
                    MaterialTheme(colorScheme = lightColorScheme()) {
                        Column {
                            Box(Modifier.size(10.dp).focusRequester(canvas).focusable())
                            Box(Modifier.width(barWidth.dp).onSizeChanged { height = it.height }) {
                                MotionBar(
                                    motion = model,
                                    selection = selection,
                                    pause = paused,
                                    remedy = { "Close AI panel" },
                                    onSelect = { selection = it },
                                    canvasFocus = canvas,
                                    player = player,
                                )
                            }
                        }
                    }
                }
                clock.advance(500)
            }

            fun described(description: String): SemanticsNode? =
                clock.nodes().firstOrNull {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true
                }

            val slider get() = described("Motion of joint slide")
            val reset get() = described("Reset motion to start position")

            fun focus(node: SemanticsNode) {
                node.config
                    .getOrNull(SemanticsActions.RequestFocus)
                    .shouldNotBeNull()
                    .action!!
                    .invoke()
                clock.advance(200)
            }

            fun focused(node: SemanticsNode?) = node?.config?.getOrNull(SemanticsProperties.Focused) == true

            fun state() = slider!!.config[SemanticsProperties.StateDescription]

            fun overflow(): List<String> =
                clock.nodes().mapNotNull { node ->
                    val action =
                        node.config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return@mapNotNull null
                    val results = mutableListOf<TextLayoutResult>()
                    action.action!!.invoke(results)
                    val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    // not hasVisualOverflow: it is true for any one line text whose width was rounded down
                    text.takeIf {
                        results.any { r ->
                            r.didOverflowHeight || (0 until r.lineCount).any { r.isLineEllipsized(it) }
                        }
                    }
                }
        }

        "the form follows the width: nothing, compact, full".config(timeout = 90.seconds) {
            for (width in listOf(0, 95)) {
                val bar = Bar(width)
                bar.height shouldBe 0
                bar.reset.shouldBeNull()
                bar.scene.close()
            }
            for (width in listOf(96, 239)) {
                val bar = Bar(width)
                bar.slider.shouldBeNull()
                bar.reset.shouldNotBeNull()
                bar.clock.nodeWithText("Close AI panel").shouldNotBeNull()
                bar.scene.close()
            }
            val bar = Bar(240)
            bar.slider.shouldNotBeNull()
            bar.reset.shouldNotBeNull()
            bar.scene.close()
        }

        "keys move over the stops, Home and End reach the ends".config(timeout = 90.seconds) {
            val bar = Bar(320)
            bar.focus(bar.slider!!)
            bar.clock.pressKey(Key.DirectionRight)
            bar.selection.value shouldBe 50.0
            bar.clock.pressKey(Key.MoveEnd)
            bar.selection.value shouldBe 250.0
            bar.clock.pressKey(Key.PageDown)
            bar.selection.value shouldBe null
            bar.clock.pressKey(Key.PageUp)
            bar.selection.value shouldBe 250.0
            bar.clock.pressKey(Key.MoveHome)
            bar.selection.value shouldBe null
            bar.scene.close()
        }

        "slider and Reset say what they are, also when locked".config(timeout = 90.seconds) {
            val bar = Bar(320)
            bar.state() shouldBe "Start position, 0 mm, range 0 to 250 mm"
            bar.reset!!
                .config
                .getOrNull(SemanticsProperties.Disabled)
                .shouldNotBeNull()
            bar.selection = MotionSelection("slide", 50.0)
            bar.clock.advance(300)
            bar.state() shouldBe "50 mm, range 0 to 250 mm, spindle −3600 degrees"
            bar.paused = MotionPause.SECTION
            bar.clock.advance(300)
            bar.state() shouldBe
                "50 mm, range 0 to 250 mm, spindle −3600 degrees, ${MotionPause.SECTION.reason}"
            bar.slider!!
                .config
                .getOrNull(SemanticsProperties.Disabled)
                .shouldNotBeNull()
            bar.reset!!
                .config
                .getOrNull(SemanticsProperties.Disabled)
                .shouldBeNull()
            bar.clock.nodeWithText("Paused · start position shown").shouldNotBeNull()
            bar.scene.close()
        }

        "targets are large enough and the height stays over stops and lock".config(timeout = 90.seconds) {
            for (width in listOf(160, 240, 320, 640)) {
                val bar = Bar(width, value = 50.0)
                val reset = bar.reset.shouldNotBeNull()
                reset.size.height shouldBeGreaterThanOrEqual 32
                reset.size.width shouldBeGreaterThanOrEqual 24
                bar.slider?.let { it.size.height shouldBeGreaterThanOrEqual 32 }
                val height = bar.height
                height shouldBeLessThan 420
                for (value in listOf(null, 200.0, 250.0)) {
                    bar.selection = MotionSelection("slide", value)
                    bar.clock.advance(300)
                    bar.height shouldBe height
                }
                bar.paused = MotionPause.EXPLODED
                bar.clock.advance(300)
                if (width >= 240) bar.height shouldBe height
                bar.scene.close()
            }
        }

        "no text of the full bar is cut at 240 dp".config(timeout = 90.seconds) {
            val bar = Bar(240, value = 250.0)
            bar.overflow() shouldBe emptyList()
            bar.paused = MotionPause.SECTION
            bar.clock.advance(300)
            bar.overflow() shouldBe emptyList()
            bar.scene.close()
        }

        fun longNames() =
            MotionScenes.model(
                MotionScenes.linearAxis(joint = LONG_JOINT),
                MotionScenes.linearAxis(joint = "second"),
            )

        "a long joint name is shortened, the menu arrow is not".config(timeout = 90.seconds) {
            val bar = Bar(240, model = longNames(), joint = LONG_JOINT)
            val selector = bar.described("Joint to move").shouldNotBeNull()
            selector.config[SemanticsProperties.Text].map { it.text } shouldContain " ▾"
            // the arrow's own node: the merged button also holds the shortened name
            val arrow = bar.clock.nodeWithText(" ▾").shouldNotBeNull()
            val layout = mutableListOf<TextLayoutResult>()
            arrow.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            layout.single().isLineEllipsized(0) shouldBe false
            arrow.size.width shouldBeGreaterThanOrEqual 8
            arrow.boundsInRoot.right shouldBeLessThanOrEqual selector.boundsInRoot.right
            bar.scene.close()
        }

        "the narrow bar shortens the name, never the value or the pause reason".config(timeout = 90.seconds) {
            val bar = Bar(96, value = 250.0, model = longNames(), joint = LONG_JOINT)
            bar.clock.nodeWithText("250 mm").shouldNotBeNull()
            bar.overflow().none { "250" in it } shouldBe true
            for (pause in MotionPause.entries) {
                bar.paused = pause
                bar.clock.advance(300)
                bar.clock.nodeWithText("250 mm").shouldNotBeNull()
                bar.overflow().none { "250" in it || pause.reason in it } shouldBe true
            }
            bar.scene.close()
        }

        "the highest bar leaves the canvas of a 640 by 480 window most of its column".config(timeout = 90.seconds) {
            val bar = Bar(240, value = 250.0)
            // the worst case of one freedom: two hint lines, one of them over two lines
            bar.height shouldBeLessThan 260
            bar.scene.close()
        }

        "the focus survives the change of form".config(timeout = 90.seconds) {
            val bar = Bar(320, value = 50.0)
            bar.focus(bar.slider!!)
            bar.barWidth = 200
            bar.clock.advance(600)
            bar.focused(bar.reset).shouldBeTrue()
            bar.barWidth = 320
            bar.clock.advance(600)
            bar.focused(bar.reset).shouldBeTrue()
            bar.selection.value shouldBe 50.0
            // Reset by keyboard goes on to the slider.
            bar.clock.pressKey(Key.Enter)
            bar.selection.value shouldBe null
            bar.focused(bar.slider).shouldBeTrue()
            bar.scene.close()
        }

        "the play button is in the slider row, only in the full bar".config(timeout = 90.seconds) {
            for (width in listOf(95, 96, 160, 239)) {
                val bar = Bar(width, value = 50.0)
                bar.described("Play motion").shouldBeNull()
                bar.scene.close()
            }
            for (width in listOf(240, 320, 640)) {
                val bar = Bar(width, value = 50.0)
                val play = bar.described("Play motion").shouldNotBeNull()
                val slider = bar.slider.shouldNotBeNull()
                play.boundsInRoot.top shouldBe slider.boundsInRoot.top
                play.boundsInRoot.height shouldBe slider.boundsInRoot.height
                play.boundsInRoot.right shouldBeLessThanOrEqual slider.boundsInRoot.left
                bar.scene.close()
            }
        }

        "playing changes neither the height nor cuts a text".config(timeout = 90.seconds) {
            for (width in listOf(240, 320, 640)) {
                val bar = Bar(width)
                val height = bar.height
                bar.player.play()
                repeat(8) {
                    bar.clock.advance(400)
                    bar.height shouldBe height
                    if (width == 240) bar.overflow() shouldBe emptyList()
                }
                bar.player.stop()
                bar.clock.advance(300)
                bar.height shouldBe height
                bar.scene.close()
            }
        }

        "the slider keeps 96 px beside long limits".config(timeout = 90.seconds) {
            val long = MotionScenes.linearAxis(values = listOf(-18000.0, -9000.0, 0.0), unit = "deg")
            val bar = Bar(240, model = MotionScenes.model(long))
            bar.clock.nodeWithText("−18000").shouldNotBeNull()
            bar.clock.nodeWithText("0 deg").shouldNotBeNull()
            bar.slider!!.size.width shouldBeGreaterThanOrEqual 96
            bar.overflow() shouldBe emptyList()
            bar.scene.close()
        }

        "text and controls have the contrast of WCAG in both themes" {
            for (scheme in listOf(lightColorScheme(), darkColorScheme())) {
                Wcag.contrast(scheme.onSurface, scheme.surface) shouldBeGreaterThanOrEqual 4.5f
                Wcag.contrast(scheme.primary, scheme.surface) shouldBeGreaterThanOrEqual 3f
                Wcag.contrast(scheme.outline, scheme.surface) shouldBeGreaterThanOrEqual 3f
            }
        }
    })
