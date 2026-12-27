package dev.kstep.shape

import dev.kstep.geometry.RevolutionFace
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private fun face(
    kind: Int = RevolutionFace.CYLINDER,
    py: Double = 40.0,
    dx: Double = 1.0,
    dy: Double = 0.0,
) = RevolutionFace(kind, 3.0, py, 40.0, dx, dy, 0.0, 5.0, 5.0, 6.283185307179586, 0.0, 10.0)

private fun proven(
    planes: List<Vec3>,
    revolution: List<RevolutionFace>,
    faces: Int,
) = RotationSymmetry.isProven(planes, revolution, faces, Vec3(10.0, 40.0, 40.0), Vec3.X)

/** The proof of a rotation symmetry from carrier surfaces (ADR-0219). */
class RotationSymmetryTest :
    StringSpec({
        val caps = listOf(Vec3.X, Vec3.X * -1.0)

        "a coaxial cylinder with its caps, a cone, a torus and a sphere on the axis are symmetric" {
            proven(caps, listOf(face()), 3) shouldBe true
            proven(caps, listOf(face(RevolutionFace.CONE), face(RevolutionFace.TORUS, dx = -1.0)), 4) shouldBe true
            proven(emptyList(), listOf(face(RevolutionFace.SPHERE, dx = 0.0, dy = 1.0)), 1) shouldBe true
        }

        "a flat, an offset or tilted cylinder, an unknown face and no face are not" {
            proven(caps + Vec3.Z, listOf(face()), 4) shouldBe false
            proven(caps, listOf(face(py = 40.001)), 3) shouldBe false
            proven(caps, listOf(face(dx = 1.0, dy = 1e-6)), 3) shouldBe false
            proven(caps, listOf(face(RevolutionFace.SPHERE, py = 41.0)), 3) shouldBe false
            // A freeform face is in neither list: the count does not add up.
            proven(caps, listOf(face()), 4) shouldBe false
            proven(emptyList(), emptyList(), 0) shouldBe false
        }
    })
