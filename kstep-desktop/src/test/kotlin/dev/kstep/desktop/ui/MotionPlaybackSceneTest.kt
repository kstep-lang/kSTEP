@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.model.MotionModel
import dev.kstep.desktop.pick.MotionPause
import dev.kstep.desktop.pick.MotionScenes
import dev.kstep.desktop.pick.MotionSelection
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.awt.event.WindowListener
import kotlin.time.Duration.Companion.seconds

private const val PLAY = "Play motion"
private const val PAUSE = "Pause motion"
private const val RESET = "Reset motion to start position"
private const val SLIDER = "Motion of joint slide"

/** Playing on a real scene (ADR-0227): every way to stop it, keys, focus, semantics and contrast. */
class MotionPlaybackSceneTest :
    StringSpec({
        class Host(
            scheme: ColorScheme = lightColorScheme(),
            val model: MotionModel = MotionScenes.model(),
            value: Double? = null,
        ) {
            var width by mutableStateOf(320)
            var pause by mutableStateOf<MotionPause?>(null)
            var generation by mutableStateOf(1L)
            var openCount by mutableStateOf(1)
            var present by mutableStateOf(true)
            val holder = mutableStateOf(MotionSelection("slide", value))
            val canvas = FocusRequester()
            lateinit var player: MotionPlayer
            val listeners = mutableListOf<WindowListener>()
            val scene = ImageComposeScene(width = 400, height = 400, density = Density(1f))
            val clock = SceneClock(scene)

            init {
                scene.setContent {
                    MaterialTheme(colorScheme = scheme) {
                        val remembered = rememberMotionPlayer(openCount, generation)
                        SideEffect { player = remembered }
                        StopOnMinimize(this, { listeners += it }, { listeners -= it }, remembered)
                        Surface(Modifier.fillMaxSize(), color = scheme.surface) {
                            Column {
                                Box(Modifier.size(10.dp).focusRequester(canvas).focusable())
                                Box(Modifier.width(width.dp)) {
                                    if (present) {
                                        MotionBar(
                                            motion = model,
                                            selection = holder.value,
                                            pause = pause,
                                            remedy = { "Close AI panel" },
                                            onSelect = { holder.value = it },
                                            canvasFocus = canvas,
                                            player = remembered,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                clock.advance(1_000)
            }

            fun described(description: String): SemanticsNode? =
                clock.nodes().firstOrNull {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true
                }

            val playButton get() = described(PLAY) ?: described(PAUSE)

            fun invoke(node: SemanticsNode?) {
                checkNotNull(node?.config?.getOrNull(SemanticsActions.OnClick)?.action).invoke()
                clock.advance(50)
            }

            fun start() {
                invoke(described(PLAY))
                clock.advance(1_000)
                player.playing shouldBe true
                scene.hasInvalidations() shouldBe true
            }

            fun press(node: SemanticsNode) {
                val at = node.boundsInRoot.center
                scene.sendPointerEvent(PointerEventType.Move, at)
                scene.sendPointerEvent(PointerEventType.Press, at)
                clock.frame()
                scene.sendPointerEvent(PointerEventType.Release, at)
                clock.frame()
                // away again, so no tooltip and no hover stays
                scene.sendPointerEvent(PointerEventType.Move, Offset(399f, 399f))
                scene.sendPointerEvent(PointerEventType.Exit, Offset(399f, 399f))
            }

            fun focus(node: SemanticsNode?) {
                checkNotNull(node?.config?.getOrNull(SemanticsActions.RequestFocus)?.action).invoke()
                clock.advance(200)
            }

            fun focused(node: SemanticsNode?) = node?.config?.getOrNull(SemanticsProperties.Focused) == true

            fun stopped() {
                clock.advance(1_500)
                player.playing shouldBe false
                scene.hasInvalidations() shouldBe false
                val here = holder.value
                clock.advance(500)
                holder.value shouldBe here
            }

            fun picture(): PixelMap {
                clock.advance(100)
                return scene.render(clock.nanos).toComposeImageBitmap().toPixelMap()
            }
        }

        fun stops(
            name: String,
            trigger: Host.() -> Unit,
            undo: Host.() -> Unit = {},
            model: MotionModel = MotionScenes.model(),
        ) {
            "$name stops the motion for good".config(timeout = 90.seconds) {
                val host = Host(model = model)
                host.scene.hasInvalidations() shouldBe false
                host.start()
                host.trigger()
                host.stopped()
                host.undo()
                host.stopped()
                host.scene.close()
            }
        }

        stops("the pause button", { press(described(PAUSE).shouldNotBeNull()) })
        stops("a mouse press on the slider", { press(described(SLIDER).shouldNotBeNull()) })
        stops("a key on the slider", {
            focus(described(SLIDER))
            clock.pressKey(Key.DirectionRight)
        })
        stops(
            "the choice of a joint",
            {
                invoke(described("Joint to move"))
                clock.advance(300)
                invoke(
                    clock.nodes().last { n ->
                        n.config.getOrNull(SemanticsActions.OnClick) != null &&
                            n.shows("second")
                    },
                )
                holder.value shouldBe MotionSelection("second", null)
            },
            model = MotionScenes.model(MotionScenes.linearAxis(), MotionScenes.linearAxis(joint = "second")),
        )
        stops("Reset", {
            invoke(described(RESET))
            holder.value.value shouldBe null
        })
        stops("Reset Motion of the View menu", {
            resetMotion(holder, player)
            holder.value.value shouldBe null
        })
        stops("a section view", { pause = MotionPause.SECTION }, { pause = null })
        stops("an exploded view", { pause = MotionPause.EXPLODED }, { pause = null })
        stops("a bar narrower than 240 dp", { width = 200 }, { width = 320 })
        stops("a bar narrower than 96 dp", { width = 80 }, { width = 320 })
        stops("leaving the composition", { present = false }, { present = true })
        stops("a new run", { generation++ })
        stops("another file", { openCount++ })

        "a press held on the thumb of the slider stops at once".config(timeout = 90.seconds) {
            val host = Host()
            host.start()
            val freedom = host.model.freedoms.single()
            val index = freedom.nearestStop(host.holder.value.value ?: 0.0)
            val bounds = host.described(SLIDER).shouldNotBeNull().boundsInRoot
            val thumb = THUMB_SIZE.value
            val at =
                Offset(
                    bounds.left + thumb / 2 + (bounds.width - thumb) * index / freedom.stops.lastIndex,
                    bounds.center.y,
                )
            host.scene.sendPointerEvent(PointerEventType.Move, at)
            host.scene.sendPointerEvent(PointerEventType.Press, at)
            host.clock.frame()
            host.player.playing shouldBe false
            val here = host.holder.value
            host.clock.advance(2_000)
            host.player.playing shouldBe false
            host.holder.value shouldBe here
            host.scene.sendPointerEvent(PointerEventType.Release, at)
            host.clock.advance(500)
            host.player.playing shouldBe false
            // the release does not jump: the thumb stays on the stop under the pointer
            freedom.nearestStop(host.holder.value.value ?: 0.0) shouldBe index
            host.scene.close()
        }

        "nothing plays by itself".config(timeout = 90.seconds) {
            val host = Host(value = 100.0)
            host.clock.advance(3_000)
            host.player.playing shouldBe false
            host.holder.value.value shouldBe 100.0
            host.scene.hasInvalidations() shouldBe false
            host.scene.close()
        }

        "it plays on for more than 11 s, to the end and back".config(timeout = 120.seconds) {
            val host = Host()
            host.start()
            val seen = mutableListOf<Double>()
            repeat(115) {
                host.clock.advance(100)
                seen += host.holder.value.value ?: 0.0
            }
            host.player.playing shouldBe true
            seen.max() shouldBe 250.0
            seen.dropWhile { it != 250.0 }.min() shouldBe 0.0
            host.scene.close()
        }

        "Pause keeps position and direction, Reset starts forward again".config(timeout = 90.seconds) {
            val host = Host(value = 250.0)
            host.start()
            host.player.forward shouldBe false
            host.invoke(host.described(PAUSE))
            val here =
                host.holder.value.value
                    .shouldNotBeNull()
            host.player.forward shouldBe false
            host.start()
            (host.holder.value.value!! < here) shouldBe true
            host.invoke(host.described(RESET))
            host.player.forward shouldBe true
            host.scene.close()
        }

        "a minimized window stops, also the player of a later run".config(timeout = 90.seconds) {
            val host = Host()
            host.listeners shouldHaveSize 1
            val first = host.listeners.single()
            host.start()
            first.windowIconified(null)
            host.stopped()
            host.generation++
            host.clock.advance(300)
            host.listeners shouldHaveSize 1
            host.listeners.single() shouldNotBe first
            host.start()
            host.listeners.single().windowIconified(null)
            host.stopped()
            host.scene.close()
        }

        "Reset stays enabled and keeps the focus through the start position".config(timeout = 120.seconds) {
            val host = Host()
            host.start()
            host.focus(host.described(RESET))
            var atStart = 0
            var moved = false
            repeat(115) {
                host.clock.advance(100)
                if (host.holder.value.value == null && moved) atStart++
                if (host.holder.value.value != null) moved = true
                val reset = host.described(RESET).shouldNotBeNull()
                reset.config.getOrNull(SemanticsProperties.Disabled) shouldBe null
                host.focused(reset) shouldBe true
            }
            (atStart > 0) shouldBe true
            host.scene.close()
        }

        "Enter and Space work, the target is 32 by 32".config(timeout = 90.seconds) {
            val host = Host()
            val play = host.described(PLAY).shouldNotBeNull()
            play.size.width shouldBe 32
            play.size.height shouldBe 32
            play.config[SemanticsProperties.Role] shouldBe Role.Button
            host.focus(play)
            host.clock.pressKey(Key.Enter)
            host.player.playing shouldBe true
            host.clock.pressKey(Key.Enter)
            host.player.playing shouldBe false
            host.clock.pressKey(Key.Spacebar)
            host.player.playing shouldBe true
            host.clock.pressKey(Key.Spacebar)
            host.player.playing shouldBe false
            host.scene.close()
        }

        "Tab goes joint, play, slider, Reset".config(timeout = 90.seconds) {
            val host =
                Host(
                    model = MotionScenes.model(MotionScenes.linearAxis(), MotionScenes.linearAxis(joint = "second")),
                    value = 50.0,
                )
            host.focus(host.described("Joint to move"))
            for (next in listOf(PLAY, SLIDER, RESET)) {
                host.clock.pressKey(Key.Tab)
                host.focused(host.described(next)) shouldBe true
            }
            host.scene.close()
        }

        "the texts for the screen reader".config(timeout = 90.seconds) {
            val host = Host()
            val state = { host.playButton!!.config[SemanticsProperties.StateDescription] }
            state() shouldBe "Not playing"
            host.start()
            host.described(PAUSE).shouldNotBeNull()
            state() shouldBe "Playing"
            host.described(SLIDER)!!.config[SemanticsProperties.StateDescription] shouldBe
                "Playing, range 0 to 250 mm"
            host.pause = MotionPause.SECTION
            host.clock.advance(300)
            state() shouldBe MotionPause.SECTION.reason
            host
                .described(PLAY)!!
                .config
                .getOrNull(SemanticsProperties.Disabled)
                .shouldNotBeNull()
            host.scene.close()
        }

        "the focus on the button survives a change of form and a pause".config(timeout = 90.seconds) {
            val host = Host(value = 50.0)
            host.focus(host.described(PLAY))
            host.width = 200
            host.clock.advance(600)
            host.focused(host.described(RESET)) shouldBe true
            host.width = 320
            host.clock.advance(600)
            host.focus(host.described(PLAY))
            host.pause = MotionPause.EXPLODED
            host.clock.advance(600)
            val canvas =
                host.clock.nodes().single { it.config.getOrNull(SemanticsProperties.Focused) == true }
            canvas.size.width shouldBe 10
            host.scene.close()
        }

        "symbol, frame and focus ring have 3 to 1 against the surface".config(timeout = 90.seconds) {
            for ((name, scheme) in listOf("light" to lightColorScheme(), "dark" to darkColorScheme())) {
                val host = Host(scheme)
                val bounds = host.playButton!!.boundsInRoot
                val left = bounds.left.toInt()
                val top = bounds.top.toInt()

                fun PixelMap.at(
                    x: Int,
                    y: Int,
                ) = this[left + x, top + y]
                val idle = host.picture()
                val surface = idle.at(2, 16)
                Wcag.contrast(surface, scheme.surface) shouldBeGreaterThanOrEqual 1f
                val symbol = Wcag.contrast(idle.at(16, 16), scheme.surface)
                val frame = Wcag.contrast(idle.at(16, 4), scheme.surface)
                host.focus(host.playButton)
                val focused = host.picture()
                val ring =
                    listOf(0 to 16, 1 to 16, 31 to 16, 16 to 0, 16 to 31).minOf { (x, y) ->
                        Wcag.contrast(focused.at(x, y), idle.at(x, y))
                    }
                println("contrast $name: symbol $symbol, frame $frame, focus ring $ring")
                symbol shouldBeGreaterThanOrEqual 3f
                frame shouldBeGreaterThanOrEqual 3f
                ring shouldBeGreaterThanOrEqual 3f
                host.start()
                val playing = host.picture()
                // the left of the two bars
                Wcag.contrast(playing.at(11, 16), scheme.surface) shouldBeGreaterThanOrEqual 3f
                host.scene.close()
            }
        }

        "no listener is left after the scene".config(timeout = 90.seconds) {
            val host = Host()
            host.scene.close()
            host.listeners.shouldBeEmpty()
        }
    })

private fun SemanticsNode.shows(text: String): Boolean =
    config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true || children.any { it.shows(text) }
