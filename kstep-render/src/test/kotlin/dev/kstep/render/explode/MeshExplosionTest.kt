package dev.kstep.render.explode

import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.TriangleMesh
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The shared offsets of the exploded view (ADR-0152, ADR-0229). */
class MeshExplosionTest :
    StringSpec({
        // One triangle per part, shifted along x.
        fun triangle(x: Double) = doubleArrayOf(x, 0.0, 0.0, x + 1.0, 0.0, 0.0, x, 1.0, 0.0)

        fun mesh(vararg xs: Double): ColoredMesh =
            MeshComposition.mergeColored(xs.map { PlacedMesh(TriangleMesh(triangle(it))) })

        fun part(
            index: Int,
            x: Double,
            centroid: DoubleArray? = null,
            count: Int = 1,
        ) = ExplodePart(index, count, doubleArrayOf(x, 0.0, 0.0), doubleArrayOf(x + 1.0, 1.0, 0.0), centroid)

        fun xOf(
            mesh: ColoredMesh,
            part: Int,
        ) = mesh.mesh.coordinates[part * 9]

        "two parts move apart by their distance from the centre" {
            val parts = listOf(part(0, 0.0), part(1, 10.0))
            val vectors = MeshExplosion.vectors(parts)
            vectors.spreads shouldBe true
            vectors.delta.map { it[0] } shouldBe listOf(-5.0, 5.0)
            val original = mesh(0.0, 10.0)
            val result = MeshExplosion.explode(original, parts, vectors, 1.0)
            xOf(result.mesh, 0) shouldBe -5.0
            xOf(result.mesh, 1) shouldBe 15.0
            xOf(MeshExplosion.explode(original, parts, vectors, 0.5).mesh, 1) shouldBe 12.5
            xOf(original, 1) shouldBe 10.0
        }

        "of three parts the one in the middle stays" {
            val parts = listOf(part(0, 0.0), part(1, 10.0), part(2, 20.0))
            val result =
                MeshExplosion.explode(mesh(0.0, 10.0, 20.0), parts, MeshExplosion.vectors(parts), 1.0)
            result.offsets[1] shouldBe null
            result.offsets.map { it?.get(0) } shouldBe listOf(-10.0, null, 10.0)
            xOf(result.mesh, 1) shouldBe 10.0
        }

        "a factor that is not above 0, or not finite, returns the given mesh" {
            val parts = listOf(part(0, 0.0), part(1, 10.0))
            val original = mesh(0.0, 10.0)
            for (factor in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
                val result = MeshExplosion.explode(original, parts, MeshExplosion.vectors(parts), factor)
                (result.mesh === original) shouldBe true
                result.offsets shouldBe listOf(null, null)
            }
        }

        "equal centres do not spread" {
            val parts = listOf(part(0, 3.0), part(1, 3.0))
            val vectors = MeshExplosion.vectors(parts)
            vectors.spreads shouldBe false
            val original = mesh(3.0, 3.0)
            (MeshExplosion.explode(original, parts, vectors, 1.0).mesh === original) shouldBe true
        }

        "a part with a non-finite box is left out and does not move" {
            for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
                val parts = listOf(part(0, 0.0), part(1, 10.0), part(2, bad))
                val vectors = MeshExplosion.vectors(parts)
                vectors.delta.map { it[0] } shouldBe listOf(-5.0, 5.0, 0.0)
            }
        }

        "large coordinates do not overflow" {
            for (size in listOf(1e30, 1e200)) {
                val vectors = MeshExplosion.vectors(listOf(part(0, -size), part(1, size)))
                vectors.delta.all { d -> d.all { it.isFinite() } } shouldBe true
                vectors.spreads shouldBe true
            }
        }

        "a part whose move would leave the finite range stays as a whole" {
            val parts = listOf(part(0, -1e308), part(1, 1e308))
            val original = mesh(-1e308, 1e308)
            val result = MeshExplosion.explode(original, parts, MeshExplosion.vectors(parts), 1.0)
            (result.mesh === original) shouldBe true
            result.offsets shouldBe listOf(null, null)
        }

        "a non-finite centroid keeps the part in place" {
            val parts = listOf(part(0, 0.0, doubleArrayOf(Double.NaN, 0.0, 0.0)), part(1, 10.0))
            val result = MeshExplosion.explode(mesh(0.0, 10.0), parts, MeshExplosion.vectors(parts), 1.0)
            result.offsets[0] shouldBe null
            xOf(result.mesh, 0) shouldBe 0.0
            xOf(result.mesh, 1) shouldBe 15.0
        }

        "a part without triangles moves nothing" {
            val parts =
                listOf(part(0, 0.0), ExplodePart(1, 0, doubleArrayOf(10.0, 0.0, 0.0), doubleArrayOf(11.0, 1.0, 0.0)))
            val original = mesh(0.0)
            val result = MeshExplosion.explode(original, parts, MeshExplosion.vectors(parts), 1.0)
            xOf(result.mesh, 0) shouldBe -5.0
            result.mesh.mesh.triangleCount shouldBe 1
        }
    })
