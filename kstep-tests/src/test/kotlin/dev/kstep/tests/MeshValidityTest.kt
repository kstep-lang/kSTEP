package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/** Hand-made meshes for [MeshValidity] (ADR-0122). Needs no OCCT. */
class MeshValidityTest :
    StringSpec({
        // unit cube, outward counter-clockwise triangles
        val corners =
            arrayOf(
                doubleArrayOf(0.0, 0.0, 0.0),
                doubleArrayOf(1.0, 0.0, 0.0),
                doubleArrayOf(1.0, 1.0, 0.0),
                doubleArrayOf(0.0, 1.0, 0.0),
                doubleArrayOf(0.0, 0.0, 1.0),
                doubleArrayOf(1.0, 0.0, 1.0),
                doubleArrayOf(1.0, 1.0, 1.0),
                doubleArrayOf(0.0, 1.0, 1.0),
            )
        val cubeTriangles =
            listOf(
                intArrayOf(0, 2, 1),
                intArrayOf(0, 3, 2),
                intArrayOf(4, 5, 6),
                intArrayOf(4, 6, 7),
                intArrayOf(0, 1, 5),
                intArrayOf(0, 5, 4),
                intArrayOf(1, 2, 6),
                intArrayOf(1, 6, 5),
                intArrayOf(2, 3, 7),
                intArrayOf(2, 7, 6),
                intArrayOf(3, 0, 4),
                intArrayOf(3, 4, 7),
            )

        fun soup(
            triangles: List<IntArray>,
            c: Array<DoubleArray> = corners,
        ) = triangles.flatMap { t -> t.flatMap { c[it].toList() } }.toDoubleArray()

        "a closed cube has no defects, no self-intersection and volume 1" {
            val mesh = MeshValidity.weld(soup(cubeTriangles), 1e-9)
            mesh.vertices.size / 3 shouldBe 8
            MeshValidity.edgeDefects(mesh.triangles) shouldBe EdgeDefects(0, 0, 0)
            MeshValidity.selfIntersections(mesh.vertices, mesh.triangles, 1e-9) shouldBe 0
            MeshValidity.signedVolume(mesh.vertices, mesh.triangles) shouldBe (1.0 plusOrMinus 1e-12)
        }

        "a cube without one triangle has open edges" {
            val mesh = MeshValidity.weld(soup(cubeTriangles.drop(1)), 1e-9)
            MeshValidity.edgeDefects(mesh.triangles).open shouldNotBe 0
        }

        "a triangle with the wrong orientation is misoriented" {
            val flipped = cubeTriangles.mapIndexed { i, t -> if (i == 0) intArrayOf(t[0], t[2], t[1]) else t }
            val mesh = MeshValidity.weld(soup(flipped), 1e-9)
            MeshValidity.edgeDefects(mesh.triangles).misoriented shouldNotBe 0
        }

        "two cubes that interpenetrate in one soup intersect themselves" {
            val shifted = Array(8) { doubleArrayOf(corners[it][0] + 0.5, corners[it][1] + 0.4, corners[it][2] + 0.3) }
            val both = soup(cubeTriangles) + soup(cubeTriangles, shifted)
            val mesh = MeshValidity.weld(both, 1e-9)
            MeshValidity.selfIntersections(mesh.vertices, mesh.triangles, 1e-9) shouldBe 1
            MeshValidity.selfIntersections(mesh.vertices, mesh.triangles, 1e-9, limit = 100) shouldNotBe 0
        }

        "two cubes that only touch do not intersect" {
            val shifted = Array(8) { doubleArrayOf(corners[it][0] + 2.0, corners[it][1], corners[it][2]) }
            val mesh = MeshValidity.weld(soup(cubeTriangles) + soup(cubeTriangles, shifted), 1e-9)
            MeshValidity.selfIntersections(mesh.vertices, mesh.triangles, 1e-9) shouldBe 0
        }
    })
