package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.EdgeFate
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.TrackedShape
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0160 spike, kept: which fate OCCT's history gives each edge in booleans with flush or coincident edges. It
 * documents why a shared image alone must not refuse an edge name, and why a lengthened one must.
 */
class OcctBooleanEdgeFateTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available

        fun block() =
            OcctKernel.extrudeProfile(
                listOf(
                    ProfilePoint(0.0, 0.0),
                    ProfilePoint(40.0, 0.0),
                    ProfilePoint(40.0, 30.0),
                    ProfilePoint(0.0, 30.0),
                ),
                10.0,
            )

        fun near(
            a: Double,
            b: Double,
        ) = abs(a - b) < 1e-6

        /** The line edge parallel to X at height ([y], [z]) from x = [from] to x = [to]. */
        fun OcctShape.alongX(
            y: Double,
            z: Double,
            from: Double,
            to: Double,
        ): Int =
            edges
                .single {
                    it.kind == EdgeKind.LINE &&
                        near(it.start.y, y) &&
                        near(it.end.y, y) &&
                        near(it.start.z, z) &&
                        near(it.end.z, z) &&
                        near(minOf(it.start.x, it.end.x), from) &&
                        near(maxOf(it.start.x, it.end.x), to)
                }.index

        /** Result edges claimed by edges of both operands. */
        fun TrackedShape.shared(): List<EdgeInfo> {
            val (a, b) = history.operands.map { fates -> fates.flatMap { it.resultEdges }.toSet() }
            return (a intersect b).sorted().map { shape.edges[it] }
        }

        fun <T> withBox(
            dx: Double,
            dy: Double,
            dz: Double,
            x: Double = 0.0,
            y: Double = 0.0,
            z: Double = 0.0,
            use: (OcctShape) -> T,
        ): T = OcctKernel.makeBox(dx, dy, dz).use { box -> OcctKernel.translate(box, x, y, z).use(use) }

        "S1: a flush collinear union merges the long edges, in both operand orders".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            block().use { a ->
                withBox(20.0, 30.0, 10.0, x = 40.0) { b ->
                    listOf(a to b, b to a).forEach { (left, right) ->
                        OcctKernel.booleanWithHistory(BooleanOperation.UNION, left, right).use { t ->
                            val ofBlock = t.history.operands[if (left === a) 0 else 1]
                            val ofBox = t.history.operands[if (left === a) 1 else 0]
                            listOf(0.0 to 0.0, 0.0 to 10.0, 30.0 to 0.0, 30.0 to 10.0).forEach { (y, z) ->
                                val image = t.shape.alongX(y, z, 0.0, 60.0)
                                ofBlock[a.alongX(y, z, 0.0, 40.0)] shouldBe EdgeFate.Modified(listOf(image))
                                ofBox[b.alongX(y, z, 40.0, 60.0)] shouldBe EdgeFate.Modified(listOf(image))
                            }
                            // the edges in the glued faces at x = 40 vanish
                            (ofBlock + ofBox).count { it == EdgeFate.Deleted } shouldBe 8
                            t.shared().size shouldBe 4
                        }
                    }
                }
            }
        }

        "S2: two co-circular arcs become one full circle, both Modified".config(enabled = occt, timeout = 120.seconds) {
            fun halfDisc(sign: Double) =
                OcctKernel.extrudeRegion(
                    ProfileRegion(
                        ProfileLoop(
                            listOf(
                                ProfileSegment.Arc(
                                    ProfilePoint(30.0 * sign, 0.0),
                                    ProfilePoint(0.0, 30.0 * sign),
                                    ProfilePoint(-30.0 * sign, 0.0),
                                ),
                                ProfileSegment.Line(ProfilePoint(-30.0 * sign, 0.0), ProfilePoint(30.0 * sign, 0.0)),
                            ),
                        ),
                    ),
                    10.0,
                )
            halfDisc(1.0).use { a ->
                halfDisc(-1.0).use { b ->
                    OcctKernel.booleanWithHistory(BooleanOperation.UNION, a, b).use { t ->
                        val circles = t.shared().filter { it.kind == EdgeKind.CIRCLE }
                        circles.size shouldBe 2
                        circles.forEach { it.length shouldBe (60.0 * PI plusOrMinus 1e-6) }
                        a.edges.filter { it.kind == EdgeKind.CIRCLE }.forEach {
                            it.length shouldBe (30.0 * PI plusOrMinus 1e-6)
                        }
                    }
                }
            }
        }

        "S3a: a common with a flush inner box shares edges without lengthening either".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            block().use { a ->
                withBox(20.0, 30.0, 10.0) { b ->
                    OcctKernel.booleanWithHistory(BooleanOperation.COMMON, a, b).use { t ->
                        t.shared().size shouldBe 8
                        // every shared image is as long as the shorter (the box's) edge
                        val image = t.shape.alongX(0.0, 10.0, 0.0, 20.0)
                        t.history.operands[0][a.alongX(0.0, 10.0, 0.0, 40.0)] shouldBe
                            EdgeFate.Modified(listOf(image))
                        t.history.operands[1][b.alongX(0.0, 10.0, 0.0, 20.0)] shouldBe
                            EdgeFate.Modified(listOf(image))
                    }
                }
            }
        }

        "S3b: a union with a flush inner box lengthens only the inner box's edge".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            block().use { a ->
                withBox(20.0, 30.0, 10.0) { b ->
                    OcctKernel.booleanWithHistory(BooleanOperation.UNION, a, b).use { t ->
                        val image = t.shape.alongX(0.0, 10.0, 0.0, 40.0)
                        t.history.operands[0][a.alongX(0.0, 10.0, 0.0, 40.0)] shouldBe
                            EdgeFate.Modified(listOf(image))
                        t.history.operands[1][b.alongX(0.0, 10.0, 0.0, 20.0)] shouldBe
                            EdgeFate.Modified(listOf(image))
                    }
                }
            }
        }

        "S3c: a cut with coincident tool edges shares no image".config(enabled = occt, timeout = 120.seconds) {
            block().use { a ->
                withBox(20.0, 30.0, 10.0) { tool ->
                    OcctKernel.booleanWithHistory(BooleanOperation.CUT, a, tool).use { it.shared().shouldBeEmpty() }
                }
                withBox(10.0, 30.0, 5.0, x = 30.0, z = 5.0) { step ->
                    OcctKernel.booleanWithHistory(BooleanOperation.CUT, a, step).use { it.shared().shouldBeEmpty() }
                }
            }
        }

        "S5: the section edges of an overlapping union are no images of operand edges".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            block().use { a ->
                withBox(20.0, 30.0, 10.0, x = 30.0, z = 5.0) { b ->
                    OcctKernel.booleanNamed(BooleanOperation.UNION, a, b, listOf(BooleanSection)).use { named ->
                        val section = named.generation.images(BooleanSection, GeneratedRole.SECTION)
                        section.size shouldBe 2
                        val operandImages =
                            named.history.operands
                                .flatten()
                                .flatMap { it.resultEdges }
                        section.filter { it in operandImages }.shouldBeEmpty()
                    }
                }
            }
        }

        "S4: unary operations on a box give no two input edges the same image".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeBox(40.0, 30.0, 10.0).use { box ->
                val top = box.faces.single { it.normal != null && it.centroid.z > 9.0 }.index
                val side = box.faces.single { it.normal != null && it.centroid.x > 39.0 }.index
                val neutral = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)
                mapOf(
                    "translate" to { OcctKernel.translateWithHistory(box, 5.0, 0.0, 0.0) },
                    "mirror" to { OcctKernel.mirrorWithHistory(box, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0) },
                    "fillet" to { OcctKernel.filletWithHistory(box, listOf(0), 2.0) },
                    "chamfer" to { OcctKernel.chamferWithHistory(box, listOf(0), 2.0) },
                    "shell" to { OcctKernel.shellWithHistory(box, listOf(top), 1.0) },
                    "draft" to { OcctKernel.draftWithHistory(box, listOf(side), 3.0, neutral) },
                ).forEach { (name, operation) ->
                    operation().use { t ->
                        val images =
                            t.history.operands
                                .single()
                                .flatMap { it.resultEdges }
                        withClue(name) { images.size shouldBe images.toSet().size }
                    }
                }
            }
        }
    })
