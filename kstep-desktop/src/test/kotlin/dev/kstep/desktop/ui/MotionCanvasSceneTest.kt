package dev.kstep.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.pick.MotionScenes
import dev.kstep.desktop.pick.TestScenes
import dev.kstep.desktop.pick.TestScenes.triangle
import dev.kstep.desktop.pick.movedScene
import dev.kstep.render.mesh.Camera
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.viewer.camera.ViewerCameraState
import dev.kstep.viewer.ui.CanvasSection
import dev.kstep.viewer.ui.ShapeCanvas
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.seconds

private const val WIDTH = 400
private const val HEIGHT = 300

/** A moved part on the real canvas: the fixed part keeps its pixels, centre and scale stay (ADR-0225). */
@OptIn(ExperimentalComposeUiApi::class)
class MotionCanvasSceneTest :
    StringSpec({
        val (mesh, table) = TestScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
        val freedom = MotionScenes.linearAxis(values = listOf(0.0, 20.0))
        val zoom = 0.5
        val scale = zoom * MeshProjection.fitScale(mesh.mesh, WIDTH.toDouble(), HEIGHT.toDouble(), Camera.ISOMETRIC)

        "the bed stays pixel for pixel, the carriage moves".config(timeout = 60.seconds) {
            val moved = movedScene(mesh, table, freedom, 1)
            var shown by mutableStateOf(mesh)
            val camera = mutableStateOf(ViewerCameraState.HOME.copy(zoom = zoom))
            val section = mutableStateOf<CanvasSection?>(CanvasSection(null, mesh.mesh))
            val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f))
            var nanos = 0L

            fun picture(): IntArray {
                repeat(20) {
                    nanos += 50_000_000
                    scene.render(nanos)
                    Thread.sleep(15)
                }
                nanos += 50_000_000
                val pixels = scene.render(nanos).toComposeImageBitmap().toPixelMap()
                return IntArray(WIDTH * HEIGHT) { i ->
                    val c = pixels[i % WIDTH, i / WIDTH]
                    (Math.round(c.red * 255) shl 16) or (Math.round(c.green * 255) shl 8) or Math.round(c.blue * 255)
                }
            }

            // the pixel at the centre of part [part], centred on the reference mesh like the canvas
            fun pixel(
                drawn: dev.kstep.geometry.ColoredMesh,
                part: Int,
            ): Int {
                val t =
                    MeshProjection
                        .projectFramed(
                            drawn,
                            WIDTH.toDouble(),
                            HEIGHT.toDouble(),
                            Camera.ISOMETRIC,
                            scale,
                            centerOn = mesh.mesh,
                        ).triangles
                        .first { table.partOfTriangle(it.sourceIndex) == part }
                return ((t.ay + t.by + t.cy) / 3.0).toInt() * WIDTH + ((t.ax + t.bx + t.cx) / 3.0).toInt()
            }

            try {
                scene.setContent {
                    Box(Modifier.fillMaxSize().background(Color.White)) {
                        ShapeCanvas(
                            shown,
                            Modifier.fillMaxSize(),
                            camera,
                            mesh.mesh,
                            mutableStateOf(null),
                            null,
                            null,
                            null,
                            section,
                        )
                    }
                }
                val start = picture()
                shown = moved.mesh
                val after = picture()
                after.contentEquals(start) shouldBe false
                after[pixel(mesh, 0)] shouldBe start[pixel(mesh, 0)]
                pixel(moved.mesh, 0) shouldBe pixel(mesh, 0)
                pixel(moved.mesh, 1) shouldNotBe pixel(mesh, 1)
                after[pixel(moved.mesh, 1)] shouldBe start[pixel(mesh, 1)]
            } finally {
                scene.close()
            }
        }
    })
