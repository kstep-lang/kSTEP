package dev.kstep.desktop.pick

import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.model.MotionStop
import dev.kstep.desktop.pick.TestScenes.triangle
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

class MotionPoseTest :
    StringSpec({
        val (mesh, table) = TestScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))

        "a stop moves only the moved part, its box and its centroid, and leaves the originals" {
            val before = mesh.mesh.coordinates.copyOf()
            val moved = movedScene(mesh, table, MotionScenes.linearAxis(), 2)
            moved.mesh.mesh.coordinates
                .take(9) shouldBe before.take(9)
            moved.mesh.mesh.coordinates[9] shouldBe before[9] + 100.0
            moved.mesh.colorAt(1) shouldBe mesh.colorAt(1)
            val part = moved.pickParts.parts[1]
            part.bboxMin[0] shouldBe table.parts[1].bboxMin[0] + 100.0
            part.centroid[0] shouldBe table.parts[1].centroid[0] + 100.0
            moved.pickParts.parts[0] shouldBeSameInstanceAs table.parts[0]
            mesh.mesh.coordinates.toList() shouldBe before.toList()
        }

        "the start position, a bad index and another part count give the same objects" {
            val freedom = MotionScenes.linearAxis()
            for (scene in listOf(
                movedScene(mesh, table, freedom, 0),
                movedScene(mesh, table, freedom, 99),
                movedScene(mesh, table, MotionScenes.linearAxis(partGroup = intArrayOf(0)), 2),
            )) {
                scene.mesh shouldBeSameInstanceAs mesh
                scene.pickParts shouldBeSameInstanceAs table
            }
        }

        "a result that is not finite leaves the part where it was" {
            val good = MotionScenes.linearAxis()
            val bad =
                MotionFreedom(
                    good.joint,
                    good.unit,
                    good.joints,
                    good.held,
                    good.limited,
                    1,
                    good.partGroup,
                    listOf(good.stops[0], MotionStop(5.0, listOf(MotionScenes.shift(Double.MAX_VALUE * 2)))),
                )
            movedScene(mesh, table, bad, 1).mesh shouldBeSameInstanceAs mesh
        }
    })
