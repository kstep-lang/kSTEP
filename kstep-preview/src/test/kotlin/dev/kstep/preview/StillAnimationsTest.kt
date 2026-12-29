package dev.kstep.preview

import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.Placement
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.explode.MeshExplosion
import dev.kstep.render.mesh.MeshProjection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

private const val TRIANGLES = 8

/** A closed octahedron with outward faces; the top or bottom apex is the third corner of every triangle. */
private fun octahedron(
    x: Double,
    y: Double = 0.0,
    z: Double = 0.0,
    radius: Double = 10.0,
    height: Double = 40.0,
): TriangleMesh {
    val values = ArrayList<Double>()
    for (sz in listOf(1.0, -1.0)) {
        for (sy in listOf(1.0, -1.0)) {
            for (sx in listOf(1.0, -1.0)) {
                val a = doubleArrayOf(x + sx * radius, y, z)
                val b = doubleArrayOf(x, y + sy * radius, z)
                val apex = doubleArrayOf(x, y, z + sz * height)
                val corners = if (sx * sy * sz > 0) listOf(a, b, apex) else listOf(b, a, apex)
                for (corner in corners) values.addAll(corner.toList())
            }
        }
    }
    return TriangleMesh(values.toDoubleArray(), null)
}

private fun merged(vararg meshes: TriangleMesh): ColoredMesh =
    MeshComposition.mergeColored(meshes.map { PlacedMesh(it, color = MeshColor(1.0, 0.0, 0.0)) })

private fun spans(count: Int) =
    List(count) { PartSpan("p$it", it * TRIANGLES, TRIANGLES, Placement.IDENTITY, MeshColor.NEUTRAL) }

/** Every corner of every picture lies inside the canvas, with the margin of the projection. */
private fun requireInside(
    sequence: PictureSequence,
    width: Int,
    height: Int,
) {
    val box = sequence.commonBox()!!
    val mx = width * MeshProjection.MARGIN_FRACTION - 1e-6
    val my = height * MeshProjection.MARGIN_FRACTION - 1e-6
    for (i in 0 until sequence.count) {
        for (t in sequence.triangles(i, width, height, box)) {
            withClue("picture $i") {
                for (x in listOf(t.ax, t.bx, t.cx)) (x in mx..width - mx) shouldBe true
                for (y in listOf(t.ay, t.by, t.cy)) (y in my..height - my) shouldBe true
            }
        }
    }
}

/** ADR-0229: the explosion and the turntable, without OCCT. */
class StillAnimationsTest :
    StringSpec({
        val limit = 60.seconds
        val base = merged(octahedron(0.0), octahedron(30.0), octahedron(90.0, 5.0, 7.0))

        "an explosion starts assembled and ends at 100 percent in even steps".config(timeout = limit) {
            val plan = explosionPlan(base, spans(3), 3)
            plan.parts shouldBe 3
            plan.moving shouldBe 3
            plan.sequence.count shouldBe 3
            val parts = explodeParts(base, spans(3))
            val vectors = MeshExplosion.vectors(parts)
            val original = base.mesh.coordinates.toList()
            plan.sequence
                .mesh(0)
                .mesh.coordinates
                .toList() shouldBe original
            for ((index, factor) in listOf(1 to 0.5, 2 to 1.0)) {
                val expected =
                    MeshExplosion
                        .explode(base, parts, vectors, factor)
                        .mesh.mesh.coordinates
                        .toList()
                plan.sequence
                    .mesh(index)
                    .mesh.coordinates
                    .toList() shouldBe expected
                (expected == original) shouldBe false
            }
            base.mesh.coordinates.toList() shouldBe original
        }

        "a span without triangles is not a part".config(timeout = limit) {
            val empty = PartSpan("gone", 2 * TRIANGLES, 0, Placement.IDENTITY, MeshColor.NEUTRAL)
            explodeParts(merged(octahedron(0.0), octahedron(30.0)), spans(2) + empty).size shouldBe 2
        }

        "an explosion that cannot be shown is refused with its reason".config(timeout = limit) {
            fun reason(
                mesh: ColoredMesh,
                parts: Int,
            ) = shouldThrow<AnimationRefused> { explosionPlan(mesh, spans(parts), 3) }.message!!

            reason(merged(octahedron(0.0)), 1) shouldContain "at least two placed parts"
            reason(merged(octahedron(3.0), octahedron(3.0)), 2) shouldContain "share one centre"
            reason(merged(octahedron(0.0), octahedron(Double.NaN)), 2) shouldContain "could not be computed"
            reason(merged(octahedron(-1e308), octahedron(1e308)), 2) shouldContain "could not be computed"
        }

        "the azimuths of a turntable make one turn without a double picture".config(timeout = limit) {
            for (count in listOf(2, 7, 150)) {
                val angles = List(count) { turntableAzimuth(it, count) }
                angles.first() shouldBe 45.0
                angles.map { it % 360.0 }.toSet().size shouldBe count
                for (i in 1 until count) (angles[i] - angles[i - 1]) shouldBe (360.0 / count plusOrMinus 1e-9)
                (angles.last() < angles.first() + 360.0) shouldBe true
            }
        }

        "a turntable neither shakes nor rescales: the axis stays in place in every picture".config(timeout = limit) {
            val sequence = turntableSequence(merged(octahedron(1000.0, -500.0, 300.0)), 24)
            val box = sequence.commonBox()!!
            val apexes = HashMap<Boolean, MutableList<Pair<Double, Double>>>()
            for (i in 0 until sequence.count) {
                for (t in sequence.triangles(i, 320, 240, box)) {
                    // The first four triangles of the octahedron share the top apex.
                    apexes.getOrPut(t.sourceIndex < TRIANGLES / 2) { ArrayList() }.add(t.cx to t.cy)
                }
            }
            apexes.size shouldBe 2
            for (points in apexes.values) {
                for ((x, y) in points) {
                    x shouldBe (160.0 plusOrMinus 1e-6)
                    y shouldBe (points.first().second plusOrMinus 1e-6)
                }
            }
        }

        "nothing is cut off, in landscape and in portrait".config(timeout = limit) {
            for ((width, height) in listOf(320 to 200, 200 to 320)) {
                requireInside(turntableSequence(base, 16), width, height)
                requireInside(explosionPlan(base, spans(3), 5).sequence, width, height)
            }
        }

        "one part can turn, an empty or broken mesh cannot".config(timeout = limit) {
            val got = ArrayList<ByteArray>()
            turntableSequence(merged(octahedron(5.0)), 4).write(64, 48) { _, png -> got += png } shouldBe true
            got.size shouldBe 4
            for (bad in listOf(merged(TriangleMesh(DoubleArray(0), null)), merged(octahedron(Double.NaN)))) {
                shouldThrow<AnimationRefused> { turntableSequence(bad, 4) }
            }
        }

        "a sequence that shows nothing reaches no sink".config(timeout = limit) {
            val flat = merged(TriangleMesh(DoubleArray(9), null))
            var calls = 0
            PictureSequence(3) { flat }.write(64, 48) { _, _ -> calls++ } shouldBe false
            calls shouldBe 0
        }

        "an exception of the sink reaches the caller unchanged".config(timeout = limit) {
            val failure = IOException("disk full")
            val thrown =
                shouldThrow<IOException> { turntableSequence(base, 4).write(64, 48) { _, _ -> throw failure } }
            (thrown === failure) shouldBe true
        }
    })
