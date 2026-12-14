package dev.kstep.geometry

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private fun triangle(z: Double) = doubleArrayOf(0.0, 0.0, z, 1.0, 0.0, z, 0.0, 1.0, z)

class ColoredMeshDerivedTest :
    StringSpec({
        val red = MeshColor(1.0, 0.0, 0.0)
        val blue = MeshColor(0.0, 0.0, 1.0)
        val mesh =
            MeshComposition.mergeColored(
                listOf(
                    PlacedMesh(TriangleMesh(triangle(0.0)), color = red),
                    PlacedMesh(TriangleMesh(triangle(1.0)), color = blue),
                ),
            )

        "each triangle takes the colour of its source and the source mesh is unchanged" {
            val before = mesh.mesh.coordinates.copyOf()
            val coordinates = triangle(2.0) + triangle(3.0) + triangle(4.0)
            val derived = mesh.derived(coordinates, null, intArrayOf(1, 0, 1))
            derived.mesh.triangleCount shouldBe 3
            derived.colorAt(0) shouldBe blue
            derived.colorAt(1) shouldBe red
            derived.colorAt(2) shouldBe blue
            mesh.mesh.coordinates.contentEquals(before) shouldBe true
            mesh.mesh.triangleCount shouldBe 2
        }

        "an empty set is allowed" {
            mesh.derived(DoubleArray(0), null, IntArray(0)).mesh.triangleCount shouldBe 0
        }

        "sizes and indices are checked" {
            shouldThrow<IllegalArgumentException> { mesh.derived(triangle(0.0), null, intArrayOf(0, 1)) }
            shouldThrow<IllegalArgumentException> { mesh.derived(triangle(0.0), null, intArrayOf(2)) }
            shouldThrow<IllegalArgumentException> { mesh.derived(triangle(0.0), null, intArrayOf(-1)) }
            shouldThrow<IllegalArgumentException> { mesh.derived(triangle(0.0), DoubleArray(3), intArrayOf(0)) }
        }
    })
