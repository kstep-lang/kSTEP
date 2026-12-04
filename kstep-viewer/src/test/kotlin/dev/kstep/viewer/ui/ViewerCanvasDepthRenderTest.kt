package dev.kstep.viewer.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.viewer.camera.ViewerCameraState
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.jetbrains.skia.Bitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

private const val CANVAS = 600

private fun prism(
    radius: Double,
    z0: Double,
    z1: Double,
): TriangleMesh {
    val out = ArrayList<Double>()

    fun point(
        i: Int,
        z: Double,
    ) = listOf(radius * cos(2 * Math.PI * i / 8), radius * sin(2 * Math.PI * i / 8), z)

    for (i in 0 until 8) {
        val a = point(i, z0)
        val b = point(i + 1, z0)
        val c = point(i + 1, z1)
        val d = point(i, z1)
        for (p in listOf(a, b, c, a, c, d)) out.addAll(p)
        for (p in listOf(listOf(0.0, 0.0, z1), d, c)) out.addAll(p)
        for (p in listOf(listOf(0.0, 0.0, z0), b, a)) out.addAll(p)
    }
    return TriangleMesh(out.toDoubleArray())
}

/** The real draw phase shows a thin shaft in front of the large disc it stands on (ADR-0105). */
class ViewerCanvasDepthRenderTest :
    StringSpec({
        "the shaft is not painted over by the disc".config(timeout = 60.seconds) {
            val mesh: ColoredMesh =
                MeshComposition.mergeColored(
                    listOf(
                        PlacedMesh(prism(10.0, 0.0, 1.0), color = MeshColor(1.0, 0.0, 0.0)),
                        PlacedMesh(prism(1.0, 1.0, 20.0), color = MeshColor(0.0, 0.0, 1.0)),
                    ),
                )
            val scene = ImageComposeScene(width = CANVAS, height = CANVAS)
            val bitmap = Bitmap()
            try {
                val camera = mutableStateOf(ViewerCameraState.HOME)
                scene.setContent { ShapeCanvas(mesh, Modifier.size(CANVAS.dp), camera, null) }
                scene.render()
                bitmap.allocN32Pixels(CANVAS, CANVAS)
                scene.render().readPixels(bitmap)
            } finally {
                scene.close()
            }
            // the canvas draws the same projection at the same fitted scale
            val size = CANVAS.toDouble()
            val scale = MeshProjection.fitScale(mesh.mesh, size, size)
            val triangles = MeshProjection.projectFramed(mesh, size, size, scale = scale).triangles
            var probes = 0
            for (t in triangles.filter { it.color.b == 1.0 }) {
                if (abs((t.bx - t.ax) * (t.cy - t.ay) - (t.by - t.ay) * (t.cx - t.ax)) / 2 < 500.0) continue
                val x = ((t.ax + t.bx + t.cx) / 3).toInt()
                val y = ((t.ay + t.by + t.cy) / 3).toInt()
                // the controls hint covers the bottom of the canvas
                if (y > CANVAS - 80) continue
                val p = bitmap.getColor(x, y)
                ((p and 0xFF) > 20 && ((p shr 16) and 0xFF) < 5) shouldBe true
                probes++
            }
            (probes >= 4) shouldBe true
        }
    })
