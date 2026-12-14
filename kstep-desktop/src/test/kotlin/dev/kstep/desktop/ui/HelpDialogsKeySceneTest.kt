@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.about.ThirdPartyLicense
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

        fun info() = AboutInfo.of("1.2.3", "21.0.5", "Eclipse Adoptium")

        "Escape and Enter close the About dialog once".config(timeout = 60.seconds) {
            for (key in listOf(Key.Escape, Key.Enter, Key.NumPadEnter)) {
                closes(key) { AboutDialog(info(), it) } shouldBe 1
            }
        }

        fun SceneClock.shows(text: String): Boolean =
            nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }

        fun withAbout(
            clipboard: (String) -> Unit = {},
            block: (SceneClock, BackInput, () -> Int) -> Unit,
        ) {
            var closed = 0
            val scene = ImageComposeScene(width = 700, height = 700, density = Density(1f))
            val clock = SceneClock(scene)
            val back = BackInput()
            try {
                scene.setContent {
                    back.Provide {
                        AboutDialog(
                            info(),
                            { closed++ },
                            clipboard = clipboard,
                            licenseTexts = { "licence text" },
                            thirdPartyLicenses = { listOf(ThirdPartyLicense("Alpha", "MIT", "alpha text")) },
                            nativeGeometry = { "bundled (test)" },
                        )
                    }
                }
                clock.advance(800)
                // the status row is computed off the UI thread
                for (i in 1..500) {
                    if (clock.shows("bundled (test)")) break
                    Thread.sleep(10)
                    Snapshot.sendApplyNotifications()
                    clock.frame()
                }
                clock.shows("bundled (test)") shouldBe true
                block(clock, back) { closed }
            } finally {
                scene.close()
            }
        }

        "Licenses puts the focus on Back; Escape and Enter go back without closing".config(timeout = 60.seconds) {
            withAbout { clock, back, closed ->
                for (key in listOf(Key.Escape, Key.Enter, Key.NumPadEnter)) {
                    clock.focus("Licenses")
                    clock.pressKey(Key.Enter, back)
                    clock.shows("licence text") shouldBe true
                    clock.focusIsOn("Back") shouldBe true
                    clock.pressKey(key, back)
                    clock.shows("licence text") shouldBe false
                    clock.focusIsOn("Close") shouldBe true
                    closed() shouldBe 0
                }
                clock.pressKey(Key.Escape, back)
                closed() shouldBe 1
            }
        }

        "a bundled library licence opens with the keyboard; Back button, Enter and Escape return to the list"
            .config(timeout = 60.seconds) {
                withAbout { clock, back, closed ->
                    clock.focus("Licenses")
                    clock.pressKey(Key.Enter, back)
                    for (key in listOf(Key.Escape, Key.Enter)) {
                        clock.focus("Alpha")
                        clock.pressKey(Key.Enter, back)
                        clock.shows("MIT\n\nalpha text") shouldBe true
                        clock.focusIsOn("Back") shouldBe true
                        clock.pressKey(key, back)
                        clock.shows("MIT\n\nalpha text") shouldBe false
                        clock.shows("licence text") shouldBe true
                        closed() shouldBe 0
                    }
                }
            }

        "Copy version info copies the text and shows Copied for two seconds".config(timeout = 60.seconds) {
            val copied = mutableListOf<String>()
            withAbout({ copied += it }) { clock, back, closed ->
                clock.focus("Copy version info")
                clock.pressKey(Key.Enter, back)
                copied shouldBe
                    listOf(
                        "kSTEP Desktop\nVersion: 1.2.3\nJava: 21.0.5 (Eclipse Adoptium)\nNative geometry: bundled (test)",
                    )
                clock.shows("Copied") shouldBe true
                clock.advance(2_100)
                clock.shows("Copy version info") shouldBe true
                clock.shows("Copied") shouldBe false
                closed() shouldBe 0
            }
        }

        "a clipboard that fails leaves the label as it is".config(timeout = 60.seconds) {
            var tried = 0
            withAbout({
                tried++
                error("no clipboard")
            }) { clock, back, _ ->
                clock.focus("Copy version info")
                clock.pressKey(Key.Enter, back)
                tried shouldBe 1
                clock.shows("Copy version info") shouldBe true
                clock.shows("Copied") shouldBe false
            }
        }
    })
