package dev.kstep.render

import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.PreviewMeshing
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.image.TriangleRasterizer
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.mesh.ProjectedTriangle
import dev.kstep.render.mesh.VertexShades
import dev.kstep.render.svg.TriangleSvgWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs

private const val W = 800
private const val H = 600
private const val TOLERANCE = 3.0 / 255.0

/**
 * ADR-0165: PNG and SVG interpolate per-vertex shades (Gouraud). This replaces `PngSvgBitIdentityTest`, which pinned
 * the opposite behaviour (ADR-0018 condition 6, flat PNG/SVG). Pure Kotlin on synthetic meshes -- no OCCT, no fonts,
 * and byte comparisons only within one run.
 */
class SmoothPreviewShadingTest :
    StringSpec({
        val faceNormal = doubleArrayOf(0.0, 0.0, 1.0)
        val divergent = doubleArrayOf(0.0, 0.0, 1.0, 0.3, 0.3, 0.9, -0.3, 0.2, 0.93)
        val coords = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0)

        fun project(mesh: TriangleMesh) = MeshProjection.project(mesh, W.toDouble(), H.toDouble())

        fun pngBytes(triangles: List<ProjectedTriangle>): ByteArray {
            val out = ByteArrayOutputStream()
            ImageIO.write(TriangleRasterizer.render(triangles, W, H), "png", out)
            return out.toByteArray()
        }

        fun svg(triangles: List<ProjectedTriangle>) = TriangleSvgWriter.render(triangles, W, H)

        fun gradientIds(svg: String) =
            Regex("<linearGradient id=\"([^\"]+)\"").findAll(svg).map { it.groupValues[1] }.toList()

        fun hand(
            shades: VertexShades?,
            color: MeshColor = MeshColor.NEUTRAL,
            pts: List<Double> = listOf(100.0, 100.0, 500.0, 120.0, 200.0, 500.0),
        ) = ProjectedTriangle(
            pts[0],
            pts[1],
            pts[2],
            pts[3],
            pts[4],
            pts[5],
            shade = 0.5,
            depth = 1.0,
            color = color,
            vertexShades = shades,
        )

        "(a) normals equal to the face normal give byte-identical PNG and SVG" {
            val plain = project(TriangleMesh(coords))
            val withNormals = project(TriangleMesh(coords, faceNormal + faceNormal + faceNormal))
            pngBytes(plain).contentEquals(pngBytes(withNormals)) shouldBe true
            svg(plain) shouldBe svg(withNormals)
            gradientIds(svg(withNormals)).size shouldBe 0
        }

        "(b) divergent normals change PNG and SVG (ADR-0165 replaces ADR-0018 condition 6)" {
            val plain = project(TriangleMesh(coords))
            val smooth = project(TriangleMesh(coords, divergent))
            pngBytes(plain).contentEquals(pngBytes(smooth)) shouldBe false
            svg(plain) shouldNotBe svg(smooth)
            gradientIds(svg(smooth)).size shouldBe 1
        }

        "(c) one gradient per triangle above the span threshold, unique ids, stops between corner colours" {
            val two = coords + doubleArrayOf(1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 0.0)
            val mesh = TriangleMesh(two, divergent + faceNormal + faceNormal + faceNormal)
            val tris = project(mesh)
            val expected = tris.count { it.isSmoothShaded }
            val doc = svg(tris)
            val ids = gradientIds(doc)
            ids.size shouldBe expected
            ids.toSet().size shouldBe ids.size
            (expected >= 1 && expected < tris.size) shouldBe true
            val smooth = tris.first { it.isSmoothShaded }
            val corner = (0..2).map { smooth.litRgbAt(it)[0] }
            val stops =
                Regex(
                    "stop-color=\"#([0-9a-f]{2})",
                ).findAll(doc).map { it.groupValues[1].toInt(16) / 255.0 }.toList()
            stops.size shouldBe 2 * expected
            for (s in stops) {
                (s >= (corner.min() - 1.0 / 255.0) && s <= (corner.max() + 1.0 / 255.0)) shouldBe true
            }
        }

        "(d) PNG interpolates the corner shades" {
            val big = doubleArrayOf(0.0, 0.0, 0.0, 4.0, 0.0, 0.0, 0.0, 4.0, 0.0)
            val tris = project(TriangleMesh(big, divergent))
            tris.size shouldBe 1
            val t = tris[0]
            val shades = t.vertexShades!!
            val image = TriangleRasterizer.render(tris, W, H)

            fun check(
                wa: Double,
                wb: Double,
                wc: Double,
            ) {
                val x = wa * t.ax + wb * t.bx + wc * t.cx
                val y = wa * t.ay + wb * t.by + wc * t.cy
                val expected = wa * shades.a + wb * shades.b + wc * shades.c
                val actual = ((image.getRGB(x.toInt(), y.toInt()) shr 16) and 0xFF) / 255.0
                (abs(actual - expected) <= TOLERANCE) shouldBe true
            }
            check(0.9, 0.05, 0.05)
            check(1.0 / 3, 1.0 / 3, 1.0 / 3)
            check(0.05, 0.9, 0.05)
        }

        "(e) translucent keeps the gradient without stroke; no vertex shades, degenerate and tiny spans stay flat" {
            val translucent = hand(VertexShades(0.2, 0.6, 0.9), MeshColor(1.0, 1.0, 1.0, 0.5))
            val doc = svg(listOf(translucent))
            gradientIds(doc).size shouldBe 1
            doc.contains("opacity=\"0.5\"") shouldBe true
            doc.contains("stroke=") shouldBe false

            val none = svg(listOf(hand(null)))
            gradientIds(none).size shouldBe 0
            none.contains("stroke=\"#") shouldBe true

            val degenerate =
                svg(listOf(hand(VertexShades(0.2, 0.6, 0.9), pts = listOf(0.0, 0.0, 10.0, 10.0, 20.0, 20.0))))
            gradientIds(degenerate).size shouldBe 0

            val tiny = svg(listOf(hand(VertexShades(0.5, 0.5 + 1.0 / 255.0, 0.5))))
            gradientIds(tiny).size shouldBe 0
        }

        "(f) two runs of the same input are byte-identical" {
            val tris = project(TriangleMesh(coords, divergent))
            svg(tris) shouldBe svg(tris)
            pngBytes(tris).contentEquals(pngBytes(tris)) shouldBe true
        }

        "gradient endpoints reproduce the corner shades exactly (affine fit)" {
            val t = hand(VertexShades(0.2, 0.6, 0.9))
            val doc = svg(listOf(t))
            val m = Regex("x1=\"([-0-9.]+)\" y1=\"([-0-9.]+)\" x2=\"([-0-9.]+)\" y2=\"([-0-9.]+)\"").find(doc)!!
            val (x1, y1, x2, y2) = m.groupValues.drop(1).map { it.toDouble() }
            val dx = x2 - x1
            val dy = y2 - y1
            val shades = listOf(0.2, 0.6, 0.9)
            val xs = listOf(t.ax, t.bx, t.cx)
            val ys = listOf(t.ay, t.by, t.cy)
            for (i in 0..2) {
                val offset = ((xs[i] - x1) * dx + (ys[i] - y1) * dy) / (dx * dx + dy * dy)
                val expected = (shades[i] - 0.2) / 0.7
                (abs(offset - expected) < 0.01) shouldBe true
            }
        }

        "the preview triangle budget equals the SVG warn threshold" {
            PreviewMeshing.MAX_PREVIEW_TRIANGLES shouldBe RenderLimits.SVG_TRIANGLE_WARN_THRESHOLD
        }
    })
