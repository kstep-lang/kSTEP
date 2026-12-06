package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.LengthUnitState
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.Point3
import dev.kstep.shape.Ap242SketchExporter
import dev.kstep.sketch.sketch
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private fun sketchHeader(): Part21Header =
    Part21Header(
        fileName = "sketch.step",
        timestamp = "2026-12-06T00:00:00",
        schemaIdentifiers = listOf("placeholder -- overwritten by Ap242SketchExporter"),
        description = listOf("kSTEP wave G9 sketch export validation fixture"),
        author = listOf("Author"),
        organization = listOf("kSTEP"),
    )

private fun sketchProductDefinition(): ProductDefinition {
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx =
        productContext {
            name = "engineering"
            frameOfReference = appCtx
            disciplineType = "mechanical"
        }.getOrThrow()
    val defCtx =
        productDefinitionContext {
            name = "engineering"
            frameOfReference = appCtx
            lifeCycleStage = "design"
        }.getOrThrow()
    val prod =
        product("SKT-001") {
            name = "Sketch"
            frameOfReference = setOf(prodCtx)
        }.getOrThrow()
    val formation = productDefinitionFormation("SKT-001-F") { ofProduct = prod }.getOrThrow()
    return productDefinition("SKT-001-D") {
        this.formation = formation
        frameOfReference = defCtx
    }.getOrThrow()
}

/**
 * Welle G9 (ADR-0116): a sketch solved with PlaneGCS, written as AP242 wireframe geometry and read back by OCCT.
 * Gated on both native bridges, like the other end-to-end tests.
 */
class SketchAp242ExportOcctTest :
    StringSpec({
        val tol = 1e-6
        val available =
            OcctKernel.availability() is OcctAvailability.Available &&
                PlaneGcsSolver.availability() is PlaneGcsAvailability.Available

        "a solved rectangle, circle and two arcs are written and read back by OCCT with the same geometry".config(
            enabled = available,
        ) {
            val solved =
                sketch {
                    rectangle(0.0, 0.0, 20.0, 10.0)
                    val cc = point(10.0, 5.0, fixed = true)
                    circle(cc, 2.0)
                    // counter-clockwise quarter arc (40,0): (50,0) -> (40,10)
                    val c1 = point(40.0, 0.0, fixed = true)
                    val s1 = point(50.0, 0.0, fixed = true)
                    val e1 = point(40.0, 9.0)
                    arc(c1, s1, e1, 10.0, fixedRadius = false)
                    coordinateX(e1, 40.0)
                    // clockwise three-quarter arc about (70,0): (80,0) -> (70,10) the long way round
                    val c2 = point(70.0, 0.0, fixed = true)
                    val s2 = point(80.0, 0.0, fixed = true)
                    val e2 = point(70.0, 9.0)
                    arc(c2, s2, e2, 10.0, ccw = false, fixedRadius = false)
                    coordinateX(e2, 70.0)
                }.solve()
            solved.curves().size shouldBe 7

            val text = Ap242SketchExporter.export(sketchHeader(), sketchProductDefinition(), solved, "sketch")
            File("build/ap242-sketch-validation").mkdirs()
            File("build/ap242-sketch-validation/sketch-wireframe.step").writeText(text)

            Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT).instances.size shouldBe
                text.lines().count { it.startsWith("#") }
            text shouldContain "GEOMETRIC_CURVE_SET"

            OcctKernel.readStep(text.toByteArray()).use { doc ->
                doc.lengthUnitInfo.state shouldBe LengthUnitState.DECLARED
                doc.lengthUnitInfo.factorToMm!! shouldBe (1.0 plusOrMinus 1e-12)
                val parts = doc.nodes.filter { it.hasShape }
                parts.size shouldBe 1
                doc.partShape(parts.single().index).use { shape ->
                    val edges = shape.edges
                    edges.size shouldBe 7

                    fun near(
                        actual: Point3,
                        x: Double,
                        y: Double,
                    ) {
                        actual.x shouldBe (x plusOrMinus tol)
                        actual.y shouldBe (y plusOrMinus tol)
                        actual.z shouldBe (0.0 plusOrMinus tol)
                    }
                    // rectangle edges, in builder order
                    near(edges[0].start, 0.0, 0.0)
                    near(edges[0].end, 20.0, 0.0)
                    near(edges[1].end, 20.0, 10.0)
                    near(edges[2].end, 0.0, 10.0)
                    near(edges[3].end, 0.0, 0.0)
                    edges.take(4).forEach { it.kind shouldBe EdgeKind.LINE }
                    // counter-clockwise quarter arc: the mid point lies on the short way round
                    edges[4].kind shouldBe EdgeKind.CIRCLE
                    near(edges[4].start, 50.0, 0.0)
                    near(edges[4].end, 40.0, 10.0)
                    near(edges[4].mid, 40.0 + 10.0 * cos(PI / 4), 10.0 * sin(PI / 4))
                    // clockwise arc from (80,0) to (70,10): 270 degrees through the bottom
                    near(edges[5].start, 80.0, 0.0)
                    near(edges[5].end, 70.0, 10.0)
                    near(edges[5].mid, 70.0 - 10.0 * cos(PI / 4), -10.0 * sin(PI / 4))
                    edges[5].length shouldBe (10.0 * 3 * PI / 2 plusOrMinus tol)
                    edges[4].length shouldBe (10.0 * PI / 2 plusOrMinus tol)
                    edges[6].kind shouldBe EdgeKind.CIRCLE
                    edges[6].radius!! shouldBe (2.0 plusOrMinus tol)
                    val box = shape.boundingBox!!
                    box.minX shouldBe (0.0 plusOrMinus 0.05)
                    box.maxX shouldBe (80.0 plusOrMinus 0.05)
                    box.minY shouldBe (-10.0 plusOrMinus 0.05)
                    box.maxY shouldBe (10.0 plusOrMinus 0.05)
                }
            }
        }

        "exporting the same solved sketch twice gives byte-identical text".config(enabled = available) {
            val solved =
                sketch {
                    rectangle(0.0, 0.0, 20.0, 10.0)
                }.solve()
            val pd = sketchProductDefinition()
            Ap242SketchExporter.export(sketchHeader(), pd, solved) shouldBe
                Ap242SketchExporter.export(sketchHeader(), pd, solved)
        }
    })
