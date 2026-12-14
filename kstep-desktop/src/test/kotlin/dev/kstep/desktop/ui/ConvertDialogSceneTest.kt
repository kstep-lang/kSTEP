@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.cli.ConvertTarget
import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.convert.ConvertController
import dev.kstep.desktop.convert.ConvertPreferencesStore
import dev.kstep.desktop.convert.ConvertRequest
import dev.kstep.desktop.convert.ConvertState
import dev.kstep.desktop.convert.ConvertText
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** The convert dialog in a small window: the buttons work and the bottom of the content can be scrolled to. */
class ConvertDialogSceneTest :
    StringSpec({
        "a small window keeps the buttons and reaches the tags field".config(timeout = 60.seconds) {
            val dir = TestSupport.newDir()
            val source = dir.resolve("note.md")
            Files.writeString(source, "# Note\n")
            val host = ConvertHost(ConvertController(), ConvertPreferencesStore(dir), window = null)
            val scene = ImageComposeScene(width = 640, height = 360, density = Density(1f))
            val clock = SceneClock(scene)
            try {
                host.open(ConvertRequest(source, ConvertTarget.OKF, outDir = null, recursive = false))
                scene.setContent { host.ConvertDialogHost() }
                clock.advance(800)
                checkNotNull(clock.nodeWithText(ConvertText.CONVERT)).fullyVisible() shouldBe true
                clock.scrollToEnd()
                checkNotNull(clock.nodeWithText(ConvertText.TAGS_LABEL)).fullyVisible() shouldBe true
                clock.click(ConvertText.CANCEL)
                host.visible shouldBe false
            } finally {
                scene.close()
                host.closeController()
            }
        }

        "the confirm button starts the conversion".config(timeout = 60.seconds) {
            val dir = TestSupport.newDir()
            val source = dir.resolve("note.md")
            Files.writeString(source, "# Note\n")
            val host = ConvertHost(ConvertController(), ConvertPreferencesStore(dir), window = null)
            val scene = ImageComposeScene(width = 640, height = 360, density = Density(1f))
            val clock = SceneClock(scene)
            try {
                host.open(ConvertRequest(source, ConvertTarget.OKF, outDir = null, recursive = false))
                scene.setContent { host.ConvertDialogHost() }
                clock.advance(800)
                val before = host.state.value
                clock.click(ConvertText.CONVERT)
                (host.state.value != before) shouldBe true
            } finally {
                scene.close()
                host.closeController()
            }
        }

        fun withDialog(
            target: ConvertTarget = ConvertTarget.OKF,
            body: (ConvertHost, SceneClock) -> Unit,
        ) {
            val dir = TestSupport.newDir()
            val source = dir.resolve(if (target == ConvertTarget.OKF) "part.kstep.kts" else "note.md")
            Files.writeString(source, "# Note\n")
            val host = ConvertHost(ConvertController(), ConvertPreferencesStore(dir), window = null)
            val scene = ImageComposeScene(width = 640, height = 800, density = Density(1f))
            val clock = SceneClock(scene)
            try {
                host.open(ConvertRequest(source, target, outDir = null, recursive = false))
                scene.setContent { host.ConvertDialogHost() }
                clock.advance(800)
                body(host, clock)
            } finally {
                scene.close()
                host.closeController()
            }
        }

        fun ConvertHost.awaitFinished() {
            runBlocking {
                withTimeout(30.seconds) {
                    state.first { it is ConvertState.Done || it is ConvertState.Failed }
                }
            }
        }

        "Enter right after opening with a preset source starts nothing".config(timeout = 60.seconds) {
            withDialog { host, clock ->
                val before = host.state.value
                clock.focusIsOn(ConvertText.CONVERT) shouldBe false
                clock.pressKey(Key.Enter)
                clock.pressKey(Key.NumPadEnter)
                val after = host.state.value as ConvertState.Editing
                after.request shouldBe (before as ConvertState.Editing).request
                host.visible shouldBe true
            }
        }

        "Enter on the focused Cancel button cancels and does not start".config(timeout = 60.seconds) {
            withDialog { host, clock ->
                clock.focus(ConvertText.CANCEL)
                clock.pressKey(Key.Enter)
                host.visible shouldBe false
                (host.state.value is ConvertState.Running || host.state.value is ConvertState.Done) shouldBe false
            }
        }

        "Enter on the focused file chooser button does not start".config(timeout = 60.seconds) {
            withDialog { host, clock ->
                val before = host.state.value
                clock.focus(ConvertText.CHOOSE_FILE)
                clock.pressKey(Key.Enter)
                host.state.value shouldBe before
            }
        }

        "Enter in the tags field starts the conversion".config(timeout = 60.seconds) {
            withDialog { host, clock ->
                val tags = clock.textFields().last()
                checkNotNull(tags.config.getOrNull(SemanticsActions.RequestFocus)?.action).invoke()
                clock.advance(100)
                clock
                    .textFields()
                    .last()
                    .config
                    .getOrNull(SemanticsProperties.Focused) shouldBe true
                clock.pressKey(Key.Enter)
                (host.state.value is ConvertState.Editing) shouldBe false
            }
        }

        "Enter on the focused Back button of the result goes back instead of closing".config(timeout = 90.seconds) {
            withDialog(ConvertTarget.KTS) { host, clock ->
                host.start()
                host.awaitFinished()
                clock.advance(500)
                // Done shows Back as the second button, Failed shows it as the default one.
                (host.state.value is ConvertState.Done || host.state.value is ConvertState.Failed) shouldBe true
                clock.focus(ConvertText.BACK)
                clock.pressKey(Key.Enter)
                host.visible shouldBe true
                (host.state.value is ConvertState.Editing) shouldBe true
            }
        }

        "Escape closes the dialog while editing, also from a text field".config(timeout = 60.seconds) {
            withDialog { host, clock ->
                checkNotNull(
                    clock
                        .textFields()
                        .last()
                        .config
                        .getOrNull(SemanticsActions.RequestFocus)
                        ?.action,
                ).invoke()
                clock.advance(100)
                clock.pressKey(Key.Escape)
                host.visible shouldBe false
            }
        }

        "Escape in the conflict state goes back".config(timeout = 90.seconds) {
            withDialog { host, clock ->
                host.start()
                host.awaitFinished()
                host.back()
                clock.advance(300)
                host.start()
                runBlocking { withTimeout(30.seconds) { host.state.first { it is ConvertState.Conflict } } }
                clock.advance(500)
                clock.focusIsOn(ConvertText.CANCEL) shouldBe true
                clock.pressKey(Key.Escape)
                host.visible shouldBe true
                (host.state.value is ConvertState.Editing) shouldBe true
            }
        }
    })
