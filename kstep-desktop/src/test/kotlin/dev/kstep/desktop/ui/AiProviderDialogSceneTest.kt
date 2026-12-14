@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.ai.provider.AiProvider
import dev.kstep.desktop.ai.provider.ProviderCatalog
import dev.kstep.desktop.ai.settings.AiSettings
import dev.kstep.desktop.aiwire.AiUiState
import dev.kstep.desktop.aiwire.KeyStatus
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** The AI provider dialog in a small window: Done works and the last button can be scrolled to. */
class AiProviderDialogSceneTest :
    StringSpec({
        "a small window keeps Done and reaches Revoke consent".config(timeout = 60.seconds) {
            var closed = 0
            var revoked = 0
            val provider = AiProvider.ANTHROPIC
            val ui =
                AiUiState(
                    AiSettings(),
                    provider,
                    ProviderCatalog.modelById(provider, null),
                    null,
                    KeyStatus.PRESENT,
                    hasConsent = true,
                )
            val scene = ImageComposeScene(width = 640, height = 360, density = Density(1f))
            val clock = SceneClock(scene)
            try {
                scene.setContent {
                    AiProviderDialog(
                        ui = ui,
                        onModel = {},
                        onSource = {},
                        onSaveKey = { _, _ -> },
                        onRemoveKey = {},
                        onRevokeConsent = { revoked++ },
                        onClose = { closed++ },
                    )
                }
                clock.advance(800)
                clock.click("Done")
                closed shouldBe 1
                clock.scrollToEnd()
                clock.click("Revoke consent")
                revoked shouldBe 1
            } finally {
                scene.close()
            }
        }
    })
