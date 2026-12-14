@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.export.ExportFormat
import dev.kstep.desktop.export.ExportPhase
import dev.kstep.desktop.export.ExportState
import dev.kstep.desktop.export.Overwrite
import dev.kstep.desktop.export.ScriptExportTarget
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** The export dialog in a small window: the buttons work and the bottom of the content can be scrolled to. */
class ExportDialogSceneTest :
    StringSpec({
        "a small window keeps the buttons and reaches the bottom".config(timeout = 60.seconds) {
            val clicked = mutableListOf<String>()
            val state =
                ExportState.Configuring(
                    format = ExportFormat.DEFAULT,
                    target = Path.of("/tmp/out.step"),
                    overwrite = Overwrite.None,
                    notice = "BOTTOM",
                    error = null,
                    generation = 1,
                    scriptTargets = (1..4).map { ScriptExportTarget(ExportFormat.DEFAULT, "a-long-name-$it.step") },
                )
            val scene = ImageComposeScene(width = 640, height = 360, density = Density(1f))
            val clock = SceneClock(scene)
            try {
                scene.setContent {
                    ExportDialog(
                        state = state,
                        context =
                            ExportDialogContext(
                                scriptName = "a.kstep.kts",
                                dirty = true,
                                nativeUnavailable = false,
                                saveError = null,
                                tick = 0,
                                elapsedSince = { 0 },
                            ),
                        onFormat = {},
                        onChoose = {},
                        onExport = { clicked += "export $it" },
                        onStop = {},
                        onClose = { clicked += "close" },
                    )
                }
                clock.advance(800)
                clock.click("Cancel")
                clock.click("Export Saved Version")
                clock.click("Save and Export")
                clicked shouldBe listOf("close", "export false", "export true")
                clock.scrollToEnd()
                checkNotNull(clock.nodeWithText("BOTTOM")).fullyVisible() shouldBe true
            } finally {
                scene.close()
            }
        }

        val configuring =
            ExportState.Configuring(
                format = ExportFormat.DEFAULT,
                target = Path.of("/tmp/out.step"),
                overwrite = Overwrite.None,
                notice = null,
                error = null,
                generation = 1,
                scriptTargets = emptyList(),
            )

        fun keys(
            state: ExportState,
            body: (SceneClock, BackInput) -> Unit,
        ): List<String> {
            val calls = mutableListOf<String>()
            val scene = ImageComposeScene(width = 640, height = 800, density = Density(1f))
            val clock = SceneClock(scene)
            val back = BackInput()
            try {
                scene.setContent {
                    back.Provide {
                        ExportDialog(
                            state = state,
                            context =
                                ExportDialogContext(
                                    scriptName = "a.kstep.kts",
                                    dirty = false,
                                    nativeUnavailable = false,
                                    saveError = null,
                                    tick = 0,
                                    elapsedSince = { 0 },
                                ),
                            onFormat = { calls += "format ${it == ExportFormat.DEFAULT}" },
                            onChoose = { calls += "choose" },
                            onExport = { calls += "export" },
                            onStop = { calls += "stop" },
                            onClose = { calls += "close" },
                        )
                    }
                }
                clock.advance(800)
                body(clock, back)
            } finally {
                scene.close()
            }
            return calls
        }

        "the focus starts on the chosen format, and Enter or Space do not export".config(timeout = 60.seconds) {
            val calls =
                keys(configuring) { clock, _ ->
                    clock.nodes().count {
                        it.config.getOrNull(SemanticsProperties.Focused) == true &&
                            it.config.getOrNull(SemanticsProperties.Selected) == true
                    } shouldBe 1
                    clock.pressKey(Key.Enter)
                    clock.pressKey(Key.Spacebar)
                }
            // Enter and Space only choose the format that is already chosen.
            calls.distinct() shouldBe listOf("format true")
        }

        "Escape closes while configuring".config(timeout = 60.seconds) {
            keys(configuring) { clock, back -> clock.pressKey(Key.Escape, back) } shouldBe listOf("close")
        }

        "Escape stops a running export instead of closing".config(timeout = 60.seconds) {
            val running =
                ExportState.Running(
                    format = ExportFormat.DEFAULT,
                    target = Path.of("/tmp/out.step"),
                    phase = ExportPhase.entries.first(),
                    startedAtMs = 0,
                    replaceConfirmed = false,
                    generation = 1,
                )
            keys(running) { clock, back -> clock.pressKey(Key.Escape, back) } shouldBe listOf("stop")
        }
    })
