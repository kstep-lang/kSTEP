package dev.kstep.tests

import dev.kstep.geometry.EdgeFate
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.ShellInnerEdges
import dev.kstep.geometry.ShellOffsetEdges
import dev.kstep.geometry.ShellOffsetFaces
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedChamferFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.and
import dev.kstep.geometry.select.or
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.roundToInt

private const val SON_LEAK_SLACK = 10
private const val SON_TOL = 1e-3

/**
 * Welle G4 (ADR-0110): the offset copy of a shell by name, above all the new outer skin of an OUTWARD shell.
 * Box 40 x 30 x 20, top open, wall 2: outer 44 x 34 x 22, wall volume 8912. Rounding its four vertical outer edges
 * (L = 22) with r = 1 removes 4 (1 - pi/4) 22 = 18.884962: V = 8893.1150; at height 30 (L = 32) V = 11844.5310.
 * The class name carries `Occt`: the CI skip gate covers it.
 */
class OcctShellOffsetNamingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val z = Direction3.Z
        val openTop = SelectFaces(Faces.atMax(z), expected = 1)
        val outward = ShellFeature(0, openTop, 2.0, ShellDirection.OUTWARD)
        val vertical = ShellOffsetEdges(Edges.parallelTo(z))

        fun roundOuter(
            expected: Int,
            source: ShellOffsetEdges = vertical,
        ) = SelectedFilletFeature(1, GeneratedEdges(1, listOf(source), GeneratedRole.OFFSET, expected = expected), 1.0)

        fun sequence(vararg last: dev.kstep.geometry.feature.Feature) =
            FeatureSequence(listOf(BoxFeature(40.0, 30.0, 20.0), outward) + last)

        "B1: the four vertical input edges name the outer edges (L = 22) at x -2/42, y -2/32".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val top = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                OcctKernel.shellNamed(b, top, 2.0, ShellDirection.OUTWARD, listOf(vertical)).use { named ->
                    named.shape.volume shouldBe (8912.0 plusOrMinus 1e-6)
                    val idx = OcctKernel.generatedEdges(named, listOf(vertical), GeneratedRole.OFFSET, expected = 4)
                    val edges = idx.map { named.shape.edges[it] }
                    edges.forEach {
                        it.length shouldBe (22.0 plusOrMinus 1e-6)
                        minOf(it.start.z, it.end.z) shouldBe (-2.0 plusOrMinus 1e-6)
                        maxOf(it.start.z, it.end.z) shouldBe (20.0 plusOrMinus 1e-6)
                    }
                    edges.map { it.start.x.roundToInt() to it.start.y.roundToInt() }.toSet() shouldBe
                        setOf(-2 to -2, 42 to -2, -2 to 32, 42 to 32)
                }
            }
        }

        "B2: rounding the named outer edges gives V = 8893.1150, follows height 30, undo and redo".config(
            enabled = occt,
        ) {
            val h = FeatureHistory(sequence(roundOuter(4)))
            h.rebuild().use {
                it.final.volume shouldBe (8912.0 - 4.0 * (1.0 - PI / 4.0) * 22.0 plusOrMinus SON_TOL)
                it.final.volume shouldBe (8893.1150 plusOrMinus SON_TOL)
                it.final.topology.faces shouldBe 15
            }
            h.update(0) { (it as BoxFeature).copy(dz = 30.0) }
            h.rebuild().use {
                it.final.volume shouldBe (11844.5310 plusOrMinus SON_TOL)
                it.final.topology.faces shouldBe 15
            }
            h.undo()
            h.rebuild().use { it.final.volume shouldBe (8893.1150 plusOrMinus SON_TOL) }
            h.redo()
            h.rebuild().use { it.final.volume shouldBe (11844.5310 plusOrMinus SON_TOL) }
        }

        "B2b: the named outer edges can be chamfered too".config(enabled = occt) {
            val chamfer =
                SelectedChamferFeature(
                    1,
                    GeneratedEdges(1, listOf(vertical), GeneratedRole.OFFSET, expected = 4),
                    1.0,
                )
            FeatureRebuilder.rebuild(sequence(chamfer)).use {
                // each chamfer removes d^2 / 2 per unit length
                it.final.volume shouldBe (8912.0 - 4.0 * 0.5 * 22.0 plusOrMinus SON_TOL)
            }
        }

        "B3: ShellOffsetFaces names the four edges of the outer copy of the min-X face".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val top = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                val side = ShellOffsetFaces(Faces.atMin(Direction3.X))
                OcctKernel.shellNamed(b, top, 2.0, ShellDirection.OUTWARD, listOf(side)).use { named ->
                    val idx = OcctKernel.generatedEdges(named, listOf(side), GeneratedRole.OFFSET, expected = 4)
                    idx.map { named.shape.edges[it] }.forEach {
                        it.start.x shouldBe (-2.0 plusOrMinus SON_TOL)
                        it.end.x shouldBe (-2.0 plusOrMinus SON_TOL)
                    }
                }
            }
        }

        "B4: an edge between two opened faces has no offset copy and fails with the candidates".config(enabled = occt) {
            val twoOpen = SelectFaces(Faces.atMax(z) or Faces.atMin(Direction3.Y), expected = 2)
            val source = ShellOffsetEdges(Edges.atMax(z) and Edges.atMin(Direction3.Y))
            val seq =
                FeatureSequence(
                    listOf(
                        BoxFeature(40.0, 30.0, 20.0),
                        ShellFeature(0, twoOpen, 2.0, ShellDirection.OUTWARD),
                        roundOuter(1, source),
                    ),
                )
            val e = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(seq) }
            e.featureIndex shouldBe 2
            val cause = e.cause as EdgeNamingException
            cause.message!! shouldContain "role OFFSET"
            cause.message!! shouldContain "no offset copy"
            cause.message!! shouldContain "input edge"
            cause.candidates.shouldNotBeEmpty()
        }

        "B5: an opened face has no offset copy".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val top = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                val source = ShellOffsetFaces(Faces.atMax(z))
                OcctKernel.shellNamed(b, top, 2.0, ShellDirection.OUTWARD, listOf(source)).use { named ->
                    shouldThrow<EdgeNamingException> {
                        OcctKernel.generatedEdges(named, listOf(source), GeneratedRole.OFFSET, expected = null)
                    }.message!! shouldContain "opened"
                }
            }
        }

        "B6: on an INWARD shell OFFSET names the same edges as CAVITY".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val top = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                val cavity = ShellInnerEdges(Edges.parallelTo(z))
                val a =
                    OcctKernel.shellNamed(b, top, 2.0, ShellDirection.INWARD, listOf(cavity)).use {
                        OcctKernel.generatedEdges(it, listOf(cavity), GeneratedRole.CAVITY, expected = 4)
                    }
                val o =
                    OcctKernel.shellNamed(b, top, 2.0, ShellDirection.INWARD, listOf(vertical)).use {
                        OcctKernel.generatedEdges(it, listOf(vertical), GeneratedRole.OFFSET, expected = 4)
                    }
                o shouldBe a
            }
        }

        "B7: the history of an OUTWARD shell follows no edge".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val top = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                OcctKernel.shellNamed(b, top, 2.0, ShellDirection.OUTWARD, listOf(vertical)).use { named ->
                    named.history.operands
                        .single()
                        .size shouldBe b.topology.edges
                    named.history.operands
                        .single()
                        .all { it == EdgeFate.Lost } shouldBe true
                }
            }
        }

        "B8: a cylinder names its outer rims (r = 11), the seam has no usable image".config(enabled = occt) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val top = OcctKernel.selectFaces(c, Faces.atMax(z), expected = 1)
                val rims = ShellOffsetEdges(Edges.ofType(EdgeKind.CIRCLE))
                OcctKernel.shellNamed(c, top, 1.0, ShellDirection.OUTWARD, listOf(rims)).use { named ->
                    val idx = OcctKernel.generatedEdges(named, listOf(rims), GeneratedRole.OFFSET, expected = 2)
                    idx.map { named.shape.edges[it].radius!! }.forEach { it shouldBe (11.0 plusOrMinus SON_TOL) }
                }
                val seam = ShellOffsetEdges(Edges.seams())
                OcctKernel.shellNamed(c, top, 1.0, ShellDirection.OUTWARD, listOf(seam)).use { named ->
                    shouldThrow<EdgeNamingException> {
                        OcctKernel.generatedEdges(named, listOf(seam), GeneratedRole.OFFSET, expected = null)
                    }.message!! shouldContain "no offset copy"
                }
            }
        }

        "B9: shellNamed(OUTWARD) returns the same solid as shell".config(enabled = occt) {
            OcctKernel.makeBox(40.0, 30.0, 20.0).use { b ->
                val top = OcctKernel.selectFaces(b, Faces.atMax(z), expected = 1)
                OcctKernel.shell(b, top, 2.0, ShellDirection.OUTWARD).use { plain ->
                    OcctKernel.shellNamed(b, top, 2.0, ShellDirection.OUTWARD, listOf(vertical)).use { named ->
                        named.shape.volume shouldBe (plain.volume plusOrMinus 1e-9)
                        named.shape.edges.map { Triple(it.start, it.end, it.kind) } shouldBe
                            plain.edges.map { Triple(it.start, it.end, it.kind) }
                        named.shape.faces.map { it.kind to it.area } shouldBe plain.faces.map { it.kind to it.area }
                    }
                }
            }
        }

        "B10: the concave edge of an L prism maps one-to-one to its outer copy".config(enabled = occt) {
            val l =
                listOf(0.0 to 0.0, 40.0 to 0.0, 40.0 to 10.0, 20.0 to 10.0, 20.0 to 30.0, 0.0 to 30.0)
                    .map { ProfilePoint(it.first, it.second) }
            OcctKernel.extrudeProfile(l, 20.0).use { prism ->
                val top = OcctKernel.selectFaces(prism, Faces.atMax(z), expected = 1)
                val all = ShellOffsetEdges(Edges.parallelTo(z))
                OcctKernel.shellNamed(prism, top, 2.0, ShellDirection.OUTWARD, listOf(all)).use { named ->
                    val idx = OcctKernel.generatedEdges(named, listOf(all), GeneratedRole.OFFSET, expected = 6)
                    idx
                        .map {
                            named.shape.edges[it].start
                        }.map { it.x.roundToInt() to it.y.roundToInt() }
                        .toSet() shouldBe
                        setOf(-2 to -2, 42 to -2, 42 to 12, 22 to 12, 22 to 32, -2 to 32)
                }
            }
        }

        "B11: failed named OUTWARD builds leave no native shape behind".config(enabled = occt) {
            val seq = sequence(roundOuter(3))
            System.gc()
            val before = OcctBridge.nativeLiveShapeCount()
            repeat(100) { shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(seq) } }
            System.gc()
            OcctBridge.nativeLiveShapeCount() shouldBeLessThanOrEqual before + SON_LEAK_SLACK
        }
    })
