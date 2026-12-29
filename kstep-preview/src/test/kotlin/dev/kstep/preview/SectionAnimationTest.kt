package dev.kstep.preview

import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.Placement
import dev.kstep.geometry.TriangleMesh
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.section.UncapReason
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

/** A closed octahedron with outward faces, centred at ([x], 0, [z]). */
private fun solid(
    x: Double = 0.0,
    z: Double = 0.0,
): TriangleMesh {
    val values = ArrayList<Double>()
    for (sz in listOf(1.0, -1.0)) {
        for (sy in listOf(1.0, -1.0)) {
            for (sx in listOf(1.0, -1.0)) {
                val a = doubleArrayOf(x + sx * 10.0, 0.0, z)
                val b = doubleArrayOf(x, sy * 10.0, z)
                val apex = doubleArrayOf(x, 0.0, z + sz * 40.0)
                val corners = if (sx * sy * sz > 0) listOf(a, b, apex) else listOf(b, a, apex)
                for (corner in corners) values.addAll(corner.toList())
            }
        }
    }
    return TriangleMesh(values.toDoubleArray(), null)
}

/** An open wall at [x], facing the camera: it can be cut but never capped. */
private fun wall(x: Double = 40.0): TriangleMesh =
    TriangleMesh(
        doubleArrayOf(
            x,
            -10.0,
            -20.0,
            x,
            10.0,
            -20.0,
            x,
            10.0,
            20.0,
            x,
            -10.0,
            -20.0,
            x,
            10.0,
            20.0,
            x,
            -10.0,
            20.0,
        ),
        null,
    )

/** A closed prism whose section outline has more corners than a cap may have. */
private fun manySided(sides: Int = 12_000): TriangleMesh {
    val values = ArrayList<Double>(sides * 36)

    fun corner(
        i: Int,
        z: Double,
    ) = doubleArrayOf(10.0 * cos(2 * PI * (i % sides) / sides), 10.0 * sin(2 * PI * (i % sides) / sides), z)

    fun triangle(vararg corners: DoubleArray) = corners.forEach { values.addAll(it.toList()) }
    for (i in 0 until sides) {
        triangle(corner(i, -40.0), corner(i + 1, -40.0), corner(i + 1, 40.0))
        triangle(corner(i, -40.0), corner(i + 1, 40.0), corner(i, 40.0))
        triangle(doubleArrayOf(0.0, 0.0, 40.0), corner(i, 40.0), corner(i + 1, 40.0))
        triangle(doubleArrayOf(0.0, 0.0, -40.0), corner(i + 1, -40.0), corner(i, -40.0))
    }
    return TriangleMesh(values.toDoubleArray(), null)
}

private fun model(vararg meshes: TriangleMesh): Pair<ColoredMesh, List<PartSpan>> {
    val mesh = MeshComposition.mergeColored(meshes.map { PlacedMesh(it, color = MeshColor(1.0, 0.0, 0.0)) })
    var first = 0
    val spans =
        meshes.mapIndexed { i, m ->
            PartSpan("p$i", first, m.triangleCount, Placement.IDENTITY, MeshColor.NEUTRAL).also {
                first += m.triangleCount
            }
        }
    return mesh to spans
}

private fun plan(
    model: Pair<ColoredMesh, List<PartSpan>>,
    axis: SectionAxis = SectionAxis.Z,
    count: Int = 3,
    checkCancelled: () -> Unit = {},
) = sectionPlan(model.first, model.second, axis, count, checkCancelled)

private fun pictures(
    sequence: PictureSequence,
    width: Int = 160,
    height: Int = 120,
): List<List<Byte>> {
    val out = ArrayList<List<Byte>>()
    sequence.write(width, height) { _, png -> out += png.toList() } shouldBe true
    return out
}

private fun colours(png: List<Byte>): Set<Int> {
    val image = ImageIO.read(ByteArrayInputStream(png.toByteArray()))
    return image.getRGB(0, 0, image.width, image.height, null, 0, image.width).toSet()
}

/** ADR-0230: the moving section plane, without OCCT. */
class SectionAnimationTest :
    StringSpec({
        val limit = 60.seconds

        "the plane moves strictly inside the model from the top down".config(timeout = limit) {
            for ((min, max) in listOf(-40.0 to 40.0, 100.0 to 100.5, -1e307 to 1e307)) {
                for (count in listOf(2, 7)) {
                    val positions = List(count) { sectionPosition(it, count, min, max) }
                    withClue("$min..$max, $count") {
                        for (p in positions) (p > min && p < max) shouldBe true
                        for (i in 1 until count) (positions[i] < positions[i - 1]) shouldBe true
                    }
                }
            }
            sectionPosition(0, 2, -40.0, 40.0) shouldBe (39.2 plusOrMinus 1e-9)
            sectionPosition(1, 2, -40.0, 40.0) shouldBe (-39.2 plusOrMinus 1e-9)
        }

        "every axis gives a plan from the positive to the negative side".config(timeout = limit) {
            for ((axis, reach) in listOf(SectionAxis.X to 10.0, SectionAxis.Y to 10.0, SectionAxis.Z to 40.0)) {
                val plan = plan(model(solid()), axis, count = 2)
                plan.from shouldBe (reach * 0.98 plusOrMinus 1e-9)
                plan.to shouldBe (-reach * 0.98 plusOrMinus 1e-9)
                pictures(plan.sequence).size shouldBe 2
                plan.uncapped() shouldBe emptyMap()
                plan.uncappedWarning(model(solid()).second) shouldBe null
            }
        }

        "the first and last picture differ from each other and from the uncut model".config(timeout = limit) {
            val (mesh, spans) = model(solid())
            val original = mesh.mesh.coordinates.toList()
            val pictures = pictures(plan(mesh to spans).sequence)
            val uncut = MeshPreview.pngBytes(MeshProjection.project(mesh, 160.0, 120.0), 160, 120).toList()
            pictures.first() shouldNotBe pictures.last()
            for (picture in listOf(pictures.first(), pictures.last())) {
                (colours(picture).size > 1) shouldBe true
                picture shouldNotBe uncut
            }
            mesh.mesh.coordinates.toList() shouldBe original
        }

        "the frame is fixed: a corner that stays does not move and nothing leaves the canvas".config(timeout = limit) {
            for ((width, height) in listOf(320 to 200, 200 to 320)) {
                val (mesh, spans) = model(solid())
                val sequence = plan(mesh to spans, count = 5).sequence
                val box = sequence.commonBox()!!
                val lowest =
                    List(5) { i ->
                        val pose = sequence.marked!!(i)
                        val drawn =
                            MeshProjection.project(
                                pose.mesh,
                                width.toDouble(),
                                height.toDouble(),
                                box,
                                sequence.camera(i),
                            )
                        val corners = drawn.flatMap { listOf(it.ax to it.ay, it.bx to it.by, it.cx to it.cy) }
                        for ((x, y) in corners) {
                            (x in 0.0..width.toDouble() && y in 0.0..height.toDouble()) shouldBe true
                        }
                        // the bottom apex is kept in every picture and is the lowest point on the screen
                        corners.maxBy { it.second }
                    }
                for ((x, y) in lowest) {
                    x shouldBe (lowest.first().first plusOrMinus 1e-6)
                    y shouldBe (lowest.first().second plusOrMinus 1e-6)
                }
            }
        }

        "two parts with a wide gap work with two pictures".config(timeout = limit) {
            for (axis in SectionAxis.entries) {
                val plan = plan(model(solid(), solid(x = 500.0, z = 500.0)), axis, count = 2)
                pictures(plan.sequence).size shouldBe 2
                plan.uncapped() shouldBe emptyMap()
            }
        }

        "a model that cannot be sectioned is refused with its reason".config(timeout = limit) {
            fun reason(
                vararg meshes: TriangleMesh,
                axis: SectionAxis = SectionAxis.Z,
            ) = shouldThrow<AnimationRefused> { plan(model(*meshes), axis) }.message!!

            val flat = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0), null)
            reason(flat) shouldContain "no size along z"
            reason(wall(), axis = SectionAxis.X) shouldContain "no size along x"
            reason(TriangleMesh(DoubleArray(0), null)) shouldContain "nothing of the model"
            reason(solid(x = Double.NaN)) shouldContain "could not be computed"
            reason(solid(x = -1e308), solid(x = 1e308)) shouldContain "could not be computed"
            // open surface: no picture gets a cap, so no picture reaches a sink
            reason(wall()) shouldContain "nothing can be cut"
        }

        "a partly open model is drawn and counted".config(timeout = limit) {
            val both = model(solid(), wall())
            val plan = plan(both)
            pictures(plan.sequence).size shouldBe 3
            plan.uncapped().keys shouldBe setOf(1)
            plan.uncappedWarning(both.second) shouldBe
                "1 of 2 parts have no closed section surface in some pictures (open, irregular or too complex surfaces)"
        }

        "a part whose outline is too complex gives the same warning and the same refusal".config(timeout = limit) {
            val both = model(solid(x = 40.0), manySided())
            val plan = plan(both, count = 2)
            pictures(plan.sequence).size shouldBe 2
            plan.uncapped().keys shouldBe setOf(1)
            plan.uncapped().getValue(1) shouldBe UncapReason.TOO_COMPLEX
            plan.uncappedWarning(both.second)!! shouldContain "too complex surfaces"

            val refused = shouldThrow<AnimationRefused> { plan(model(manySided()), count = 2) }
            refused.message!! shouldContain "too complex surfaces"
        }

        "a cancel check stops the plan and the drawing and is never a refusal".config(timeout = limit) {
            for (failure in listOf(UnsupportedOperationException("stop"), CancellationException("stop"))) {
                val inPlan = shouldThrow<RuntimeException> { plan(model(solid())) { throw failure } }
                (inPlan === failure) shouldBe true

                var stop = false
                val check = { if (stop) throw failure }
                val sequence = plan(model(solid()), checkCancelled = check).sequence
                var calls = 0
                stop = true
                val inWrite = shouldThrow<RuntimeException> { sequence.write(64, 48, check) { _, _ -> calls++ } }
                (inWrite === failure) shouldBe true
                calls shouldBe 0
            }
        }

        "an exception of the sink reaches the caller unchanged".config(timeout = limit) {
            val failure = IOException("disk full")
            val sequence = plan(model(solid())).sequence
            val thrown = shouldThrow<IOException> { sequence.write(64, 48) { _, _ -> throw failure } }
            (thrown === failure) shouldBe true
        }
    })
