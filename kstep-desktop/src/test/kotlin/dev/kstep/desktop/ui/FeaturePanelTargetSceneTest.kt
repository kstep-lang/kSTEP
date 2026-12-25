package dev.kstep.desktop.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.feature.FeatureRow
import dev.kstep.desktop.feature.FeatureRowStatus
import dev.kstep.desktop.feature.FeatureTreeState
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** The two buttons of the Features panel header are real buttons of at least 24 dp (ADR-0189 D3, WCAG 2.2 2.5.8). */
class FeaturePanelTargetSceneTest :
    StringSpec({
        val limit = 60.seconds
        val state =
            FeatureTreeState.Loaded(
                fileName = "part.kstep.json",
                rows =
                    listOf(
                        FeatureRow(0, "1", "box", "10 × 10 × 10", emptyList(), FeatureRowStatus.OK, null, "box"),
                    ),
                rebuilt = true,
                structureError = null,
            )

        class Harness(
            val scene: ImageComposeScene,
            val clock: SceneClock,
            val log: MutableList<String>,
        )

        fun withPanel(
            rebuildEnabled: Boolean = true,
            block: (Harness) -> Unit,
        ) {
            val log = mutableListOf<String>()
            val scene = ImageComposeScene(width = 400, height = 300, density = Density(1f))
            try {
                scene.setContent {
                    MaterialTheme {
                        FeaturePanel(
                            state = state,
                            selectedIndex = 0,
                            onSelect = {},
                            rebuildEnabled = rebuildEnabled,
                            rebuildDisabledReason = null,
                            rebuilding = false,
                            notice = null,
                            onRebuild = { log += "rebuild" },
                            onClose = { log += "close" },
                            dark = false,
                            background = Color.White,
                        )
                    }
                }
                val clock = SceneClock(scene)
                clock.advance(200)
                block(Harness(scene, clock, log))
            } finally {
                scene.close()
            }
        }

        fun SceneClock.button(description: String): SemanticsNode =
            nodes()
                .filter { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true }
                .also { check(it.isNotEmpty()) { "no node described '$description'" } }
                .single { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }

        fun SceneClock.press(node: SemanticsNode) {
            val at: Offset = node.boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Move, at)
            scene.sendPointerEvent(PointerEventType.Press, at)
            frame()
            scene.sendPointerEvent(PointerEventType.Release, at)
            advance(100)
        }

        "Rebuild and close are buttons with a description of the action".config(timeout = limit) {
            withPanel { h ->
                h.clock
                    .button("Rebuild the geometry")
                    .config
                    .getOrNull(SemanticsProperties.Role) shouldBe Role.Button
                h.clock
                    .button("Close the feature list")
                    .config
                    .getOrNull(SemanticsProperties.Role) shouldBe Role.Button
            }
        }

        "both buttons are at least 24 by 24 dp".config(timeout = limit) {
            withPanel { h ->
                for (description in listOf("Rebuild the geometry", "Close the feature list")) {
                    val bounds = h.clock.button(description).boundsInWindow
                    bounds.width shouldBeGreaterThanOrEqual MIN_TARGET.value
                    bounds.height shouldBeGreaterThanOrEqual MIN_TARGET.value
                }
            }
        }

        "a click on the middle of each button runs its action".config(timeout = limit) {
            withPanel { h ->
                h.clock.press(h.clock.button("Rebuild the geometry"))
                h.clock.press(h.clock.button("Close the feature list"))
                h.log shouldBe listOf("rebuild", "close")
            }
        }

        "a disabled rebuild does not run".config(timeout = limit) {
            withPanel(rebuildEnabled = false) { h ->
                val rebuild = h.clock.button("Rebuild the geometry")
                rebuild.config.getOrNull(SemanticsProperties.Disabled).shouldNotBeNull()
                h.clock.press(rebuild)
                h.log shouldBe emptyList()
            }
        }
    })
