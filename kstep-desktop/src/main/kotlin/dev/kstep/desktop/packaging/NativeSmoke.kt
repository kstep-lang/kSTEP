package dev.kstep.desktop.packaging

import dev.kstep.constraints.DistanceConstraint
import dev.kstep.constraints.HorizontalConstraint
import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.constraints.SketchPoint
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.XcafNodeKind
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.system.exitProcess

private const val BOX_VOLUME = 6000.0
private const val RADIUS = 3.0
private const val HEIGHT = 30.0
private const val DISTANCE = 25.0

/**
 * Headless check of the geometry bundled into kSTEP.app (ADR-0154), started by `smoke-desktop-natives.sh` with the
 * bundled runtime and the jars of the app. No window and no Compose. Prints one line per check, then `READY <pid>` and
 * waits until stdin is closed, so that the script can inspect the mapped libraries. Exit 0 ok, 1 a check failed.
 */
object NativeSmoke {
    @JvmStatic
    fun main(args: Array<String>) {
        val failures =
            try {
                run(Path.of(args.single()))
            } catch (e: Throwable) {
                println("FAIL unexpected ${e::class.qualifiedName}: ${e.message}")
                1
            }
        println("READY ${ProcessHandle.current().pid()}")
        System.out.flush()
        while (System.`in`.read() >= 0) Unit
        exitProcess(if (failures == 0) 0 else 1)
    }

    private fun run(dir: Path): Int {
        var failures = 0

        fun check(
            name: String,
            ok: Boolean,
            detail: String,
        ) {
            println("${if (ok) "OK" else "FAIL"} $name: $detail")
            if (!ok) failures++
        }

        val occt = OcctKernel.availability()
        check(
            "occt bridge",
            occt is OcctAvailability.Available && occt.librarySource.startsWith("app bundle"),
            occt.toString(),
        )
        if (occt !is OcctAvailability.Available) return failures

        val expected = BOX_VOLUME - PI * RADIUS * RADIUS * HEIGHT
        val step = dir.resolve("smoke.step")
        OcctKernel.makeBox(10.0, 20.0, HEIGHT).use { box ->
            // a through hole in the middle of the box
            OcctKernel.makeCylinder(RADIUS, HEIGHT, x = 5.0, y = 10.0).use { hole ->
                OcctKernel.cut(box, hole).use { part ->
                    check("cut volume", close(part.volume, expected), "${part.volume} expected $expected")
                    part.writeStepFile(step)
                }
            }
        }
        OcctKernel.readStep(Files.readAllBytes(step)).use { document ->
            val volumes =
                document.nodes
                    .filter { it.kind == XcafNodeKind.PART && it.hasShape }
                    .map { node -> document.partShape(node.index).use { it.volume } }
            check("STEP round trip", volumes.size == 1 && close(volumes.single(), expected), "solids $volumes")
        }

        val gcs = PlaneGcsSolver.availability()
        check(
            "planegcs bridge",
            gcs is PlaneGcsAvailability.Available && gcs.librarySource.startsWith("app bundle"),
            gcs.toString(),
        )
        if (gcs !is PlaneGcsAvailability.Available) return failures
        val result =
            PlaneGcsSolver.solve(
                listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(10.0, 3.0)),
                listOf(HorizontalConstraint(0, 1), DistanceConstraint(0, 1, DISTANCE)),
            )
        val dx = result.points[1].x - result.points[0].x
        check("sketch solve", result.solved && abs(dx - DISTANCE) < 1e-9, "${result.status} dx=$dx")
        return failures
    }

    private fun close(
        actual: Double,
        expected: Double,
    ): Boolean = abs(actual - expected) <= abs(expected) * 1e-6
}
