package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSources
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisLine
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.RevolveFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.sketch.sketch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sqrt

/** Welle G1 (ADR-0107): revolving about an arbitrary line in the profile plane, volumes from Pappus. */
class OcctRevolveAboutLineTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val tol = 1e-5

        fun roundTrip(shape: OcctShape) {
            val file = Files.createTempFile("kstep-g1", ".step")
            try {
                shape.writeStepFile(file)
                val bytes = Files.readAllBytes(file)
                String(bytes) shouldContain "MANIFOLD_SOLID_BREP"
                OcctKernel.readStep(bytes).use { doc ->
                    val node = doc.nodes.single { it.kind == XcafNodeKind.PART }
                    doc.partShape(node.index).use { back ->
                        back.topology.solids shouldBe 1
                        back.volume shouldBe (shape.volume plusOrMinus shape.volume * 1e-6)
                    }
                }
            } finally {
                Files.deleteIfExists(file)
            }
        }
        val solver = available && PlaneGcsSolver.availability() is PlaneGcsAvailability.Available
        val vertical = RevolveAxisLine(dirX = 0.0, dirY = 1.0)
        val diagonal = RevolveAxisLine(dirX = 1.0, dirY = 1.0)

        fun rect(
            x0: Double,
            x1: Double,
            y0: Double,
            y1: Double,
        ) = listOf(ProfilePoint(x0, y0), ProfilePoint(x1, y0), ProfilePoint(x1, y1), ProfilePoint(x0, y1))

        fun disc(
            x: Double,
            y: Double,
            r: Double,
        ) = ProfileRegion(ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(x, y), r))))

        "the Y and X axes written as lines match the enum revolve".config(enabled = available) {
            val cases =
                listOf(
                    Triple(rect(5.0, 10.0, 0.0, 20.0), RevolveAxis.Y, vertical),
                    Triple(rect(0.0, 20.0, 5.0, 10.0), RevolveAxis.X, RevolveAxisLine(dirX = 1.0, dirY = 0.0)),
                )
            cases.forEach { (profile, axis, line) ->
                OcctKernel.revolveProfile(profile, 360.0, axis).use { enum ->
                    OcctKernel.revolveProfile(profile, 360.0, line).use { other ->
                        other.volume shouldBe (1500.0 * PI plusOrMinus tol)
                        other.topology.faces shouldBe enum.topology.faces
                        other.edges.size shouldBe enum.edges.size
                    }
                }
            }
        }

        "an offset axis revolves about its own origin".config(enabled = available) {
            val axis = RevolveAxisLine(originX = 100.0, dirX = 0.0, dirY = 1.0)
            OcctKernel.revolveProfile(rect(105.0, 110.0, 0.0, 20.0), 360.0, axis).use {
                it.volume shouldBe (1500.0 * PI plusOrMinus tol)
                val box = it.boundingBox!!
                (box.minX + box.maxX) / 2.0 shouldBe (100.0 plusOrMinus 1e-3)
            }
        }

        "an oblique axis follows Pappus, full and partial".config(enabled = available) {
            val square = rect(10.0, 12.0, 0.0, 2.0)
            val full = 40.0 * sqrt(2.0) * PI
            OcctKernel.revolveProfile(square, 360.0, diagonal).use {
                it.volume shouldBe (full plusOrMinus tol)
                roundTrip(it)
            }
            OcctKernel.revolveProfile(square, 90.0, diagonal).use { it.volume shouldBe (full / 4.0 plusOrMinus tol) }
        }

        "rounding noise on the axis is not a crossing".config(enabled = available) {
            val u = 1.0 / sqrt(2.0)
            val triangle =
                listOf(
                    ProfilePoint(0.0, 0.0),
                    ProfilePoint(20.0 * u, 20.0 * u),
                    ProfilePoint(30.0 * u, 10.0 * u),
                )
            OcctKernel.revolveProfile(triangle, 360.0, diagonal).use {
                it.volume shouldBe (2000.0 * PI / 3.0 plusOrMinus tol)
                it.topology.faces shouldBe 2
            }
        }

        "a disc revolves to a torus about a vertical and an oblique line".config(enabled = available) {
            OcctKernel.revolveRegion(disc(20.0, 0.0, 5.0), 360.0, vertical).use {
                it.volume shouldBe (1000.0 * PI * PI plusOrMinus tol)
            }
            val distance = 20.0 / sqrt(2.0)
            OcctKernel.revolveRegion(disc(20.0, 0.0, 5.0), 360.0, diagonal).use {
                it.volume shouldBe (2.0 * PI * PI * distance * 25.0 plusOrMinus tol)
            }
        }

        "a region clearly crossing the line is rejected".config(enabled = available) {
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveRegion(disc(1.0, 0.0, 5.0), 360.0, vertical) }
        }

        "a sketch with two contours revolves to both bodies".config(enabled = solver) {
            val solved =
                sketch {
                    circle(point(20.0, 0.0, fixed = true), 2.0)
                    circle(point(40.0, 0.0, fixed = true), 2.0)
                }.solve()
            solved.revolve(360.0, vertical).use {
                it.topology.solids shouldBe 2
                it.volume shouldBe (2.0 * PI * PI * 4.0 * 60.0 plusOrMinus tol)
            }
        }

        "a revolve about a line names SIDE, START and END edges".config(enabled = available) {
            val profile = rect(10.0, 20.0, 0.0, 5.0)
            val sources = listOf(ProfileVertex(0), ProfileEdge(0))
            OcctKernel.revolveProfileNamed(profile, 90.0, vertical, sources).use { named ->
                val arc = named.shape.edges[OcctKernel.generatedEdges(named, listOf(ProfileVertex(0))).single()]
                arc.radius!! shouldBe (10.0 plusOrMinus 1e-9)
                listOf(GeneratedRole.START, GeneratedRole.END).forEach { role ->
                    OcctKernel.generatedEdges(named, listOf(ProfileEdge(0)), role).size shouldBe 1
                }
            }
        }

        "a vertex on the line generates no edge in a full revolve".config(enabled = available) {
            val triangle = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(10.0, 0.0), ProfilePoint(0.0, 10.0))
            val sources = GenerationSources.profileVertices(3)
            OcctKernel.revolveProfileNamed(triangle, 360.0, vertical, sources).use { named ->
                val e = shouldThrow<EdgeNamingException> { OcctKernel.generatedEdges(named, sources) }
                e.unresolved shouldBe listOf(ProfileVertex(0), ProfileVertex(2))
            }
        }

        "a revolve feature about a line keeps its named fillet across a parameter change".config(enabled = available) {
            fun sequence(originX: Double) =
                FeatureSequence(
                    listOf(
                        RevolveFeature(
                            rect(10.0, 20.0, 0.0, 5.0),
                            270.0,
                            RevolveAxisLine(originX = originX, dirX = 0.0, dirY = 1.0),
                        ),
                        SelectedFilletFeature(0, GeneratedEdges(0, listOf(ProfileVertex(1))), 1.0),
                    ),
                )
            val first =
                FeatureRebuilder.rebuild(sequence(0.0)).use { result ->
                    result.final.volume shouldBeLessThan 1125.0 * PI
                    result.final.volume
                }
            // Moving the axis away by 10 enlarges every radius.
            FeatureRebuilder.rebuild(sequence(-10.0)).use { result ->
                first shouldBeLessThan result.final.volume
            }
        }
    })
