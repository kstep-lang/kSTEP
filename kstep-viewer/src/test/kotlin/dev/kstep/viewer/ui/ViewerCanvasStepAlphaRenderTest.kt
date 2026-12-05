package dev.kstep.viewer.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.image.TriangleRasterizer
import dev.kstep.render.mesh.Camera
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.mesh.ProjectedTriangle
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

private const val SIZE = 200
private const val CENTRE = SIZE / 2

/**
 * STEP colour opacity in the canvas fill (ADR-0106), drawn through [RasterImage] itself: two parallel squares, part 0
 * red and part 1 blue, whose opacities the tests choose. Which one is nearer is found from an opaque render.
 */
class ViewerCanvasStepAlphaRenderTest :
    StringSpec({
        fun square(z: Double) =
            TriangleMesh(
                doubleArrayOf(0.0, 0.0, z, 1.0, 0.0, z, 1.0, 1.0, z, 0.0, 0.0, z, 1.0, 1.0, z, 0.0, 1.0, z),
            )

        fun triangles(
            red: Double,
            blue: Double,
        ): List<ProjectedTriangle> {
            val mesh =
                MeshComposition.mergeColored(
                    listOf(
                        PlacedMesh(square(0.0), color = MeshColor(1.0, 0.0, 0.0, red)),
                        PlacedMesh(square(0.3), color = MeshColor(0.0, 0.0, 1.0, blue)),
                    ),
                )
            val scale = MeshProjection.fitScale(mesh.mesh, SIZE.toDouble(), SIZE.toDouble(), Camera.ISOMETRIC)
            return MeshProjection
                .projectFramed(mesh, SIZE.toDouble(), SIZE.toDouble(), Camera.ISOMETRIC, scale = scale)
                .triangles
        }

        val toPart = intArrayOf(0, 0, 1, 1)

        fun visibility(
            mode0: Int,
            mode1: Int,
            alpha: Float = 0.25f,
        ) = CanvasVisibility(toPart, byteArrayOf(mode0.toByte(), mode1.toByte()), alpha)

        fun highlight(
            selected: Int,
            hovered: Int = -1,
        ) = CanvasHighlight(toPart, selected, hovered, doubleArrayOf(0.0, 1.0, 0.0))

        fun draw(
            list: List<ProjectedTriangle>,
            visibility: CanvasVisibility? = null,
            highlight: CanvasHighlight? = null,
        ): Int {
            val bitmap = ImageBitmap(SIZE, SIZE)
            RasterImage().use { raster ->
                CanvasDrawScope().draw(
                    Density(1f),
                    LayoutDirection.Ltr,
                    Canvas(bitmap),
                    Size(SIZE.toFloat(), SIZE.toFloat()),
                ) {
                    raster.render(this, list, SIZE, SIZE, 1f, 3, highlight, highlight?.selectT ?: 0.0, visibility)
                }
            }
            return bitmap.toPixelMap()[CENTRE, CENTRE].toArgb()
        }

        fun a(p: Int) = p ushr 24

        // part 0 or 1, whichever is in front
        val front: Int = if ((draw(triangles(1.0, 1.0)) ushr 16 and 0xFF) > 0) 0 else 1

        fun frontAlpha(alpha: Double) = if (front == 0) triangles(alpha, 1.0) else triangles(1.0, alpha)

        /** Only the front square, so the pixel alpha is the drawn alpha. */
        fun single(alpha: Double): List<ProjectedTriangle> =
            frontAlpha(alpha).filter { toPart[it.sourceIndex] == front }

        fun mode(
            frontMode: Int,
            alpha: Float = 0.25f,
        ) = if (front == 0) {
            visibility(frontMode, CanvasVisibility.VISIBLE, alpha)
        } else {
            visibility(CanvasVisibility.VISIBLE, frontMode, alpha)
        }

        fun near(
            actual: Int,
            expected: Int,
        ) = (abs(actual - expected) <= 1) shouldBe true

        "opaque parts draw the same with and without visibility and highlight on other parts".config(
            timeout = 60.seconds,
        ) {
            val list = triangles(1.0, 1.0)
            val plain = draw(list)
            a(plain) shouldBe 255
            draw(list, visibility(CanvasVisibility.VISIBLE, CanvasVisibility.VISIBLE)) shouldBe plain
            val expected = TriangleRasterizer.render(list, SIZE, SIZE).getRGB(CENTRE, CENTRE)
            plain shouldBe expected
        }

        "a half transparent part over an opaque one looks as in the PNG renderer".config(timeout = 60.seconds) {
            val list = frontAlpha(0.5)
            val canvas = draw(list)
            val png = TriangleRasterizer.render(list, SIZE, SIZE).getRGB(CENTRE, CENTRE)
            canvas shouldBe png
            canvas shouldNotBe draw(frontAlpha(1.0))
        }

        "a part alone keeps its STEP alpha, also in the standalone viewer".config(timeout = 60.seconds) {
            near(a(draw(single(0.5))), 128)
        }

        "a hidden part draws nothing at any alpha".config(timeout = 60.seconds) {
            for (alpha in listOf(0.0, 0.5, 1.0)) {
                a(draw(single(alpha), mode(CanvasVisibility.HIDDEN))) shouldBe 0
            }
        }

        "floors: selection raises it, hover does not".config(timeout = 60.seconds) {
            val list = single(0.0)
            near(a(draw(list)), TriangleAlpha.FLOOR)
            near(a(draw(list, highlight = highlight(selected = -1, hovered = front))), TriangleAlpha.FLOOR)
            near(a(draw(list, highlight = highlight(selected = front))), TriangleAlpha.SELECT_FLOOR)
        }

        "the tint does not change the alpha of a transparent part".config(timeout = 60.seconds) {
            val list = single(0.5)
            val v = mode(CanvasVisibility.TRANSPARENT)
            val plain = draw(list, v)
            val tinted = draw(list, v, highlight(selected = front, hovered = front))
            near(a(plain), 64)
            a(tinted) shouldBe a(plain)
        }

        "the selection outline appears on a part with STEP alpha 0" {
            val outline =
                SelectionOutline.compute(
                    single(0.0),
                    highlight(selected = front),
                    null,
                    OutlineScratch(),
                )
            (outline is OutlineResult.Segments) shouldBe true
        }
    })
