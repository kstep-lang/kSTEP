package dev.kstep.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/** The opacity slider composed headlessly: its track is continuous, without the dots of tick marks. */
@OptIn(ExperimentalComposeUiApi::class)
class OpacitySliderSceneTest :
    StringSpec({
        listOf(true, false).forEach { enabled ->
            "the track has no tick dots (enabled=$enabled)".config(timeout = 60.seconds) {
                val scene = ImageComposeScene(width = 100, height = 40, density = Density(1f))
                try {
                    scene.setContent {
                        MaterialTheme {
                            Box(Modifier.fillMaxSize().background(Color.White), Alignment.Center) {
                                OpacitySlider(alphaStep = 5, enabled = enabled, onAlpha = {})
                            }
                        }
                    }
                    scene.render()
                    val image = scene.render(400_000_000)
                    val pixels = image.toComposeImageBitmap().toPixelMap()
                    val row = (0 until 100).map { pixels[it, 20] }
                    // background, active track, handle, inactive track, background: a few colour runs, no dots
                    val changes = row.zipWithNext().count { (a, b) -> a != b }
                    changes shouldBeInRange 2..12

                    // the handle (the only thing taller than the 4 dp track) is centred on the track
                    fun drawnRows(x: Int) = (0 until 40).filter { pixels[x, it] != Color.White }
                    val heights = (0 until 100).associateWith { drawnRows(it) }.filterValues { it.isNotEmpty() }
                    val handle = heights.values.maxBy { it.size }
                    val track = heights.getValue(heights.keys.max() - 5)
                    handle.size shouldBeGreaterThanOrEqual 10
                    abs((handle.first() + handle.last()) - (track.first() + track.last())) shouldBeLessThanOrEqual 1
                } finally {
                    scene.close()
                }
            }
        }

        "a press near the top of the 32 dp control sets the value".config(timeout = 60.seconds) {
            val values = mutableListOf<Float>()
            val scene = ImageComposeScene(width = 100, height = 40, density = Density(1f))
            try {
                scene.setContent {
                    MaterialTheme {
                        Box(Modifier.fillMaxSize(), Alignment.Center) {
                            OpacitySlider(alphaStep = 5, enabled = true, onAlpha = { values += it })
                        }
                    }
                }
                scene.render()
                // the control spans rows 4..35 of the 40 px scene
                scene.sendPointerEvent(PointerEventType.Press, Offset(80f, 6f))
                scene.render(100_000_000)
                scene.sendPointerEvent(PointerEventType.Release, Offset(80f, 6f))
                scene.render(400_000_000)
                values.isNotEmpty() shouldBe true
            } finally {
                scene.close()
            }
        }
    })
