@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.ai.provider.AiProvider
import dev.kstep.desktop.ai.provider.ProviderCatalog
import dev.kstep.desktop.ai.settings.AiSettings
import dev.kstep.desktop.aiwire.AiUiState
import dev.kstep.desktop.aiwire.KeyStatus
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.ByteArrayOutputStream
import java.io.PrintStream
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

        val testKey = "sk-test-DO-NOT-LOG-123"

        class Calls {
            val back = BackInput()
            val saved = mutableListOf<Int>() // lengths only, never the content
            var closed = 0
        }

        fun dialog(
            keyStatus: KeyStatus = KeyStatus.MISSING,
            body: (SceneClock, Calls) -> Unit,
        ) {
            val calls = Calls()
            val provider = AiProvider.ANTHROPIC
            val ui =
                AiUiState(AiSettings(), provider, ProviderCatalog.modelById(provider, null), null, keyStatus, false)
            val out = ByteArrayOutputStream()
            val oldOut = System.out
            val oldErr = System.err
            val scene = ImageComposeScene(width = 640, height = 800, density = Density(1f))
            val clock = SceneClock(scene)
            try {
                System.setOut(PrintStream(out, true))
                System.setErr(PrintStream(out, true))
                scene.setContent {
                    calls.back.Provide {
                        AiProviderDialog(
                            ui = ui,
                            onModel = {},
                            onSource = {},
                            onSaveKey = { k, _ -> calls.saved += k.size },
                            onRemoveKey = {},
                            onRevokeConsent = {},
                            onClose = { calls.closed++ },
                        )
                    }
                }
                clock.advance(800)
                body(clock, calls)
                val shown =
                    clock.nodes().flatMap { node ->
                        node.config
                            .getOrNull(SemanticsProperties.Text)
                            .orEmpty()
                            .map { it.text } +
                            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
                    }
                shown.none { testKey in it } shouldBe true
            } finally {
                scene.close()
                System.setOut(oldOut)
                System.setErr(oldErr)
            }
            (testKey in out.toString()) shouldBe false
        }

        fun SceneClock.typeKey() {
            textFields().single().type(testKey)
            advance(100)
        }

        fun SceneClock.warned(): Boolean =
            nodeWithText("API key not saved. Press Escape again to discard it, or Done to save it.") != null

        "without a stored key the focus starts in the key field".config(timeout = 60.seconds) {
            dialog { clock, _ ->
                clock
                    .textFields()
                    .single()
                    .config
                    .getOrNull(SemanticsProperties.Focused) shouldBe true
            }
        }

        "with a stored key the focus starts on Done, and Enter only closes".config(timeout = 60.seconds) {
            dialog(KeyStatus.PRESENT) { clock, calls ->
                clock.focusIsOn("Done") shouldBe true
                clock.pressKey(Key.Enter)
                calls.closed shouldBe 1
                calls.saved shouldBe emptyList()
            }
        }

        "Enter right after opening saves and closes nothing".config(timeout = 60.seconds) {
            dialog { clock, calls ->
                clock.pressKey(Key.Enter)
                calls.saved shouldBe emptyList()
                calls.closed shouldBe 0
            }
        }

        "Done saves a typed key once and closes".config(timeout = 60.seconds) {
            dialog { clock, calls ->
                clock.typeKey()
                clock.click("Done")
                calls.saved shouldBe listOf(testKey.length)
                calls.closed shouldBe 1
            }
        }

        "Done without a key saves nothing".config(timeout = 60.seconds) {
            dialog { clock, calls ->
                clock.click("Done")
                calls.saved shouldBe emptyList()
                calls.closed shouldBe 1
            }
        }

        "Escape with a typed key warns first and discards on the second press".config(timeout = 60.seconds) {
            dialog { clock, calls ->
                clock.typeKey()
                clock.pressKey(Key.Escape, calls.back)
                clock.warned() shouldBe true
                calls.closed shouldBe 0
                clock.pressKey(Key.Escape, calls.back)
                calls.closed shouldBe 1
                calls.saved shouldBe emptyList()
            }
        }

        "typing after the warning arms it again".config(timeout = 60.seconds) {
            dialog { clock, calls ->
                clock.typeKey()
                clock.pressKey(Key.Escape, calls.back)
                clock.textFields().single().type("x")
                clock.advance(100)
                clock.warned() shouldBe false
                clock.pressKey(Key.Escape, calls.back)
                clock.warned() shouldBe true
                calls.closed shouldBe 0
            }
        }

        "Enter in the key field saves and keeps the dialog open".config(timeout = 60.seconds) {
            dialog { clock, calls ->
                clock.typeKey()
                clock.pressKey(Key.Enter)
                calls.saved shouldBe listOf(testKey.length)
                calls.closed shouldBe 0
            }
        }

        "Enter right after opening the consent dialog cancels and sends nothing".config(timeout = 60.seconds) {
            var sent = 0
            var cancelled = 0
            val provider = AiProvider.ANTHROPIC
            val ui =
                AiUiState(
                    AiSettings(),
                    provider,
                    ProviderCatalog.modelById(provider, null),
                    null,
                    KeyStatus.PRESENT,
                    false,
                )
            val scene = ImageComposeScene(width = 640, height = 600, density = Density(1f))
            val clock = SceneClock(scene)
            try {
                scene.setContent { AiConsentDialog(ui, "a box", null, onSend = { sent++ }, onCancel = { cancelled++ }) }
                clock.advance(800)
                clock.focusIsOn("Cancel") shouldBe true
                clock.pressKey(Key.Enter)
                cancelled shouldBe 1
                sent shouldBe 0
            } finally {
                scene.close()
            }
        }
    })
