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
import dev.kstep.desktop.menu.MenuOs
import dev.kstep.desktop.pick.ExplodeScenes
import dev.kstep.desktop.pick.PickIndex
import dev.kstep.desktop.pick.SelectionState
import dev.kstep.desktop.pick.TestScenes.triangle
import dev.kstep.desktop.pick.explodeVectors
import dev.kstep.desktop.pick.explodedScene
import dev.kstep.render.mesh.Camera
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.viewer.camera.ViewerCameraState
import dev.kstep.viewer.ui.CanvasHighlight
import dev.kstep.viewer.ui.ShapeCanvas
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.seconds

private const val WIDTH = 400
private const val HEIGHT = 300

/** The exploded mesh on the real canvas (with a fixed fit and camera), and a click on it. */
@OptIn(ExperimentalComposeUiApi::class)
class ExplodeCanvasSceneTest :
    StringSpec({
        val (mesh, table) =
            ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0), names = listOf("A", "B"))
        val vectors = explodeVectors(table)
        val exploded = explodedScene(mesh, table, vectors, 0.4)
        // zoomed out, so that the moved parts stay on the canvas (the fit itself stays that of the original)
        val zoom = 0.5
        val scale = zoom * MeshProjection.fitScale(mesh.mesh, WIDTH.toDouble(), HEIGHT.toDouble(), Camera.ISOMETRIC)

        fun framed(shown: dev.kstep.geometry.ColoredMesh) =
            MeshProjection.projectFramed(shown, WIDTH.toDouble(), HEIGHT.toDouble(), Camera.ISOMETRIC, scale)

        /** The pixel at the centre of the first drawn triangle of part [part]. */
        fun pixel(
            shown: dev.kstep.geometry.ColoredMesh,
            part: Int,
        ): Pair<Int, Int> {
            val t = framed(shown).triangles.first { table.partOfTriangle(it.sourceIndex) == part }
            return ((t.ax + t.bx + t.cx) / 3.0).toInt() to ((t.ay + t.by + t.cy) / 3.0).toInt()
        }

        "0 is pixel identical to the original, 40 % moves the tinted part".config(timeout = 60.seconds) {
            var shown by mutableStateOf(mesh)
            val camera = mutableStateOf(ViewerCameraState.HOME.copy(zoom = zoom))
            // part B is selected and tinted green
            val highlight =
                mutableStateOf<CanvasHighlight?>(
                    CanvasHighlight(
                        table.triangleToPartArray(),
                        selected = 1,
                        hovered = -1,
                        accentRgb = doubleArrayOf(0.0, 1.0, 0.0),
                    ),
                )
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

            fun IntArray.tinted(at: Pair<Int, Int>): Boolean {
                val rgb = this[at.second * WIDTH + at.first]
                return (rgb shr 8 and 0xFF) > (rgb shr 16 and 0xFF) + 30
            }
            try {
                scene.setContent {
                    Box(Modifier.fillMaxSize().background(Color.White)) {
                        ShapeCanvas(shown, Modifier.fillMaxSize(), camera, mesh.mesh, highlight, null, null)
                    }
                }
                val original = picture()
                shown = exploded.mesh
                val moved = picture()
                shown = explodedScene(mesh, table, vectors, 0.0).mesh
                val back = picture()

                back.contentEquals(original) shouldBe true
                moved.contentEquals(original) shouldBe false
                pixel(exploded.mesh, 1) shouldNotBe pixel(mesh, 1)
                original.tinted(pixel(mesh, 1)) shouldBe true
                moved.tinted(pixel(exploded.mesh, 1)) shouldBe true
                original.tinted(pixel(mesh, 0)) shouldBe false
                moved.tinted(pixel(exploded.mesh, 0)) shouldBe false
            } finally {
                scene.close()
            }
        }

        "a click on the moved part selects it by its name".config(timeout = 60.seconds) {
            val selection = mutableStateOf(SelectionState())
            val picking =
                DesktopPicking(
                    PickIndex(exploded.mesh, exploded.pickParts),
                    table,
                    1L,
                    selection,
                    os = MenuOs.LINUX,
                )
            val frame = framed(exploded.mesh).frame.shouldNotBeNull()
            listOf(1 to "B", 0 to "A").forEach { (part, name) ->
                val at = pixel(exploded.mesh, part)
                picking.onClick(at.first.toFloat(), at.second.toFloat(), frame)
                selection.value.selected shouldBe name
            }
        }
    })
