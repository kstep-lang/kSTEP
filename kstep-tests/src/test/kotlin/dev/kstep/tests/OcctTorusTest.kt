package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.TorusFeature
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

/** Wave 8a (ADR-0174): the ring torus primitive against a real OCCT, volumes from the closed form 2*pi^2*R*r^2. */
class OcctTorusTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds

        fun volume(
            major: Double,
            minor: Double,
        ) = 2.0 * PI * PI * major * minor * minor

        "a torus has volume 2*pi^2*R*r^2, one face, a tight bounding box".config(enabled = available, timeout = limit) {
            OcctKernel.makeTorus(10.0, 2.0).use { torus ->
                torus.volume shouldBe (volume(10.0, 2.0) plusOrMinus volume(10.0, 2.0) * 1e-4)
                torus.topology.faces shouldBe 1
                torus.topology.solids shouldBe 1
                torus.edges.filter { it.seam }.shouldNotBeEmpty()
                val box = torus.boundingBox!!
                box.minX shouldBe (-12.0 plusOrMinus 1e-3)
                box.maxX shouldBe (12.0 plusOrMinus 1e-3)
                box.minZ shouldBe (-2.0 plusOrMinus 1e-3)
                box.maxZ shouldBe (2.0 plusOrMinus 1e-3)
            }
        }

        "placement and direction move and orient the torus".config(enabled = available, timeout = limit) {
            OcctKernel.makeTorus(10.0, 2.0, 5.0, 6.0, 7.0, 1.0, 0.0, 0.0).use { torus ->
                val box = torus.boundingBox!!
                (box.maxX - box.minX) shouldBe (4.0 plusOrMinus 1e-3)
                (box.maxY - box.minY) shouldBe (24.0 plusOrMinus 1e-3)
                (box.maxZ - box.minZ) shouldBe (24.0 plusOrMinus 1e-3)
                (box.minX + box.maxX) / 2.0 shouldBe (5.0 plusOrMinus 1e-3)
                (box.minY + box.maxY) / 2.0 shouldBe (6.0 plusOrMinus 1e-3)
                (box.minZ + box.maxZ) / 2.0 shouldBe (7.0 plusOrMinus 1e-3)
            }
        }

        "torus STEP round trip keeps volume and reports a toroidal surface".config(
            enabled = available,
            timeout = limit,
        ) {
            OcctKernel.makeTorus(10.0, 2.0).use { shape: OcctShape ->
                val file = Files.createTempFile("kstep-torus", ".step")
                try {
                    shape.writeStepFile(file)
                    val bytes = Files.readAllBytes(file)
                    val text = String(bytes)
                    text shouldContain "MANIFOLD_SOLID_BREP"
                    text shouldContain "TOROIDAL_SURFACE"
                    OcctKernel.readStep(bytes).use { doc ->
                        val node = doc.nodes.single { it.kind == XcafNodeKind.PART }
                        doc.partShape(node.index).use { back ->
                            back.topology.solids shouldBe 1
                            back.volume shouldBe (shape.volume plusOrMinus shape.volume * 1e-6)
                            OcctKernel.surfaceTypeCounts(back).containsKey("torus") shouldBe true
                        }
                    }
                } finally {
                    Files.deleteIfExists(file)
                }
            }
        }

        "a torus triangulates with finite vertices and normals".config(enabled = available, timeout = limit) {
            OcctKernel.makeTorus(10.0, 2.0).use { shape ->
                listOf(shape.triangulate(), shape.triangulateForPreview()).forEach { mesh ->
                    val triangles = mesh.coordinates.size / 9
                    triangles shouldBeGreaterThan 0
                    triangles shouldBeLessThanOrEqual OcctKernel.MAX_TRIANGLES
                    mesh.coordinates.all { it.isFinite() } shouldBe true
                    (mesh.vertexNormals?.all { it.isFinite() } ?: true) shouldBe true
                }
            }
        }

        "a torus survives a boolean cut with a box".config(enabled = available, timeout = limit) {
            OcctKernel.makeTorus(10.0, 2.0).use { torus ->
                // Half space x > 0 removed: exactly half of the torus remains.
                OcctKernel.makeBox(30.0, 30.0, 10.0).use { raw ->
                    OcctKernel.translate(raw, 0.0, -15.0, -5.0).use { box ->
                        OcctKernel.cut(torus, box).use {
                            it.volume shouldBe (volume(10.0, 2.0) / 2.0 plusOrMinus volume(10.0, 2.0) * 1e-3)
                        }
                    }
                }
            }
        }

        "torus feature rebuilds, changes and undoes".config(enabled = available, timeout = limit) {
            val history = FeatureHistory()
            history.add(TorusFeature(10.0, 2.0))
            history.rebuild().use { it.final.volume shouldBe (volume(10.0, 2.0) plusOrMinus 1e-2) }
            history.update(0) { (it as TorusFeature).copy(minorRadius = 3.0) }
            history.rebuild().use { it.final.volume shouldBe (volume(10.0, 3.0) plusOrMinus 1e-2) }
            history.undo()
            history.rebuild().use { it.final.volume shouldBe (volume(10.0, 2.0) plusOrMinus 1e-2) }
            history.redo()
            history.rebuild().use { it.final.volume shouldBe (volume(10.0, 3.0) plusOrMinus 1e-2) }
        }

        "makeTorus fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> { OcctKernel.makeTorus(2.0, 1.0) }
        }
    })
