package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.SphereFeature
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.Edges
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import kotlin.math.PI

/** Welle G1 (ADR-0107): cones and spheres against a real OCCT, volumes from closed forms. */
class OcctConeSphereTest :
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

        "a pointed cone has the closed-form volume, two faces and only its base circle as a regular edge".config(
            enabled = available,
        ) {
            OcctKernel.makeCone(10.0, 0.0, 30.0).use { cone ->
                cone.volume shouldBe (1000.0 * PI plusOrMinus tol)
                cone.topology.faces shouldBe 2
                cone.topology.solids shouldBe 1
                cone.edges.filter { it.degenerated }.shouldNotBeEmpty()
                cone.edges.filter { it.seam }.shouldNotBeEmpty()
                val regular = OcctKernel.selectEdges(cone, Edges.all())
                regular.size shouldBe 1
                cone.edges[regular.single()].kind shouldBe EdgeKind.CIRCLE
            }
        }

        "an inverted cone has the same volume".config(enabled = available) {
            OcctKernel.makeCone(0.0, 10.0, 30.0).use { it.volume shouldBe (1000.0 * PI plusOrMinus tol) }
        }

        "a truncated cone has volume pi*h*(r1^2 + r1*r2 + r2^2)/3 and three faces".config(enabled = available) {
            OcctKernel.makeCone(10.0, 5.0, 12.0).use { cone ->
                cone.volume shouldBe (700.0 * PI plusOrMinus tol)
                cone.topology.faces shouldBe 3
                roundTrip(cone)
            }
        }

        "a sphere is one face with degenerated pole edges and a tight bounding box".config(enabled = available) {
            OcctKernel.makeSphere(5.0).use { sphere ->
                sphere.volume shouldBe (500.0 * PI / 3.0 plusOrMinus tol)
                sphere.topology.faces shouldBe 1
                sphere.edges.filter { it.degenerated }.shouldNotBeEmpty()
                val box = sphere.boundingBox!!
                box.minX shouldBe (-5.0 plusOrMinus 1e-3)
                box.maxZ shouldBe (5.0 plusOrMinus 1e-3)
                roundTrip(sphere)
            }
        }

        "placement moves cone and sphere without changing their volume".config(enabled = available) {
            OcctKernel.makeCone(10.0, 5.0, 12.0, 100.0, -50.0, 7.0, 1.0, 1.0, 1.0).use {
                it.volume shouldBe (700.0 * PI plusOrMinus tol)
            }
            OcctKernel.makeSphere(5.0, 3.0, 4.0, 5.0).use {
                val box = it.boundingBox!!
                box.minX shouldBe (-2.0 plusOrMinus 1e-3)
                box.maxY shouldBe (9.0 plusOrMinus 1e-3)
                box.maxZ shouldBe (10.0 plusOrMinus 1e-3)
            }
        }

        "sphere and pointed cone triangulate with finite vertices and normals".config(enabled = available) {
            listOf({ OcctKernel.makeSphere(5.0) }, { OcctKernel.makeCone(10.0, 0.0, 30.0) }).forEach { make ->
                make().use { shape ->
                    val mesh = shape.triangulate()
                    val triangles = mesh.coordinates.size / 9
                    triangles shouldBeGreaterThan 0
                    triangles shouldBeLessThanOrEqual OcctKernel.MAX_TRIANGLES
                    mesh.coordinates.all { it.isFinite() } shouldBe true
                    (mesh.vertexNormals?.all { it.isFinite() } ?: true) shouldBe true
                }
            }
        }

        "the base circle of a truncated cone can be filleted and chamfered".config(enabled = available) {
            OcctKernel.makeCone(10.0, 5.0, 12.0).use { cone ->
                val circles = Edges.ofType(EdgeKind.CIRCLE, 10.0)
                OcctKernel.fillet(cone, circles, 1.0).use {
                    it.volume shouldBeLessThan cone.volume
                    it.topology.solids shouldBe 1
                }
                OcctKernel.chamfer(cone, circles, 1.0).use {
                    it.volume shouldBeLessThan cone.volume
                    it.topology.solids shouldBe 1
                }
            }
        }

        "filleting a seam or degenerated edge of a sphere fails cleanly".config(enabled = available) {
            OcctKernel.makeSphere(5.0).use { sphere ->
                sphere.edges.indices.forEach { index ->
                    val failure = runCatching { OcctKernel.fillet(sphere, index, 1.0).close() }.exceptionOrNull()
                    (failure is IllegalArgumentException || failure is OcctGeometryException) shouldBe true
                }
            }
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { it.volume shouldBe (1.0 plusOrMinus tol) }
        }

        "cutting a sphere on a cube face removes a hemisphere".config(enabled = available) {
            OcctKernel.makeBox(20.0, 20.0, 20.0).use { box ->
                OcctKernel.makeSphere(5.0, 10.0, 10.0, 20.0).use { sphere ->
                    OcctKernel.cut(box, sphere).use { it.volume shouldBe (8000.0 - 250.0 * PI / 3.0 plusOrMinus tol) }
                }
            }
        }

        "a sphere fully inside a cube would leave an internal void and is refused".config(enabled = available) {
            OcctKernel.makeBox(20.0, 20.0, 20.0).use { box ->
                OcctKernel.makeSphere(5.0, 10.0, 10.0, 10.0).use { sphere ->
                    shouldThrow<OcctGeometryException> { OcctKernel.cut(box, sphere) }
                        .message!! shouldContain "internal void"
                }
            }
        }

        "cone and sphere features rebuild, change and undo".config(enabled = available) {
            val history = FeatureHistory()
            history.add(ConeFeature(10.0, 5.0, 12.0))
            history.add(SphereFeature(5.0))
            history.rebuild().use { it.final.volume shouldBe (500.0 * PI / 3.0 plusOrMinus tol) }
            history.update(1) { (it as SphereFeature).copy(radius = 3.0) }
            history.rebuild().use { it.final.volume shouldBe (36.0 * PI plusOrMinus tol) }
            history.undo()
            history.rebuild().use { it.final.volume shouldBe (500.0 * PI / 3.0 plusOrMinus tol) }
            history.redo()
            history.rebuild().use { it.final.volume shouldBe (36.0 * PI plusOrMinus tol) }
            history.remove(1)
            history.rebuild().use { it.final.volume shouldBe (700.0 * PI plusOrMinus tol) }
        }

        "makeCone fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> { OcctKernel.makeCone(10.0, 0.0, 1.0) }
        }

        "makeSphere fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> { OcctKernel.makeSphere(1.0) }
        }
    })
