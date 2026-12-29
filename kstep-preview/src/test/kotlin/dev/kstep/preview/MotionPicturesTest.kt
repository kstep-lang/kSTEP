package dev.kstep.preview

import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.Placement
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.mesh.MeshProjection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO

/** ADR-0228, ADR-0229: posing and drawing the pictures of one motion, without OCCT. */
class MotionPicturesTest :
    StringSpec({
        // Two parts of one front-facing triangle each, the normals along +z.
        val triangle = doubleArrayOf(0.0, 0.0, 0.0, 10.0, 0.0, 0.0, 0.0, 10.0, 0.0)
        val normals = DoubleArray(9) { if (it % 3 == 2) 1.0 else 0.0 }
        val mesh = TriangleMesh(triangle + triangle, normals + normals)
        val base =
            MeshComposition.mergeColored(
                listOf(
                    PlacedMesh(TriangleMesh(triangle, normals), color = MeshColor(1.0, 0.0, 0.0)),
                    PlacedMesh(TriangleMesh(triangle, normals), color = MeshColor(0.0, 1.0, 0.0)),
                ),
            )
        val spans =
            listOf(
                PartSpan("a", 0, 1, Placement.IDENTITY, MeshColor.NEUTRAL),
                PartSpan("b", 1, 1, Placement.IDENTITY, MeshColor.NEUTRAL),
            )
        // 90 degrees about x, then 100 along x.
        val turn = doubleArrayOf(1.0, 0.0, 0.0, 100.0, 0.0, 0.0, -1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)

        fun freedom(matrices: List<DoubleArray>) =
            PreviewFreedom(
                joint = "j",
                unit = "mm",
                joints = emptyList(),
                held = emptyList(),
                limited = emptyList(),
                groups = 1,
                partGroup = intArrayOf(-1, 0),
                stops = matrices.mapIndexed { i, m -> PreviewStop(i.toDouble(), listOf(m)) },
            )

        "a moving part is turned and shifted, its normals only turned, a resting part unchanged" {
            val moved = movedMesh(base, spans, intArrayOf(-1, 0), PreviewStop(1.0, listOf(turn)))
            val c = moved.mesh.coordinates
            c.copyOfRange(0, 9).toList() shouldBe triangle.toList()
            c.copyOfRange(9, 18).toList() shouldBe
                listOf(100.0, 0.0, 0.0, 110.0, 0.0, 0.0, 100.0, 0.0, 10.0)
            val n = moved.mesh.vertexNormals!!
            n.copyOfRange(0, 9).toList() shouldBe normals.toList()
            n.copyOfRange(9, 12).toList() shouldBe listOf(0.0, -1.0, 0.0)
            moved.colorAt(0) shouldBe MeshColor(1.0, 0.0, 0.0)
            moved.colorAt(1) shouldBe MeshColor(0.0, 1.0, 0.0)
            base.mesh.coordinates.toList() shouldBe mesh.coordinates.toList()
        }

        "one picture per stop, in order and of the requested size" {
            val got = ArrayList<Pair<Int, ByteArray>>()
            val shift = identity.copyOf().also { it[3] = 40.0 }
            writeMotionPictures(base, spans, freedom(listOf(identity, shift, turn)), 64, 48) { i, png ->
                got += i to png
            }
            got.map { it.first } shouldBe listOf(0, 1, 2)
            for ((_, png) in got) {
                val image = ImageIO.read(ByteArrayInputStream(png))
                image.width shouldBe 64
                image.height shouldBe 48
            }
            got[0].second.contentEquals(got[1].second) shouldBe false
        }

        "a motion is drawn exactly as with the union box of all poses (ADR-0229 refactor guard)" {
            val stops = listOf(identity, identity.copyOf().also { it[3] = 40.0 }, turn)
            val posed =
                stops.mapIndexed { i, m ->
                    val stop = PreviewStop(i.toDouble(), listOf(m))
                    movedMesh(base, spans, intArrayOf(-1, 0), stop)
                }
            val box = posed.map { MeshProjection.screenBox(it.mesh)!! }.reduce { a, b -> a.union(b) }
            val expected = posed.map { MeshPreview.pngBytes(MeshProjection.project(it, 64.0, 48.0, box), 64, 48) }
            val got = ArrayList<ByteArray>()
            writeMotionPictures(base, spans, freedom(stops), 64, 48) { _, png -> got += png }
            got.size shouldBe expected.size
            for (i in got.indices) got[i].contentEquals(expected[i]) shouldBe true
        }

        "an exception of the sink reaches the caller unchanged and ends the run" {
            var calls = 0
            val failure = IOException("disk full")
            val thrown =
                shouldThrow<IOException> {
                    writeMotionPictures(base, spans, freedom(listOf(identity, turn)), 64, 48) { _, _ ->
                        calls++
                        throw failure
                    }
                }
            (thrown === failure) shouldBe true
            calls shouldBe 1
        }
    })
