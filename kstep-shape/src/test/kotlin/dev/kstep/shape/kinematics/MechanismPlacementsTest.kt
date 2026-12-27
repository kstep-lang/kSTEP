package dev.kstep.shape.kinematics

import dev.kstep.shape.AssemblyInstanceExpander
import dev.kstep.shape.PlacementFixtures
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.UsagePlacement
import dev.kstep.shape.Vec3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

private fun solved(
    axis: Axis,
    value: Double,
    joint: String = "slide",
) = MechanismSolver.solve(axis.mechanism, JointPosition(joint, value))

/** The placements of one position (ADR-0218). */
class MechanismPlacementsTest :
    StringSpec({
        "position 0 returns the given list" {
            val axis = Axis()
            val placements = listOf(UsagePlacement(axis.carUsage, RigidPlacement(Vec3(20.0, 10.0, 21.0))))
            MechanismPlacements.at(solved(axis, 0.0), axis.roots, listOf(axis.car), placements) shouldBeSameInstanceAs
                placements
        }

        "moved entries are replaced in place, new ones are appended, ground is untouched" {
            val axis = Axis()
            val bedEntry = UsagePlacement(axis.bedUsage, RigidPlacement(Vec3(1.0, 0.0, 0.0)))
            val carEntry = UsagePlacement(axis.carUsage, RigidPlacement(Vec3(20.0, 10.0, 21.0)))
            val result =
                MechanismPlacements.at(
                    solved(axis, 12.5),
                    axis.roots,
                    listOf(axis.bed, axis.car, axis.rod),
                    listOf(carEntry, bedEntry),
                )
            result.map { it.usage } shouldBe listOf(axis.carUsage, axis.bedUsage, axis.rodUsage)
            result[0].placement.translation shouldBe Vec3(32.5, 10.0, 21.0)
            result[1] shouldBeSameInstanceAs bedEntry
        }

        "a component without a body gets no entry and the expansion still runs" {
            val axis = Axis()
            val result = MechanismPlacements.at(solved(axis, 2.0), axis.roots, listOf(axis.car), emptyList())
            result.map { it.usage } shouldBe listOf(axis.carUsage)
            AssemblyInstanceExpander.expand(axis.roots, listOf(axis.car), result).instances.size shouldBe 1
        }

        "K-013: nothing with a body moves" {
            val axis = Axis()
            shouldThrow<KinematicsException> {
                MechanismPlacements.at(solved(axis, 2.0), axis.roots, listOf(axis.bed), emptyList())
            }.code shouldBe "KSTEP-K-013"
        }

        "full turns of the spindle that move the carriage are a movement" {
            val axis = Axis()
            val result =
                MechanismPlacements.at(solved(axis, 360.0, "spin"), axis.roots, listOf(axis.car), emptyList())
            result.single().placement.translation shouldBe Vec3(-5.0, 0.0, 0.0)
        }

        "a sub-assembly moves as a whole" {
            val axis = Axis()
            val sub = PlacementFixtures.pd("SUB")
            val inner = PlacementFixtures.usage("U-IN", axis.car, sub)
            val roots = axis.roots + inner
            val innerEntry = UsagePlacement(inner, RigidPlacement(Vec3(0.0, 3.0, 0.0)))
            val result = MechanismPlacements.at(solved(axis, 4.0), roots, listOf(sub), listOf(innerEntry))
            result[0] shouldBeSameInstanceAs innerEntry
            result[1].usage shouldBeSameInstanceAs axis.carUsage
            AssemblyInstanceExpander
                .expand(roots, listOf(sub), result)
                .instances
                .single()
                .placement.translation shouldBe Vec3(4.0, 3.0, 0.0)
        }
    })
