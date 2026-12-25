package dev.kstep.desktop.ui

import androidx.compose.ui.input.key.Key
import dev.kstep.desktop.menu.ViewAction
import dev.kstep.viewer.camera.ViewPreset
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** The keys 0 to 3 (ADR-0189 D4): which key selects which view, and when the key is not ours. */
class StandardViewShortcutsTest :
    StringSpec({
        val limit = 30.seconds

        fun action(
            key: Key,
            shift: Boolean = false,
            command: Boolean = false,
            alt: Boolean = false,
            textFocus: Boolean = false,
        ) = standardViewAction(key, shift, command, alt, textFocus)

        "0 to 3 select isometric, front, top and right".config(timeout = limit) {
            action(Key.Zero) shouldBe ViewAction.VIEW_ISO
            action(Key.One) shouldBe ViewAction.VIEW_FRONT
            action(Key.Two) shouldBe ViewAction.VIEW_TOP
            action(Key.Three) shouldBe ViewAction.VIEW_RIGHT
        }

        "the number pad counts like the main row".config(timeout = limit) {
            action(Key.NumPad0) shouldBe ViewAction.VIEW_ISO
            action(Key.NumPad1) shouldBe ViewAction.VIEW_FRONT
            action(Key.NumPad2) shouldBe ViewAction.VIEW_TOP
            action(Key.NumPad3) shouldBe ViewAction.VIEW_RIGHT
        }

        "other digits and letters are not ours".config(timeout = limit) {
            for (key in listOf(Key.Four, Key.Nine, Key.H, Key.R, Key.Spacebar)) action(key) shouldBe null
        }

        "with Meta or Ctrl, Alt or Shift held the key is not ours".config(timeout = limit) {
            action(Key.One, command = true) shouldBe null
            action(Key.One, alt = true) shouldBe null
            action(Key.One, shift = true) shouldBe null
        }

        "while a text field has the focus the digit is typed, not a view".config(timeout = limit) {
            for (key in listOf(Key.Zero, Key.One, Key.Two, Key.Three)) action(key, textFocus = true) shouldBe null
        }

        "the entries map to the presets, every other entry to none".config(timeout = limit) {
            ViewAction.VIEW_ISO.preset() shouldBe ViewPreset.ISO
            ViewAction.VIEW_FRONT.preset() shouldBe ViewPreset.FRONT
            ViewAction.VIEW_TOP.preset() shouldBe ViewPreset.TOP
            ViewAction.VIEW_RIGHT.preset() shouldBe ViewPreset.RIGHT
            ViewAction.entries
                .filter { it.preset() != null }
                .size shouldBe 4
        }
    })
