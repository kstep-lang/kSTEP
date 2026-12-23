package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.PathSegment
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.TriangleMesh
import dev.kstep.geometry.select.Point3
import dev.kstep.render.image.TriangleRasterizer
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.svg.TriangleSvgWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.math.sqrt

/**
 * ADR-0165 against a real OCCT: the finer preview mesh must not change what [OcctShape.triangulate] returns, must be
 * denser on curved parts, must fall back to the export mesh over budget, and must keep box edges sharp (per-face
 * normals). No cross-platform byte comparison: all comparisons happen within one run.
 */
class OcctSmoothPreviewMeshTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun sweptPipe(): OcctShape {
            val circle = ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(0.0, 0.0), 2.0)))
            val arc = PathSegment.Arc(Point3(20.0 * (1 - sqrt(0.5)), 0.0, 20.0 * sqrt(0.5)), Point3(20.0, 0.0, 20.0))
            return OcctKernel.sweepRegion(ProfileRegion(circle), SweepPath(Point3(0.0, 0.0, 0.0), listOf(arc)))
        }

        fun shapes(): List<() -> OcctShape> =
            listOf(
                { OcctKernel.makeCylinder(10.0, 30.0) },
                { OcctKernel.makeSphere(12.0) },
                { OcctKernel.makeTorus(10.0, 2.0) },
                { sweptPipe() },
            )

        fun same(
            a: TriangleMesh,
            b: TriangleMesh,
        ): Boolean =
            a.coordinates.contentEquals(b.coordinates) &&
                (a.vertexNormals?.contentEquals(b.vertexNormals ?: DoubleArray(0)) ?: (b.vertexNormals == null))

        "export meshing is independent of an earlier preview meshing of the same shape".config(enabled = available) {
            for (make in shapes()) {
                make().use { shape ->
                    val before = shape.triangulate()
                    shape.triangulateForPreview()
                    shape.triangulateForPreviewWithFaceTriangleCounts()
                    val after = shape.triangulate()
                    after.triangleCount shouldBe before.triangleCount
                    same(before, after) shouldBe true
                }
                make().use { fresh ->
                    // export of a shape that never saw a preview equals export after a preview
                    val untouched = fresh.triangulate()
                    make().use { other ->
                        other.triangulateForPreview()
                        same(untouched, other.triangulate()) shouldBe true
                    }
                }
            }
        }

        "the preview mesh is denser than the export mesh on curved parts".config(enabled = available) {
            for (make in shapes()) {
                make().use { shape ->
                    shape.triangulateForPreview().triangleCount shouldBeGreaterThan shape.triangulate().triangleCount
                }
            }
        }

        "the preview mesh with face counts keeps the layout: counts sum to the triangle count".config(
            enabled = available,
        ) {
            sweptPipe().use { shape ->
                val withFaces = shape.triangulateForPreviewWithFaceTriangleCounts()
                withFaces.faceTriangleCounts.sum() shouldBe withFaces.mesh.triangleCount
                withFaces.mesh.triangleCount shouldBe shape.triangulateForPreview().triangleCount
                withFaces.mesh.hasVertexNormals shouldBe true
            }
        }

        "over budget the preview falls back to exactly the export mesh".config(enabled = available) {
            OcctKernel.makeSphere(12.0).use { shape ->
                val export = shape.triangulate()
                val fine = shape.triangulateForPreview()
                (fine.triangleCount > 10) shouldBe true
                same(shape.triangulateForPreviewOrCoarse(maxTriangles = 10), export) shouldBe true
                val counted = shape.triangulateForPreviewWithFaceTriangleCountsOrCoarse(maxTriangles = 10)
                same(counted.mesh, export) shouldBe true
                counted.faceTriangleCounts.sum() shouldBe export.triangleCount
                // within budget the fine mesh is kept
                same(shape.triangulateForPreviewOrCoarse(), fine) shouldBe true
            }
        }

        "an invalid tolerance is rejected by the preview variants, not swallowed by the fallback".config(
            enabled = available,
        ) {
            OcctKernel.makeBox(10.0, 10.0, 10.0).use { shape ->
                shouldThrow<IllegalArgumentException> { shape.triangulateForPreview(-1.0) }
                shouldThrow<IllegalArgumentException> { shape.triangulateForPreviewOrCoarse(Double.NaN) }
                shouldThrow<IllegalArgumentException> { shape.triangulateForPreviewWithFaceTriangleCounts(0.0) }
            }
        }

        "a box keeps three clearly separated face shades in PNG and SVG (normals stay per face)".config(
            enabled = available,
        ) {
            OcctKernel.makeBox(20.0, 20.0, 20.0).use { box ->
                val mesh = box.triangulateForPreview()
                val triangles = MeshProjection.project(mesh, 800.0, 600.0)
                val shades = triangles.map { it.shade }.distinct().sorted()
                // three visible faces, each a flat shade: no smoothing across the sharp edges
                (shades.size >= 3) shouldBe true
                triangles.none { it.isSmoothShaded } shouldBe true
                val separated = shades.zipWithNext().all { (a, b) -> b - a > 0.02 }
                separated shouldBe true
                val svg = TriangleSvgWriter.render(triangles, 800, 600)
                svg.contains("linearGradient") shouldBe false
                TriangleRasterizer.render(triangles, 800, 600).width shouldBe 800
            }
        }

        "a sphere preview is drawn with gradients in SVG".config(enabled = available) {
            OcctKernel.makeSphere(12.0).use { sphere ->
                val triangles = MeshProjection.project(sphere.triangulateForPreview(), 800.0, 600.0)
                val svg = TriangleSvgWriter.render(triangles, 800, 600)
                svg.contains("<linearGradient") shouldBe true
                Regex("<linearGradient").findAll(svg).count() shouldBe triangles.count { it.isSmoothShaded }
            }
        }
    })
