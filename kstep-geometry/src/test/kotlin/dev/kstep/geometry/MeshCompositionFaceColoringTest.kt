package dev.kstep.geometry

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private val BASE = MeshColor(0.1, 0.2, 0.9)
private val RED = MeshColor(1.0, 0.0, 0.0)
private val GREEN = MeshColor(0.0, 1.0, 0.0)
private val GLASS = MeshColor(1.0, 0.0, 0.0, 0.4)

/** [n] distinct, non-degenerate triangles, offset along x so each one is recognisable. */
private fun meshOf(n: Int): TriangleMesh {
    val c = DoubleArray(9 * n)
    for (t in 0 until n) {
        val o = 9 * t
        c[o] = t * 2.0
        c[o + 3] = t * 2.0 + 1.0
        c[o + 7] = 1.0
    }
    return TriangleMesh(c)
}

class MeshCompositionFaceColoringTest :
    StringSpec({
        "face ranges follow the cumulative counts: only face 1 coloured" {
            val part = PlacedMesh(meshOf(6), color = BASE)
            val fc = PartFaceColoring(intArrayOf(2, 3, 1), mapOf(1 to RED))
            val merged = MeshComposition.mergeColored(listOf(part), listOf(fc))
            val colors = (0 until 6).map { merged.colorAt(it) }
            colors shouldBe listOf(BASE, BASE, RED, RED, RED, BASE)
        }

        "precedence: face colour beats part colour, part colour beats NEUTRAL on remaining faces" {
            val coloured = PlacedMesh(meshOf(2), color = BASE)
            val neutral = PlacedMesh(meshOf(2))
            val fc = PartFaceColoring(intArrayOf(1, 1), mapOf(0 to RED))
            val merged = MeshComposition.mergeColored(listOf(coloured, neutral), listOf(fc, fc))
            merged.colorAt(0) shouldBe RED
            merged.colorAt(1) shouldBe BASE
            merged.colorAt(2) shouldBe RED
            merged.colorAt(3) shouldBe MeshColor.NEUTRAL
        }

        "alpha of a face colour is kept unchanged" {
            val part = PlacedMesh(meshOf(2), color = BASE)
            val fc = PartFaceColoring(intArrayOf(1, 1), mapOf(1 to GLASS))
            val merged = MeshComposition.mergeColored(listOf(part), listOf(fc))
            merged.colorAt(1) shouldBe GLASS
            merged.colorAt(1).a shouldBe 0.4
        }

        "palette deduplicates by value" {
            val a = PlacedMesh(meshOf(2), color = BASE)
            val b = PlacedMesh(meshOf(2), color = BASE)
            val fc = PartFaceColoring(intArrayOf(1, 1), mapOf(0 to RED, 1 to MeshColor(1.0, 0.0, 0.0)))
            val merged = MeshComposition.mergeColored(listOf(a, b), listOf(fc, null))
            merged.colorAt(0) shouldBe RED
            merged.colorAt(1) shouldBe RED
            merged.colorAt(2) shouldBe BASE
            merged.colorAt(3) shouldBe BASE
        }

        "null or empty face colours reproduce the old mergeColored exactly" {
            val parts =
                listOf(
                    PlacedMesh(meshOf(3), Placement.translation(1.0, 2.0, 3.0), BASE),
                    PlacedMesh(meshOf(2), color = GREEN),
                    PlacedMesh(meshOf(1), color = BASE),
                )
            val old = MeshComposition.mergeColored(parts)
            val empty = PartFaceColoring(intArrayOf(1, 1, 1), emptyMap())
            val new = MeshComposition.mergeColored(parts, listOf(null, empty, null))
            new.mesh.coordinates.toList() shouldBe old.mesh.coordinates.toList()
            for (t in 0 until old.mesh.triangleCount) new.colorAt(t) shouldBe old.colorAt(t)
        }

        "mixed null and coloured parts; placement does not change the assignment" {
            val moved = PlacedMesh(meshOf(3), Placement.translation(10.0, 0.0, 0.0), BASE)
            val still = PlacedMesh(meshOf(3), color = GREEN)
            val fc = PartFaceColoring(intArrayOf(1, 2), mapOf(1 to RED))
            val merged = MeshComposition.mergeColored(listOf(moved, still), listOf(fc, null))
            (0 until 6).map { merged.colorAt(it) } shouldBe listOf(BASE, RED, RED, GREEN, GREEN, GREEN)
        }

        "outOfRangeFaceIndices lists keys beyond the face count" {
            val fc = PartFaceColoring(intArrayOf(1, 1), mapOf(0 to RED, 5 to RED, 2 to GREEN))
            fc.outOfRangeFaceIndices() shouldBe listOf(2, 5)
        }

        "isConsistentWith compares the sum with the triangle count" {
            val fc = PartFaceColoring(intArrayOf(2, 3), mapOf(0 to RED))
            fc.isConsistentWith(meshOf(5)) shouldBe true
            fc.isConsistentWith(meshOf(4)) shouldBe false
        }

        "inconsistent counts are rejected" {
            val fc = PartFaceColoring(intArrayOf(1, 1), mapOf(0 to RED))
            shouldThrow<IllegalArgumentException> {
                MeshComposition.mergeColored(listOf(PlacedMesh(meshOf(3))), listOf(fc))
            }
        }

        "negative counts, negative indices and size mismatch are rejected" {
            shouldThrow<IllegalArgumentException> { PartFaceColoring(intArrayOf(-1), emptyMap()) }
            shouldThrow<IllegalArgumentException> { PartFaceColoring(intArrayOf(1), mapOf(-1 to RED)) }
            shouldThrow<IllegalArgumentException> {
                MeshComposition.mergeColored(listOf(PlacedMesh(meshOf(1))), emptyList())
            }
        }

        "PartFaceColoring copies its inputs defensively" {
            val counts = intArrayOf(2)
            val colors = mutableMapOf(0 to RED)
            val fc = PartFaceColoring(counts, colors)
            counts[0] = 99
            colors.clear()
            fc.triangleCountOf(0) shouldBe 2
            fc.colorOf(0) shouldBe RED
        }

        "decodeTrianglesWithFaceCounts: layout without normals" {
            val raw = doubleArrayOf(2.0, 2.0) + DoubleArray(18) { it.toDouble() } + doubleArrayOf(1.0, 1.0)
            val r = decodeTrianglesWithFaceCounts(raw)
            r.mesh.triangleCount shouldBe 2
            r.mesh.vertexNormals shouldBe null
            r.faceTriangleCounts.toList() shouldBe listOf(1, 1)
            r.mesh.coordinates[17] shouldBe 17.0
        }

        "decodeTrianglesWithFaceCounts: layout with normals" {
            val raw =
                doubleArrayOf(1.0, 3.0) + DoubleArray(9) { it.toDouble() } + DoubleArray(9) { 100.0 + it } +
                    doubleArrayOf(0.0, 1.0, 0.0)
            val r = decodeTrianglesWithFaceCounts(raw)
            r.mesh.vertexNormals!![0] shouldBe 100.0
            r.faceTriangleCounts.toList() shouldBe listOf(0, 1, 0)
        }

        "decodeTrianglesWithFaceCounts: F=0 and N=0" {
            decodeTrianglesWithFaceCounts(doubleArrayOf(0.0, 0.0)).mesh.triangleCount shouldBe 0
            val r = decodeTrianglesWithFaceCounts(doubleArrayOf(0.0, 2.0, 0.0, 0.0))
            r.faceTriangleCounts.toList() shouldBe listOf(0, 0)
        }

        "decodeTrianglesWithFaceCounts: malformed payloads are rejected" {
            shouldThrow<IllegalStateException> { decodeTrianglesWithFaceCounts(doubleArrayOf(0.0)) }
            // wrong length
            shouldThrow<IllegalStateException> { decodeTrianglesWithFaceCounts(doubleArrayOf(1.0, 1.0, 0.0, 1.0)) }
            // sum != N
            shouldThrow<IllegalStateException> {
                decodeTrianglesWithFaceCounts(doubleArrayOf(1.0, 1.0) + DoubleArray(9) + doubleArrayOf(2.0))
            }
            // negative count
            shouldThrow<IllegalStateException> {
                decodeTrianglesWithFaceCounts(doubleArrayOf(0.0, 2.0, 1.0, -1.0))
            }
            // out of range headers
            shouldThrow<IllegalStateException> {
                decodeTrianglesWithFaceCounts(doubleArrayOf((OcctKernel.MAX_TRIANGLES + 1).toDouble(), 0.0))
            }
            shouldThrow<IllegalStateException> { decodeTrianglesWithFaceCounts(doubleArrayOf(0.5, 0.0)) }
            shouldThrow<IllegalStateException> { decodeTrianglesWithFaceCounts(doubleArrayOf(0.0, Double.NaN)) }
            shouldThrow<IllegalStateException> { decodeTrianglesWithFaceCounts(doubleArrayOf(0.0, -1.0)) }
        }
    })
