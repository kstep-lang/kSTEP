package dev.kstep.cli

import dev.kstep.geometry.FaceColouring
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.style.FaceStyle
import dev.kstep.geometry.style.ShapeStyle
import dev.kstep.geometry.style.StepColour
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * Imported face colours in `kstep import --render` (ADR-0123): export a box with one coloured face, import it
 * again, and
 * check that the colour sits on the same face in the mesh. The class name carries `Occt` for the CI skip gate.
 */
class ImportedFaceColourOcctTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val red = StepColour(1.0, 0.0, 0.0)

        fun import(
            name: String,
            style: ShapeStyle,
        ): ImportedStepModel {
            val file = File("build/imported-face-colour").apply { mkdirs() }.resolve(name)
            OcctKernel.makeBox(20.0, 30.0, 40.0).use { it.writeStepFile(file.toPath(), style = style) }
            val result = StepImporter.read(file.readBytes())
            check(result is StepImportResult.Success) { "import failed: $result" }
            return result.model
        }

        fun topFaceOf(model: ImportedStepModel): Int {
            val faces = model.parts[0].shape!!.faces
            return faces.maxByOrNull { it.centroid.z }!!.index
        }

        "a face colour survives the round trip as a FACE style on the face it was set on".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val probe = OcctKernel.makeBox(20.0, 30.0, 40.0)
            val exportedTop = probe.use { s -> s.faces.maxByOrNull { it.centroid.z }!!.index }
            import("round.step", ShapeStyle(faces = listOf(FaceStyle(exportedTop, red)))).use { model ->
                val styles = model.parts[0].faceStyles
                styles.size shouldBe 1
                val style = styles.single()
                style.color!!.red shouldBe (1.0 plusOrMinus 1e-6)
                // index basis: the style index is OcctShape.faces[faceIndex].index of the imported shape
                val face = model.parts[0].shape!!.faces[style.faceIndex]
                face.centroid.z shouldBe (40.0 plusOrMinus 1e-6)
                face.index shouldBe style.faceIndex
                face.index shouldBe topFaceOf(model)
            }
        }

        "the import render colours the triangles of that face and only those".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val exportedTop =
                OcctKernel.makeBox(20.0, 30.0, 40.0).use { s ->
                    s.faces.maxByOrNull { it.centroid.z }!!.index
                }
            import("render.step", ShapeStyle(faces = listOf(FaceStyle(exportedTop, red)))).use { model ->
                val composition = composeImportedMesh(model)
                composition.warnings shouldBe emptyList()
                val colored = composition.colored!!
                val mesh = colored.mesh
                var topTriangles = 0
                var otherTriangles = 0
                for (t in 0 until mesh.triangleCount) {
                    val zs = (0 until 3).map { mesh.coordinates[t * 9 + it * 3 + 2] }
                    val onTop = zs.all { it > 39.999 }
                    val colour = colored.colorAt(t)
                    if (onTop) {
                        colour.r shouldBe (1.0 plusOrMinus 1e-6)
                        colour.g shouldBe (0.0 plusOrMinus 1e-6)
                        topTriangles++
                    } else {
                        (colour.r > 0.99 && colour.g < 0.01) shouldBe false
                        otherTriangles++
                    }
                }
                (topTriangles >= 2) shouldBe true
                (otherTriangles >= 10) shouldBe true
            }
        }

        "a file without face colours renders exactly as before".config(enabled = available, timeout = 120.seconds) {
            import("plain.step", ShapeStyle.NONE).use { model ->
                model.parts[0].faceStyles shouldBe emptyList()
                val composition = composeImportedMesh(model)
                composition.warnings shouldBe emptyList()
                val part = model.parts[0]
                val mesh = part.shape!!.triangulate()
                val placement = model.occurrences[0].global.placement!!
                val expected =
                    MeshComposition.mergeColored(
                        listOf(PlacedMesh(mesh, placement, composition.colored!!.colorAt(0))),
                    )
                val actual = composition.colored!!
                actual.mesh.coordinates.toList() shouldBe expected.mesh.coordinates.toList()
                for (t in 0 until actual.mesh.triangleCount) actual.colorAt(t) shouldBe expected.colorAt(t)
            }
        }

        "a face style index outside the shape warns and does not throw".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeBox(20.0, 30.0, 40.0).use { shape ->
                val mapped =
                    FaceColouring.triangulateWithFaceColours(
                        shape,
                        mapOf(0 to MeshColor(0.0, 1.0, 0.0), 99 to MeshColor(1.0, 0.0, 0.0)),
                        warningPrefix = "kstep import: ",
                    )
                mapped.warnings shouldContain
                    "kstep import: face style index 99 is outside the shape's 6 faces and is not drawn."
                mapped.coloring!!.colorOf(0) shouldBe MeshColor(0.0, 1.0, 0.0)
            }
        }
    })
