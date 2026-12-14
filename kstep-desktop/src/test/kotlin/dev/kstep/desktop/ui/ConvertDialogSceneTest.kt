@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.unit.Density
import dev.kstep.cli.ConvertTarget
import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.convert.ConvertController
import dev.kstep.desktop.convert.ConvertPreferencesStore
import dev.kstep.desktop.convert.ConvertRequest
import dev.kstep.desktop.convert.ConvertText
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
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
    })
