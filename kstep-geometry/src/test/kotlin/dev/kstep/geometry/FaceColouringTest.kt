package dev.kstep.geometry

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The pure mapping step of [FaceColouring] with fake counts, no native code (ADR-0123). */
class FaceColouringTest :
    StringSpec({
        val red = MeshColor(1.0, 0.0, 0.0)
        val mesh = TriangleMesh(DoubleArray(9 * 5))
        val counts = intArrayOf(2, 2, 1)

        "consistent colours map without warnings" {
            val mapped = FaceColouring.mapFaceColours(mesh, counts, mapOf(1 to red))
            mapped.warnings shouldBe emptyList()
            mapped.coloring!!.colorOf(1) shouldBe red
            mapped.coloring!!.colorOf(0) shouldBe null
        }

        "an empty colour map gives no colouring and no warning" {
            val mapped = FaceColouring.mapFaceColours(mesh, counts, emptyMap())
            mapped.coloring shouldBe null
            mapped.warnings shouldBe emptyList()
        }

        "out-of-range indices warn once each, ascending, and are dropped" {
            val mapped = FaceColouring.mapFaceColours(mesh, counts, mapOf(9 to red, 0 to red, 3 to red), "p: ")
            mapped.warnings shouldBe
                listOf(
                    "p: face style index 3 is outside the shape's 3 faces and is not drawn.",
                    "p: face style index 9 is outside the shape's 3 faces and is not drawn.",
                )
            mapped.coloring!!.colorOf(0) shouldBe red
        }

        "only out-of-range indices give no colouring" {
            val mapped = FaceColouring.mapFaceColours(mesh, counts, mapOf(7 to red))
            mapped.coloring shouldBe null
            mapped.warnings.size shouldBe 1
        }

        "counts that do not add up to the mesh give no colouring and a warning" {
            val mapped = FaceColouring.mapFaceColours(mesh, intArrayOf(1, 1), mapOf(0 to red))
            mapped.coloring shouldBe null
            mapped.warnings shouldBe
                listOf("kstep render: face colours could not be mapped to the mesh and are not drawn.")
        }

        "negative counts never throw" {
            val mapped = FaceColouring.mapFaceColours(mesh, intArrayOf(-1, 6), mapOf(0 to red))
            mapped.coloring shouldBe null
        }
    })
