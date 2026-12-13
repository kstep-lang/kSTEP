package dev.kstep.geometry

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

class ColoredMeshCoordinatesTest :
    StringSpec({
        val triangle = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        val normals = doubleArrayOf(0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0)
        val red = MeshColor(1.0, 0.0, 0.0)
        val blue = MeshColor(0.0, 0.0, 1.0)
        val mesh =
            MeshComposition.mergeColored(
                listOf(
                    PlacedMesh(TriangleMesh(triangle, normals), color = red),
                    PlacedMesh(TriangleMesh(triangle, normals), color = blue),
                ),
            )

        "withCoordinates keeps palette, triangle colours and normals and leaves the original alone".config(
            timeout = 60.seconds,
        ) {
            val moved = DoubleArray(mesh.mesh.coordinates.size) { mesh.mesh.coordinates[it] + 5.0 }
            val result = mesh.withCoordinates(moved)
            result.mesh.coordinates.toList() shouldBe moved.toList()
            result.mesh.vertexNormals!!.toList() shouldBe (normals + normals).toList()
            result.colorAt(0) shouldBe red
            result.colorAt(1) shouldBe blue
            mesh.mesh.coordinates.toList() shouldBe (triangle + triangle).toList()
        }

        "another size is refused".config(timeout = 60.seconds) {
            shouldThrow<IllegalArgumentException> { mesh.withCoordinates(DoubleArray(9)) }
        }
    })
