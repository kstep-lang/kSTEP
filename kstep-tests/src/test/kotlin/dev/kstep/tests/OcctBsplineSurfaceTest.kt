package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.bsplineSurface
import dev.kstep.geometry.feature.BsplineSurfaceFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

/** Wave 8b (ADR-0182): the single B-spline / NURBS patch against a real OCCT. */
class OcctBsplineSurfaceTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 60.seconds

        fun flat(
            w: Double,
            h: Double,
        ) = listOf(
            listOf(Point3(0.0, 0.0, 0.0), Point3(0.0, h, 0.0)),
            listOf(Point3(w, 0.0, 0.0), Point3(w, h, 0.0)),
        )

        /** 3x3 degree-2 bulge: z(u, v) = 4 h u (1-u) v (1-v) over 10 x 10. */
        fun bulge(h: Double): List<List<Point3>> =
            List(3) { i -> List(3) { j -> Point3(5.0 * i, 5.0 * j, if (i == 1 && j == 1) h else 0.0) } }

        /** Quarter cylinder r = 10, height 5; U (rows) runs along the arc, V (cols) up the axis. */
        fun quarterPoles(): List<List<Point3>> {
            val r = 10.0
            val arc = listOf(Pair(r, 0.0), Pair(r, r), Pair(0.0, r))
            return arc.map { (x, y) -> listOf(Point3(x, y, 0.0), Point3(x, y, 5.0)) }
        }
        val quarterWeights = listOf(listOf(1.0, 1.0), listOf(sqrt(0.5), sqrt(0.5)), listOf(1.0, 1.0))

        /** Reference area of the bulge by composite 5-point Gauss-Legendre, independent of OCCT. */
        fun bulgeArea(h: Double): Double {
            val nodes =
                doubleArrayOf(0.0, 0.5384693101056831, -0.5384693101056831, 0.9061798459386640, -0.9061798459386640)
            val weights =
                doubleArrayOf(
                    0.5688888888888889,
                    0.4786286704993665,
                    0.4786286704993665,
                    0.2369268850561891,
                    0.2369268850561891,
                )
            val cells = 8
            var sum = 0.0
            for (a in 0 until cells) {
                for (b in 0 until cells) {
                    for (p in nodes.indices) {
                        for (q in nodes.indices) {
                            val u = (a + 0.5 + 0.5 * nodes[p]) / cells
                            val v = (b + 0.5 + 0.5 * nodes[q]) / cells
                            val zu = 4 * h * (1 - 2 * u) * v * (1 - v)
                            val zv = 4 * h * u * (1 - u) * (1 - 2 * v)
                            val f = sqrt(100 * zu * zu + 100 * zv * zv + 10000.0)
                            sum += weights[p] * weights[q] * f / 4.0 / (cells * cells)
                        }
                    }
                }
            }
            return sum
        }

        fun stepRoundTrip(
            shape: OcctShape,
            expectText: List<String>,
        ) {
            val file = Files.createTempFile("kstep-bspline", ".step")
            try {
                shape.writeStepFile(file)
                val bytes = Files.readAllBytes(file)
                val text = String(bytes)
                expectText.forEach { text shouldContain it }
                OcctKernel.readStep(bytes).use { doc ->
                    val node = doc.nodes.single { it.kind == XcafNodeKind.PART }
                    doc.partShape(node.index).use { back ->
                        OcctKernel.surfaceTypeCounts(back)["bsplineSurface"] shouldBe 1
                        val a = shape.faces.sumOf { it.area }
                        back.faces.sumOf { it.area } shouldBe (a plusOrMinus a * 1e-6)
                    }
                }
            } finally {
                Files.deleteIfExists(file)
            }
        }

        "a bilinear 2x2 patch is one face, no solid, area 200".config(enabled = available, timeout = limit) {
            OcctKernel.makeBsplineSurface(flat(10.0, 20.0), 1, 1).use { s ->
                s.topology.faces shouldBe 1
                s.topology.solids shouldBe 0
                s.faces.single().area shouldBe (200.0 plusOrMinus 200.0 * 1e-6)
                OcctKernel.surfaceTypeCounts(s) shouldBe mapOf("bsplineSurface" to 1)
            }
        }

        "a degree-2 bulge has the analytic area and a tight bounding box".config(enabled = available, timeout = limit) {
            val h = 4.0
            OcctKernel.makeBsplineSurface(bulge(h), 2, 2).use { s ->
                val ref = bulgeArea(h)
                s.faces.single().area shouldBe (ref plusOrMinus ref * 1e-5)
                val box = s.boundingBox!!
                box.minX shouldBe (0.0 plusOrMinus 1e-4)
                box.maxX shouldBe (10.0 plusOrMinus 1e-4)
                box.minY shouldBe (0.0 plusOrMinus 1e-4)
                box.maxY shouldBe (10.0 plusOrMinus 1e-4)
                box.minZ shouldBe (0.0 plusOrMinus 1e-4)
                box.maxZ shouldBe (h / 4 plusOrMinus 1e-4)
            }
        }

        "a rational quarter cylinder has area pi*r*h/2".config(enabled = available, timeout = limit) {
            OcctKernel.makeBsplineSurface(quarterPoles(), 2, 1, quarterWeights).use { s ->
                val expected = PI * 10.0 * 5.0 / 2.0
                s.faces.single().area shouldBe (expected plusOrMinus expected * 1e-3)
                val box = s.boundingBox!!
                box.maxX shouldBe (10.0 plusOrMinus 1e-3)
                box.maxY shouldBe (10.0 plusOrMinus 1e-3)
                box.minZ shouldBe (0.0 plusOrMinus 1e-3)
                box.maxZ shouldBe (5.0 plusOrMinus 1e-3)
            }
        }

        "STEP round trip of the bulge and of the rational patch".config(enabled = available, timeout = limit) {
            OcctKernel.makeBsplineSurface(bulge(4.0), 2, 2).use {
                stepRoundTrip(it, listOf("B_SPLINE_SURFACE_WITH_KNOTS"))
            }
            OcctKernel.makeBsplineSurface(quarterPoles(), 2, 1, quarterWeights).use {
                stepRoundTrip(it, listOf("B_SPLINE_SURFACE_WITH_KNOTS", "RATIONAL_B_SPLINE_SURFACE"))
            }
        }

        "a patch triangulates for preview".config(enabled = available, timeout = limit) {
            OcctKernel.makeBsplineSurface(bulge(4.0), 2, 2).use { s ->
                s.triangulateForPreview().triangleCount shouldBeGreaterThan 0
            }
        }

        "explicit clamped knots equal the default".config(enabled = available, timeout = limit) {
            val knots = dev.kstep.geometry.BsplineKnots(listOf(0.0, 1.0), listOf(3, 3))
            OcctKernel.makeBsplineSurface(bulge(4.0), 2, 2, null, knots, knots).use { s ->
                val ref = bulgeArea(4.0)
                s.faces.single().area shouldBe (ref plusOrMinus ref * 1e-5)
            }
        }

        "a patch feature rebuilds, changes and undoes".config(enabled = available, timeout = limit) {
            val history = FeatureHistory()
            history.add(BsplineSurfaceFeature(bulge(4.0), 2, 2))
            history.rebuild().use {
                it.final.faces
                    .single()
                    .area shouldBe
                    (bulgeArea(4.0) plusOrMinus bulgeArea(4.0) * 1e-5)
            }
            history.update(0) { (it as BsplineSurfaceFeature).copy(controlPoints = bulge(8.0)) }
            history.rebuild().use {
                it.final.faces
                    .single()
                    .area shouldBe
                    (bulgeArea(8.0) plusOrMinus bulgeArea(8.0) * 1e-5)
            }
            history.undo()
            history.rebuild().use {
                it.final.faces
                    .single()
                    .area shouldBe
                    (bulgeArea(4.0) plusOrMinus bulgeArea(4.0) * 1e-5)
            }
            history.redo()
            history.rebuild().use {
                it.final.faces
                    .single()
                    .area shouldBe
                    (bulgeArea(8.0) plusOrMinus bulgeArea(8.0) * 1e-5)
            }
        }

        "the script function bsplineSurface builds one face".config(enabled = available, timeout = limit) {
            bsplineSurface(flat(2.0, 3.0), 1, 1).use { s ->
                s.topology.faces shouldBe 1
                s.faces.single().area shouldBe (6.0 plusOrMinus 1e-6)
            }
        }

        "a degenerate patch is rejected by OCCT as a geometry error".config(enabled = available, timeout = limit) {
            val p = Point3(1.0, 1.0, 1.0)
            shouldThrow<OcctGeometryException> {
                OcctKernel.makeBsplineSurface(listOf(listOf(p, p), listOf(p, p)), 1, 1)
            }
            val collapsed =
                listOf(
                    listOf(Point3(0.0, 0.0, 0.0), Point3(0.0, 0.0, 0.0)),
                    listOf(Point3(5.0, 5.0, 5.0), Point3(5.0, 5.0, 5.0)),
                )
            shouldThrow<OcctGeometryException> { OcctKernel.makeBsplineSurface(collapsed, 1, 1) }
        }

        "the largest patch 64x64 degree 8 builds and meshes within the limit".config(
            enabled = available,
            timeout = limit,
        ) {
            val grid =
                List(64) { i ->
                    List(64) { j -> Point3(i.toDouble(), j.toDouble(), 2.0 * sin(i * 0.3) * sin(j * 0.2)) }
                }
            val t0 = System.nanoTime()
            OcctKernel.makeBsplineSurface(grid, 8, 8).use { s ->
                val built = (System.nanoTime() - t0) / 1e6
                s.faces.single().area shouldBeGreaterThan 0.0
                s.triangulateForPreview().triangleCount shouldBeGreaterThan 0
                val total = (System.nanoTime() - t0) / 1e6
                println(
                    "MEASURED bspline 64x64 degree 8: build ${built.toLong()} ms, build+area+preview ${total.toLong()} ms",
                )
                (abs(total) < 60_000.0) shouldBe true
            }
        }

        "a derived operation on a patch fails with a clear message".config(enabled = available, timeout = limit) {
            OcctKernel.makeBsplineSurface(flat(10.0, 10.0), 1, 1).use { s ->
                shouldThrow<IllegalArgumentException> { OcctKernel.shell(s, listOf(0), 1.0) }.message!! shouldContain
                    "exactly one solid"
            }
        }

        "makeBsplineSurface fails predictably when the native bridge is unavailable".config(enabled = !available) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.makeBsplineSurface(
                    listOf(
                        listOf(Point3(0.0, 0.0, 0.0), Point3(1.0, 0.0, 0.0)),
                        listOf(Point3(0.0, 1.0, 0.0), Point3(1.0, 1.0, 0.0)),
                    ),
                    1,
                    1,
                )
            }
        }
    })
