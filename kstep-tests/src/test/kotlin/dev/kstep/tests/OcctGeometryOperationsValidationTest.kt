package dev.kstep.tests

import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.Placement
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisLine
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.RevolveFeature
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain

/**
 * Welle J (ADR-0029): the Kotlin-side validation of the new geometry operations. Deliberately NOT
 * gated on OCCT: every input below is rejected BEFORE the availability check (and before any
 * native call), so these cases hold on a machine without OCCT too.
 */
class OcctGeometryOperationsValidationTest :
    StringSpec({
        val square =
            listOf(ProfilePoint(1.0, 0.0), ProfilePoint(2.0, 0.0), ProfilePoint(2.0, 1.0), ProfilePoint(1.0, 1.0))

        "makeCone rejects bad radii, height, origin and direction" {
            listOf(
                -1.0,
                OcctKernel.MIN_DIMENSION,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
                OcctKernel.MAX_DIMENSION * 2,
            ).forEach { bad ->
                shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(bad, 1.0, 1.0) }
                shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, bad, 1.0) }
                shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, 2.0, bad) }
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, 2.0, 0.0) }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, 2.0, 2001.0) }.message!! shouldContain
                "times the larger radius"
            shouldThrow<IllegalArgumentException> { OcctKernel.makeSphere(OcctKernel.MAX_SPHERE_RADIUS * 1.01) }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(2.0, 2.0, 1.0) }.message!! shouldContain
                "makeCylinder"
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(0.0, 0.0, 1.0) }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(2.0, 2.0 + 1e-9, 1.0) }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, 2.0, 1.0, x = Double.NaN) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeCone(1.0, 2.0, 1.0, z = OcctKernel.MAX_ABS_COORDINATE * 2)
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, 2.0, 1.0, dirZ = 0.0) }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, 2.0, 1.0, dirZ = 1e-12) }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCone(1.0, 2.0, 1.0, dirX = Double.NaN) }
        }

        "makeBsplineSurface rejects bad grids, degrees, weights and knots before any native call" {
            val p =
                dev.kstep.geometry.select
                    .Point3(0.0, 0.0, 0.0)
            val one = listOf(listOf(p, p))
            shouldThrow<IllegalArgumentException> { OcctKernel.makeBsplineSurface(one, 1, 1) }.message!! shouldContain
                "rows"
            val square = listOf(listOf(p, p), listOf(p, p))
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeBsplineSurface(
                    square,
                    2,
                    1,
                )
            }.message!! shouldContain
                "degreeU"
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeBsplineSurface(square, 1, 1, listOf(listOf(1.0, 0.0), listOf(1.0, 1.0)))
            }.message!! shouldContain "weights[0][1]"
        }

        "makeTorus rejects bad radii, ordering, slenderness, centre and direction" {
            listOf(
                0.0,
                -1.0,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
                OcctKernel.MAX_DIMENSION * 2,
            ).forEach { bad ->
                shouldThrow<IllegalArgumentException> { OcctKernel.makeTorus(bad, 1.0) }
                shouldThrow<IllegalArgumentException> { OcctKernel.makeTorus(10.0, bad) }
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeTorus(2.0, 2.0) }.message!! shouldContain
                "ring torus"
            shouldThrow<IllegalArgumentException> { OcctKernel.makeTorus(1.0, 2.0) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeTorus(
                    OcctKernel.MAX_TORUS_MAJOR_RADIUS * 1.01,
                    1e4,
                )
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeTorus(1001.0, 1.0) }.message!! shouldContain
                "times minorRadius"
            shouldThrow<IllegalArgumentException> { OcctKernel.makeTorus(10.0, 2.0, x = Double.NaN) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeTorus(10.0, 2.0, y = OcctKernel.MAX_ABS_COORDINATE * 2)
            }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeTorus(
                    10.0,
                    2.0,
                    dirX = 0.0,
                    dirY = 0.0,
                    dirZ = 0.0,
                )
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeTorus(10.0, 2.0, dirZ = Double.NaN) }
        }

        "makeSphere rejects bad radius and centre" {
            listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, OcctKernel.MAX_DIMENSION * 2).forEach { bad ->
                shouldThrow<IllegalArgumentException> { OcctKernel.makeSphere(bad) }
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeSphere(1.0, x = Double.NaN) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeSphere(1.0, y = OcctKernel.MAX_ABS_COORDINATE * 2)
            }
        }

        "every revolve entry point rejects a bad axis line before any native call" {
            val loop = ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(10.0, 0.0), 2.0)))
            val disc = ProfileRegion(loop)
            val bad =
                listOf(
                    RevolveAxisLine(dirX = 0.0, dirY = 0.0),
                    RevolveAxisLine(dirX = 1e-12, dirY = 0.0),
                    RevolveAxisLine(dirX = Double.NaN, dirY = 1.0),
                    RevolveAxisLine(dirX = 0.0, dirY = Double.POSITIVE_INFINITY),
                    RevolveAxisLine(originX = Double.NaN, dirX = 0.0, dirY = 1.0),
                    RevolveAxisLine(originY = OcctKernel.MAX_ABS_COORDINATE * 2, dirX = 0.0, dirY = 1.0),
                    // crosses both the square (x in [1, 2]) and the disc (x in [8, 12])
                    RevolveAxisLine(originX = 1.5, originY = 0.5, dirX = 1.0, dirY = 0.0),
                )
            bad.forEach { axis ->
                shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(square, 360.0, axis) }
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.revolveProfileNamed(square, 360.0, axis, emptyList())
                }
                shouldThrow<IllegalArgumentException> { OcctKernel.revolveRegion(disc, 360.0, axis) }
                shouldThrow<IllegalArgumentException> { OcctKernel.revolveRegions(listOf(disc), 360.0, axis) }
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.revolveRegionNamed(disc, 360.0, axis, emptyList())
                }
                shouldThrow<Exception> {
                    FeatureRebuilder.rebuild(FeatureSequence(listOf(RevolveFeature(square, 360.0, axis))))
                }
            }
        }

        "an oblique line crossing the profile, a huge radius and a bad angle are rejected" {
            val diagonal = RevolveAxisLine(dirX = 1.0, dirY = 1.0)
            val crossing = listOf(ProfilePoint(0.0, 1.0), ProfilePoint(1.0, 0.0), ProfilePoint(1.0, 1.0))
            shouldThrow<IllegalArgumentException> {
                OcctKernel.revolveProfile(crossing, 360.0, diagonal)
            }.message!! shouldContain "crosses the rotation axis line"
            val far =
                RevolveAxisLine(
                    originX = -OcctKernel.MAX_ABS_COORDINATE,
                    dirX = 0.0,
                    dirY = 1.0,
                )
            val point = OcctKernel.MAX_ABS_COORDINATE
            val remote = listOf(ProfilePoint(point, 0.0), ProfilePoint(point - 1.0, 0.0), ProfilePoint(point, 1.0))
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(remote, 360.0, far) }
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(square, 0.0, diagonal) }
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(square, 361.0, diagonal) }
        }

        "makeCylinder rejects non-finite or out-of-range radius and height" {
            listOf(
                0.0,
                -1.0,
                OcctKernel.MIN_DIMENSION,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                OcctKernel.MAX_DIMENSION * 2,
            ).forEach { bad ->
                shouldThrow<IllegalArgumentException> { OcctKernel.makeCylinder(bad, 1.0) }
                shouldThrow<IllegalArgumentException> { OcctKernel.makeCylinder(1.0, bad) }
            }
        }

        "makeCylinder rejects a bad origin and a null or non-finite direction" {
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCylinder(1.0, 1.0, x = Double.NaN) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeCylinder(
                    1.0,
                    1.0,
                    y =
                        OcctKernel.MAX_ABS_COORDINATE * 2,
                )
            }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.makeCylinder(
                    1.0,
                    1.0,
                    dirX = 0.0,
                    dirY = 0.0,
                    dirZ = 0.0,
                )
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCylinder(1.0, 1.0, dirZ = 1e-12) }
            shouldThrow<IllegalArgumentException> { OcctKernel.makeCylinder(1.0, 1.0, dirX = Double.POSITIVE_INFINITY) }
        }

        "revolveProfile rejects bad angles" {
            listOf(0.0, -10.0, Double.NaN, 360.0001, Double.POSITIVE_INFINITY).forEach { angle ->
                shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(square, angle) }
            }
        }

        "revolveProfile rejects profiles with too few or too many points and coincident points" {
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(square.take(2)) }
            val big =
                (0..OcctKernel.MAX_REVOLVE_PROFILE_POINTS).map {
                    val a = 2.0 * Math.PI * it / (OcctKernel.MAX_REVOLVE_PROFILE_POINTS + 1)
                    ProfilePoint(10.0 + kotlin.math.cos(a), kotlin.math.sin(a))
                }
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(big) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.revolveProfile(
                    listOf(ProfilePoint(1.0, 0.0), ProfilePoint(1.0, 0.0), ProfilePoint(2.0, 1.0)),
                )
            }
        }

        "revolveProfile rejects a profile crossing the rotation axis, for both axes" {
            val crossingY = listOf(ProfilePoint(-1.0, 0.0), ProfilePoint(1.0, 0.0), ProfilePoint(1.0, 1.0))
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(crossingY, 360.0, RevolveAxis.Y) }
            val crossingX = listOf(ProfilePoint(0.0, -1.0), ProfilePoint(0.0, 1.0), ProfilePoint(1.0, 1.0))
            shouldThrow<IllegalArgumentException> { OcctKernel.revolveProfile(crossingX, 360.0, RevolveAxis.X) }
        }

        "chamfer rejects empty, oversized, negative-index and bad-distance requests" {
            // The shape argument is never reached: validation happens first. A closed dummy is not
            // needed because every failure below precedes withHandle.
            val shape = fakeShapeNeverUsed()
            shouldThrow<IllegalArgumentException> { OcctKernel.chamfer(shape, emptyList(), 1.0) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.chamfer(shape, (0..OcctKernel.MAX_CHAMFER_EDGES).toList(), 1.0)
            }
            shouldThrow<IllegalArgumentException> { OcctKernel.chamfer(shape, listOf(-1), 1.0) }
            listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, OcctKernel.MAX_CHAMFER_DISTANCE * 2).forEach { d ->
                shouldThrow<IllegalArgumentException> { OcctKernel.chamfer(shape, 0, d) }
            }
        }

        "hole rejects invalid diameter, depth and direction" {
            val shape = fakeShapeNeverUsed()
            shouldThrow<IllegalArgumentException> { OcctKernel.hole(shape, 0.0, 1.0, 0.0, 0.0, 0.0) }
            shouldThrow<IllegalArgumentException> { OcctKernel.hole(shape, 1.0, Double.NaN, 0.0, 0.0, 0.0) }
            shouldThrow<IllegalArgumentException> { OcctKernel.hole(shape, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0) }
        }

        "translate rejects non-finite or out-of-range components" {
            val shape = fakeShapeNeverUsed()
            shouldThrow<IllegalArgumentException> { OcctKernel.translate(shape, Double.NaN, 0.0, 0.0) }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.translate(
                    shape,
                    0.0,
                    OcctKernel.MAX_ABS_COORDINATE * 2,
                    0.0,
                )
            }
            shouldThrow<IllegalArgumentException> {
                OcctKernel.transformed(shape, Placement.translation(0.0, 0.0, Double.POSITIVE_INFINITY))
            }
        }
    })

/** A shape that is never dereferenced: all callers fail argument validation before withHandle. */
private fun fakeShapeNeverUsed(): dev.kstep.geometry.OcctShape {
    val ctor = dev.kstep.geometry.OcctShape::class.java.declaredConstructors.first { it.parameterCount == 1 }
    ctor.isAccessible = true
    return ctor.newInstance(0L) as dev.kstep.geometry.OcctShape
}
