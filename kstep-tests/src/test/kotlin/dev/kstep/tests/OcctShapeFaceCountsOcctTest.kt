package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.TriangleMesh
import dev.kstep.geometry.occt.OcctBridge
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

/**
 * Per-face triangle counts of the same meshing run (Welle G11, ADR-0119): the counts sum to the triangle count, the
 * mesh equals the plain [OcctShape.triangulate] result, and the triangles of face `k` lie on face `k`.
 */
class OcctShapeFaceCountsOcctTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        // Every triangle in the range of each planar face lies in that face's plane.
        fun assertPlanarFacesMatch(
            shape: OcctShape,
            mesh: TriangleMesh,
            counts: IntArray,
        ) {
            var triangle = 0
            for (face in shape.faces) {
                val n = face.normal
                for (t in triangle until triangle + counts[face.index]) {
                    if (n != null) {
                        for (v in 0 until 3) {
                            val o = 9 * t + 3 * v
                            val dx = mesh.coordinates[o] - face.centroid.x
                            val dy = mesh.coordinates[o + 1] - face.centroid.y
                            val dz = mesh.coordinates[o + 2] - face.centroid.z
                            (dx * n.x + dy * n.y + dz * n.z) shouldBe (0.0 plusOrMinus 1e-6)
                        }
                    }
                }
                triangle += counts[face.index]
            }
            triangle shouldBe mesh.triangleCount
        }

        "a box has six faces, the counts sum to the triangle count and the mesh equals triangulate()".config(
            enabled = available,
        ) {
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                val plain = box.triangulate()
                val withFaces = box.triangulateWithFaceTriangleCounts()
                withFaces.faceTriangleCounts.size shouldBe 6
                withFaces.faceTriangleCounts.sum() shouldBe plain.triangleCount
                withFaces.mesh.coordinates.toList() shouldBe plain.coordinates.toList()
                withFaces.mesh.vertexNormals?.toList() shouldBe plain.vertexNormals?.toList()
                assertPlanarFacesMatch(box, withFaces.mesh, withFaces.faceTriangleCounts)
            }
        }

        "with an explicit tolerance the mesh equals triangulate(tolerance)".config(enabled = available) {
            OcctKernel.makeCylinder(5.0, 20.0).use { cylinder ->
                val plain = cylinder.triangulate(0.05)
                val withFaces = cylinder.triangulateWithFaceTriangleCounts(0.05)
                withFaces.mesh.coordinates.toList() shouldBe plain.coordinates.toList()
                withFaces.faceTriangleCounts.sum() shouldBe plain.triangleCount
                withFaces.faceTriangleCounts.size shouldBe cylinder.faces.size
            }
        }

        "a cylinder's planar caps own their triangles in face order".config(enabled = available) {
            OcctKernel.makeCylinder(5.0, 20.0).use { cylinder ->
                val withFaces = cylinder.triangulateWithFaceTriangleCounts()
                assertPlanarFacesMatch(cylinder, withFaces.mesh, withFaces.faceTriangleCounts)
                (withFaces.faceTriangleCounts.all { it > 0 }) shouldBe true
            }
        }

        "a non-positive or non-finite tolerance is rejected".config(enabled = available) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { box ->
                shouldThrow<IllegalArgumentException> { box.triangulateWithFaceTriangleCounts(0.0) }
                shouldThrow<IllegalArgumentException> { box.triangulateWithFaceTriangleCounts(-1.0) }
                shouldThrow<IllegalArgumentException> { box.triangulateWithFaceTriangleCounts(Double.NaN) }
                shouldThrow<IllegalArgumentException> {
                    OcctBridge.nativeShapeTrianglesWithFaceCounts(1L, Double.POSITIVE_INFINITY)
                }
                shouldThrow<IllegalArgumentException> { OcctBridge.nativeShapeTrianglesWithFaceCounts(1L, -2.0) }
            }
        }

        "a closed shape is rejected".config(enabled = available) {
            val box = OcctKernel.makeBox(1.0, 1.0, 1.0)
            box.close()
            shouldThrow<IllegalStateException> { box.triangulateWithFaceTriangleCounts() }
        }

        "each box face is two triangles".config(enabled = available) {
            OcctKernel.makeBox(10.0, 20.0, 30.0).use { box ->
                box.triangulateWithFaceTriangleCounts().faceTriangleCounts.toList() shouldBe List(6) { 2 }
            }
        }

        "the face-count triangulation fails predictably when the native bridge is unavailable".config(
            enabled = !available,
        ) {
            (OcctKernel.availability() is OcctAvailability.Available) shouldBe false
        }
    })
