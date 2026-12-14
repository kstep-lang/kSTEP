@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.pick.ContourKeep
import dev.kstep.desktop.pick.SectionFrame
import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionSolids
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.TestScenes
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.math.pow
import kotlin.time.Duration.Companion.seconds

private fun luminance(c: Color): Double {
    fun linear(v: Float) = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
}

private fun contrast(
    a: Color,
    b: Color,
): Double {
    val (high, low) = listOf(luminance(a), luminance(b)).sortedDescending()
    return (high + 0.05) / (low + 0.05)
}

class ContourPanelSceneTest :
    StringSpec({
        "the outlines keep 3 to 1 on the drawing in both themes" {
            listOf<ColorScheme>(lightColorScheme(), darkColorScheme()).forEach {
                val colors = contourColors(it)
                contrast(colors.parts, colors.background) shouldBeGreaterThanOrEqual 3.0
                contrast(colors.contour, colors.background) shouldBeGreaterThanOrEqual 3.0
            }
        }

        "the panel names its drawing and follows a contour set from outside".config(timeout = 60.seconds) {
            val (mesh, parts) = TestScenes.scene(SectionSolids.cube())
            val frame = SectionFrame.of(mesh.mesh, parts)!!
            var state by mutableStateOf(SectionState(SectionMode.Contour))
            val scene = ImageComposeScene(width = 800, height = 320, density = Density(1f))
            try {
                scene.setContent {
                    MaterialTheme { ContourEditorPanel(state, parts, frame, null, {}, {}, {}) }
                }
                val clock = SceneClock(scene)
                clock.frame()

                fun described() =
                    clock
                        .nodes()
                        .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() }
                        .first { it.startsWith("Contour on") }
                described() shouldBe "Contour on Z face, 0 points, open, keeps outside"
                state =
                    SectionState(
                        SectionMode.Contour,
                        contourPoints = doubleArrayOf(10.0, 10.0, 90.0, 10.0, 50.0, 90.0),
                        contourKeep = ContourKeep.Inside,
                    )
                Snapshot.sendApplyNotifications()
                repeat(3) { clock.frame() }
                described() shouldBe "Contour on Z face, 3 points, closed, keeps inside, area 32 %"
            } finally {
                scene.close()
            }
        }

        "clicks on the drawing add points, the first one closes and applies".config(timeout = 60.seconds) {
            val (mesh, parts) = TestScenes.scene(SectionSolids.cube())
            val frame = SectionFrame.of(mesh.mesh, parts)!!
            val applied = ArrayList<List<Double>>()
            val scene = ImageComposeScene(width = 800, height = 320, density = Density(1f))
            try {
                scene.setContent {
                    MaterialTheme {
                        ContourEditorPanel(
                            SectionState(SectionMode.Contour),
                            parts,
                            frame,
                            null,
                            { applied += it.toList() },
                            {},
                            {},
                        )
                    }
                }
                val clock = SceneClock(scene)
                clock.frame()

                // the drawing is 240 x 240 dp, 8 dp inside the panel
                fun click(
                    x: Float,
                    y: Float,
                ) {
                    scene.sendPointerEvent(PointerEventType.Press, Offset(8f + x, 8f + y))
                    clock.frame()
                    scene.sendPointerEvent(PointerEventType.Release, Offset(8f + x, 8f + y))
                    clock.advance(500)
                }
                click(24f, 216f)
                click(216f, 216f)
                click(120f, 24f)
                applied shouldBe emptyList()
                click(24f, 216f)
                applied.single() shouldBe listOf(10.0, 10.0, 90.0, 10.0, 50.0, 90.0)
            } finally {
                scene.close()
            }
        }

        "hidden parts are not outlined" {
            val (mesh, parts) = TestScenes.scene(SectionSolids.cube())
            val frame = SectionFrame.of(mesh.mesh, parts)!!
            contourPartBoxes(parts, frame, 2, null).single().toList() shouldBe listOf(0.0, 0.0, 100.0, 100.0)
            contourPartBoxes(parts, frame, 2, booleanArrayOf(true)) shouldBe emptyList()
        }
    })
