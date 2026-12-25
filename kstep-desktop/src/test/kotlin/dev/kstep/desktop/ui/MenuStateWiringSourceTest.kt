package dev.kstep.desktop.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * Source checks that the window uses the menu model for the AI panel, H and Export (there is no scene test of the
 * whole `DesktopApp`). String based heuristics, accepted like in [ToolbarSourceTest].
 */
class MenuStateWiringSourceTest :
    StringSpec({
        val root =
            generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                .map { it.resolve("src/main/kotlin/dev/kstep/desktop/ui") }
                .first { Files.isDirectory(it) }
        val app = Files.readString(root.resolve("DesktopApp.kt"))

        "the AI panel is drawn by the shared rule with the fresh window width".config(timeout = 60.seconds) {
            app shouldContain
                "if (isAiPanelShown(aiVisible, knowledgeOpen, isAiWindowWideEnough(windowWidth.value)))"
            app shouldContain "SideEffect { aiWindowWideEnough = isAiWindowWideEnough(windowWidth.value) }"
            app shouldContain "aiPanelShown = isAiPanelShown(aiVisible, knowledgeOpen, aiWindowWideEnough)"
            app shouldNotContain "AI_MIN_WINDOW_DP.dp"
        }

        "menu and toolbar toggle the AI panel through one handler".config(timeout = 60.seconds) {
            app shouldContain "ViewAction.AI_PANEL -> toggleAiPanel()"
            app shouldContain "onAi = toggleAiPanel,"
            Regex("""aiVisible = """).findAll(app).count() shouldBe 1
        }

        "the prompt history state reaches the menu and the provider dialog is the window's".config(
            timeout = 60.seconds,
        ) {
            app shouldContain "val promptHistory by ai.history.collectAsState()"
            app shouldContain "hasPromptHistory = promptHistory.isNotEmpty(),"
            app shouldContain "AiProviderDialog("
            val panel = Files.readString(root.resolve("AiPanel.kt"))
            panel shouldNotContain "AiProviderDialog("
            panel shouldContain "onProviderSetup"
        }

        "H asks for the Home state and shows the reason".config(timeout = 60.seconds) {
            val start = app.indexOf("event.key == Key.H -> {")
            val block = app.substring(start, app.indexOf("visibilityAction(", start))
            block shouldContain "stateOf(ViewAction.HOME, menuContext)"
            block shouldContain "transientNotice = state.reason"
        }

        "the keys 0 to 3 and the menu set the preset pose and keep zoom and pan (ADR-0189 D4)".config(
            timeout = 60.seconds,
        ) {
            app shouldContain "CameraInteraction.preset(it, camera.value)"
            app shouldContain
                "ViewAction.VIEW_ISO, ViewAction.VIEW_FRONT, ViewAction.VIEW_TOP, ViewAction.VIEW_RIGHT ->"
            val start = app.indexOf("standardView != null -> {")
            val block = app.substring(start, app.indexOf("else ->", start))
            block shouldContain "stateOf(standardView, menuContext)"
            block shouldContain "transientNotice = state.reason"
            // the key is judged by the shared function, which also looks at the text focus
            app shouldContain
                "standardViewAction(event.key, event.isShiftPressed, command, event.isAltPressed, textFocus)"
        }

        "openExport is guarded by the state of the Export entry".config(timeout = 60.seconds) {
            val start = app.indexOf("val openExport: () -> Unit")
            val block = app.substring(start, app.indexOf("val closeExport", start))
            block shouldContain "exportActionState("
            block shouldContain "exportRunning"
        }

        "the menu context carries the export run and the shown geometry".config(timeout = 60.seconds) {
            app shouldContain "exportRunning = exportRunning,"
            app shouldContain "geometryShown = display?.mesh != null,"
        }
    })
