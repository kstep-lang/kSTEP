package dev.kstep.cli

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.AssemblyInstanceExpander
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Rotation
import dev.kstep.shape.UsagePlacement
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.Joint
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.kinematics.Link
import dev.kstep.shape.kinematics.Mechanism
import dev.kstep.shape.kinematics.MechanismPlacements
import dev.kstep.shape.kinematics.Travel
import dev.kstep.shape.kinematics.movingInstances
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe

/** The poses of the motion worker must be the expansion of the model in the same position (ADR-0219). */
class MotionPoseTest :
    StringSpec({
        "world, motion of the link and rest give the expanded placements of the moved model" {
            val app = applicationContext { application = "config control" }.getOrThrow()
            val prod =
                productContext {
                    name = "engineering"
                    frameOfReference = app
                    disciplineType = "mechanical"
                }.getOrThrow()
            val def =
                productDefinitionContext {
                    name = "engineering"
                    frameOfReference = app
                    lifeCycleStage = "design"
                }.getOrThrow()

            fun part(id: String): ProductDefinition {
                val p =
                    product(id) {
                        name = id
                        frameOfReference = setOf(prod)
                    }.getOrThrow()
                val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
                return productDefinition("$id-D") {
                    formation = f
                    frameOfReference = def
                }.getOrThrow()
            }

            fun usage(
                id: String,
                parent: ProductDefinition,
                child: ProductDefinition,
            ): NextAssemblyUsageOccurrence =
                nextAssemblyUsageOccurrence(id) {
                    name = id
                    relatingProductDefinition = parent
                    relatedProductDefinition = child
                }.getOrThrow()

            // machine > axis (moving mechanism) > carriage unit > tool
            val machine = part("MACHINE")
            val axis = part("AXIS")
            val unit = part("UNIT")
            val bed = part("BED")
            val tool = part("TOOL")
            val uAxis = usage("U-AXIS", machine, axis)
            val uBed = usage("U-BED", axis, bed)
            val uUnit = usage("U-UNIT", axis, unit)
            val uTool = usage("U-TOOL", unit, tool)
            val roots: List<Any> = listOf(uAxis, uBed, uUnit, uTool)
            val placements =
                listOf(
                    UsagePlacement(uAxis, RigidPlacement(Vec3(100.0, 5.0, 0.0), Rotation.about(Vec3.Z, 90.0))),
                    UsagePlacement(uUnit, RigidPlacement(Vec3(10.0, 0.0, 3.0), Rotation.about(Vec3.X, 30.0))),
                    UsagePlacement(uTool, RigidPlacement(Vec3(0.0, 7.0, 0.0), Rotation.about(Vec3.Y, 45.0))),
                )
            val ground = Link("ground", listOf(uBed), true)
            val car = Link("car", listOf(uUnit), false)
            val turn = Joint("turn", JointKind.REVOLUTE, ground, car, Vec3(1.0, 2.0, 3.0), Vec3.Z, null, 0.0..90.0)
            val mechanism = Mechanism(axis, "m", listOf(ground, car), listOf(turn), emptyList())
            val shaped = listOf(bed, tool)
            val travel = Travel.of(listOf(mechanism), null)
            val instances = AssemblyInstanceExpander.expand(roots, shaped, placements).instances
            val moving = movingInstances(instances, placements, mechanism)
            for (value in listOf(0.0, 37.5, 90.0)) {
                val solved = travel.at(value)
                val moved = MechanismPlacements.at(solved, roots, shaped, placements)
                val expected = AssemblyInstanceExpander.expand(roots, shaped, moved).instances
                expected.size shouldBe instances.size
                expected.forEachIndexed { index, instance ->
                    val pose = moving[index].pose(solved)
                    for (p in listOf(Vec3.ZERO, Vec3(100.0, 0.0, 0.0), Vec3(0.0, 100.0, 0.0), Vec3(0.0, 0.0, 100.0))) {
                        (pose.apply(p) - instance.placement.apply(p)).norm() shouldBeLessThan 1e-9
                    }
                }
            }
        }
    })
