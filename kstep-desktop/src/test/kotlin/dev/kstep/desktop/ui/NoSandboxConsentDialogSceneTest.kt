@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import dev.kstep.desktop.run.RunOrigin
import dev.kstep.desktop.run.WorkerSandbox.UnavailableKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** The consent dialog (ADR-0186 D4): the default and Esc mean "do not run"; preview and knowledge never open it. */
class NoSandboxConsentDialogSceneTest :
    StringSpec({
        fun run(press: Key): List<Boolean> {
            val decisions = mutableListOf<Boolean>()
            val scene = ImageComposeScene(width = 700, height = 500)
            val clock = SceneClock(scene)
            try {
                scene.setContent {
                    NoSandboxConsentContent("a.kstep.kts", UnavailableKind.WINDOWS) { decisions.add(it) }
                }
                clock.frame()
                clock.advance(100)
                scene.sendKeyEvent(KeyEvent(key = press, type = KeyEventType.KeyDown))
                clock.frame()
                scene.sendKeyEvent(KeyEvent(key = press, type = KeyEventType.KeyUp))
                clock.frame()
            } finally {
                scene.close()
            }
            return decisions
        }

        "the focus starts on Don't run: Space, Enter and Escape all decline" {
            run(Key.Spacebar) shouldBe listOf(false)
            run(Key.Enter) shouldBe listOf(false)
            run(Key.Escape) shouldBe listOf(false)
        }

        "only a manual run and an export may open the dialog" {
            RunOrigin.entries.filter { it.mayOpenConsentDialog() } shouldBe listOf(RunOrigin.MANUAL, RunOrigin.EXPORT)
        }

        "the text names the file and the reason" {
            NoSandboxConsentText.body("a.kstep.kts", UnavailableKind.WINDOWS) shouldContain "a.kstep.kts"
            NoSandboxConsentText.body("a.kstep.kts", UnavailableKind.WINDOWS) shouldContain "Windows"
        }
    })
