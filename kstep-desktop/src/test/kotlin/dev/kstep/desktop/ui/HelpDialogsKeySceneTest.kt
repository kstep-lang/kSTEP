@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.menu.AboutInfo
import dev.kstep.desktop.menu.MenuOs
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** Keys right after opening the Help dialogs: Escape closes, Enter presses the focused "Close" and nothing else. */
class HelpDialogsKeySceneTest :
    StringSpec({
        fun closes(
            key: Key,
            dialog: @Composable (onClose: () -> Unit) -> Unit,
        ): Int {
            var closed = 0
            val scene = ImageComposeScene(width = 700, height = 700, density = Density(1f))
            val clock = SceneClock(scene)
            val back = BackInput()
            try {
                scene.setContent {
                    back.Provide {
                        dialog { closed++ }
                    }
                }
                clock.advance(800)
                clock.focusIsOn("Close") shouldBe true
                clock.pressKey(key, back)
            } finally {
                scene.close()
            }
            return closed
        }

        "Escape and Enter close the shortcuts dialog once".config(timeout = 60.seconds) {
            for (key in listOf(Key.Escape, Key.Enter)) {
                closes(key) { ShortcutsDialog(MenuOs.MAC, it) } shouldBe 1
            }
        }

        "Escape and Enter close the About dialog once".config(timeout = 60.seconds) {
            val info = AboutInfo("kSTEP Desktop", "0.0.0", "note", "kstep.dev", "https://kstep.dev")
            for (key in listOf(Key.Escape, Key.Enter)) {
                closes(key) { AboutDialog(info, it) } shouldBe 1
            }
        }
    })
