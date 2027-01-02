package dev.kstep.cli

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.select.FaceKind
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.at
import dev.kstep.shape.AssemblyInterference
import dev.kstep.shape.ContactRules
import dev.kstep.shape.InterferenceLimitException
import dev.kstep.shape.PlacedInstance
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.RotationSymmetry
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.UncheckedPart
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.kinematics.JointPosition
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.MovingInstance
import dev.kstep.shape.kinematics.SolvedPosition
import dev.kstep.shape.kinematics.Travel
import dev.kstep.shape.kinematics.TravelBody
import dev.kstep.shape.kinematics.TravelException
import dev.kstep.shape.kinematics.TravelProof
import dev.kstep.shape.kinematics.movingInstances
import dev.kstep.shape.toGeometryPlacement
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private const val FAILED = 1

/**
 * Entry point of the subprocess behind `kstep motion` (ADR-0219). Not a user command: only [MotionRunner] starts it.
 * It writes the report to a private file and prints one status line. A second form, `<script> --list-joints`, serves
 * the MCP tool `list_joints` (ADR-0226): the status line carries the joints, nothing is checked and no file written.
 */
object MotionWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.MotionWorker"

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        KotlinLoggingConfiguration.logStartupMessage = false
        val listed = parseJointList(args.toList())
        val parsed = if (listed == null) parse(args.toList()) else null
        if (listed == null && parsed == null) {
            errLine("kstep motion worker: invalid arguments")
            exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        }
        ImportWatchdog(DesktopExportWorker.ORPHAN_ARM_MILLIS) {
            Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE)
        }.start()
        // Taken before the script runs: a script may replace System.out.
        val out = System.out
        val command = if (listed == null) MOTION else JOINT_LIST
        exitProcess(
            guardAgainstScriptExit({
                writeErrorStatus(out, command, null, "the process was ended before the check was finished")
            }) {
                if (listed != null) {
                    runJointList(listed, out)
                } else {
                    val (motion, report) = requireNotNull(parsed)
                    runMotionWork(motion, report, out)
                }
            },
        )
    }

    /** Exactly `<script> --format <f> --out <file> [--joint <id>]`; else `null`. */
    internal fun parse(args: List<String>): Pair<CliCommand.Motion, Path>? {
        if (args.size != ARG_COUNT && args.size != ARG_COUNT_JOINT) return null
        val script = args[0]
        val report = args[ARG_COUNT - 1]
        var joint: String? = null
        if (args.size == ARG_COUNT_JOINT) {
            if (args[ARG_COUNT] != JOINT || !isJointId(args[ARG_COUNT + 1])) return null
            joint = args[ARG_COUNT + 1]
        }
        if (script.startsWith("-") || script.isBlank() || report.startsWith("-") || report.isBlank()) return null
        if (args[1] != "--format" || args[3] != "--out") return null
        val json =
            when (args[2]) {
                "json" -> true
                "text" -> false
                else -> return null
            }
        return CliCommand.Motion(script, joint, json) to Path.of(report)
    }

    /** Exactly `<script> --list-joints`; else `null`. */
    internal fun parseJointList(args: List<String>): String? =
        args
            .takeIf { it.size == 2 && it[1] == LIST_JOINTS }
            ?.first()
            ?.takeIf { it.isNotBlank() && !it.startsWith("-") }

    internal const val LIST_JOINTS = "--list-joints"
    internal const val JOINT_LIST = "motion-joints"
    private const val MOTION = "motion"
    private const val ARG_COUNT = 5
    private const val ARG_COUNT_JOINT = 7
}

/** Writes [report] and the status line; the return value is the exit code (0, 3, 4, 5 or 1 for an error). */
internal fun runMotionWork(
    command: CliCommand.Motion,
    report: Path,
    out: PrintStream,
    availability: () -> OcctAvailability = OcctKernel::availability,
    clock: () -> Long = System::nanoTime,
): Int {
    val start = clock()
    return try {
        requireOcct(availability)
        val result =
            evaluated(command.scriptPath) { model ->
                checkMotionModel(model, command.joint) { clock() - start < CHECK_TIME_BUDGET_NANOS }
            }
        val text = renderMotionReport(command, result)
        try {
            Files.writeString(report, text)
        } catch (e: IOException) {
            throw AssemblyCheckFailure(
                KStepInterferenceCodes.WORKER,
                "the report was not written (${e::class.simpleName})",
            )
        }
        writeStatus(
            out,
            buildJsonObject {
                put("command", "motion")
                put("status", "success")
                put("verdict", result.verdict.id)
                command.joint?.let { put("joint", it) }
            },
        )
        result.verdict.exitCode
    } catch (e: AssemblyCheckFailure) {
        writeErrorStatus(out, "motion", e.code, e.problem, e.details)
        FAILED
    } catch (e: InterferenceLimitException) {
        writeErrorStatus(out, "motion", KStepInterferenceCodes.LIMIT, e.message.orEmpty())
        FAILED
    }
}

/** Writes the status line with the joints of the script's mechanisms; 0, or 1 for an error. Checks nothing. */
internal fun runJointList(
    scriptPath: String,
    out: PrintStream,
    availability: () -> OcctAvailability = OcctKernel::availability,
): Int =
    try {
        requireOcct(availability)
        val list = evaluated(scriptPath) { jointList(it) }
        writeStatus(out, list)
        0
    } catch (e: AssemblyCheckFailure) {
        writeErrorStatus(out, MotionWorker.JOINT_LIST, e.code, e.problem, e.details)
        FAILED
    }

/** The status line of `list_joints`. [freedom] marks the joint that names an independent movement. */
internal fun jointList(model: KStepModel): JsonObject {
    requireShownValues(model)
    val freedoms = Travel.freedomJoints(model.mechanisms)
    return buildJsonObject {
        put("command", MotionWorker.JOINT_LIST)
        put("status", "success")
        putJsonArray("mechanisms") {
            for (mechanism in model.mechanisms) {
                addJsonObject {
                    put("name", model.display.clean(mechanism.name))
                    putJsonArray("joints") {
                        for (joint in mechanism.joints) {
                            addJsonObject {
                                put("id", joint.id)
                                put("kind", joint.kind.id)
                                put("unit", joint.kind.unit)
                                put("from", joint.range?.start)
                                put("to", joint.range?.endInclusive)
                                put("freedom", freedoms.any { it === joint })
                            }
                        }
                    }
                }
            }
        }
    }
}

// ADR-0205: nothing is derived from a model that read values which must not be shown.
private fun requireShownValues(model: KStepModel) {
    if (model.display.withholds) {
        throw AssemblyCheckFailure(null, "the script read withheld values; the travel check does not run with them")
    }
}

private fun requireOcct(availability: () -> OcctAvailability) {
    val occt = availability()
    if (occt is OcctAvailability.Unavailable) {
        throw AssemblyCheckFailure(
            KStepInterferenceCodes.OCCT_UNAVAILABLE,
            "motion check is not available: ${withoutPaths(occt.reason)}",
        )
    }
}

// ADR-0205: no values files, the distances of the report would reveal them.
private fun <T> evaluated(
    scriptPath: String,
    use: (KStepModel) -> T,
): T {
    val script = File(scriptPath)
    if (!script.isFile) throw AssemblyCheckFailure(null, "the script file is not readable")
    val outcome = KStepScriptHost.evalRecording(script).outcome
    if (outcome !is KStepScriptOutcome.Success) {
        val failure = bomScriptFailure(outcome)
        throw AssemblyCheckFailure(failure.code, failure.problem, failure.details)
    }
    return try {
        use(outcome.model)
    } finally {
        closeShapes(outcome.model)
    }
}

private fun renderMotionReport(
    command: CliCommand.Motion,
    result: MotionResult,
): String {
    fun tooLarge(): Nothing =
        throw InterferenceLimitException("the report would be larger than $MAX_INTERFERENCE_REPORT_BYTES bytes")
    if (estimatedMotionReportLength(result, command.json) > MAX_INTERFERENCE_REPORT_BYTES) tooLarge()
    val text = if (command.json) motionJson(result) else motionText(result)
    if (text.toByteArray(Charsets.UTF_8).size > MAX_INTERFERENCE_REPORT_BYTES) tooLarge()
    return text
}

private fun travelOf(
    model: KStepModel,
    joint: String?,
): Travel {
    fun fail(
        code: String,
        message: String?,
    ): Nothing = throw AssemblyCheckFailure(code, model.display.clean(message.orEmpty()))
    return try {
        val travel = Travel.of(model.mechanisms, joint)
        // Refuses a travel that moves no body and placements outside the limits (ADR-0218).
        // Both ends: a joint without a declared range may pass its implicit limit at one end only.
        // 0 is the reference position and always valid.
        for (end in listOf(travel.from, travel.to)) {
            if (end != 0.0) model.at(JointPosition(travel.joint.id, end))
        }
        travel
    } catch (e: TravelException) {
        fail(e.code, e.message)
    } catch (e: KinematicsException) {
        fail(e.code, e.message)
    }
}

private class Body(
    /** Position in the list of all instances. */
    val number: Int,
    val moving: MovingInstance,
    val shape: OcctShape,
    /** The outer box of the unplaced shape. */
    val local: BoundingBox,
    val reference: OcctShape,
)

/** The box of the eight corners of [box] under [placement]: never smaller than the placed content. */
internal fun placedBox(
    box: BoundingBox,
    placement: RigidPlacement,
): BoundingBox {
    var placed: BoundingBox? = null
    for (x in listOf(box.minX, box.maxX)) {
        for (y in listOf(box.minY, box.maxY)) {
            for (z in listOf(box.minZ, box.maxZ)) {
                val p = placement.translation + placement.rotation.apply(Vec3(x, y, z))
                val point = BoundingBox(p.x, p.y, p.z, p.x, p.y, p.z)
                placed = placed?.union(point) ?: point
            }
        }
    }
    return requireNotNull(placed)
}

private fun isSymmetric(
    shape: OcctShape,
    axisPoint: Vec3,
    axis: Vec3,
): Boolean =
    try {
        val normals =
            shape.faces
                .filter { it.kind == FaceKind.PLANE }
                .mapNotNull { face -> face.normal?.let { Vec3(it.x, it.y, it.z) } }
        RotationSymmetry.isProven(normals, OcctKernel.revolutionAxes(shape), shape.topology.faces, axisPoint, axis)
    } catch (_: OcctGeometryException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: IllegalStateException) {
        false
    }

internal fun checkMotionModel(
    model: KStepModel,
    joint: String?,
    timeLeft: () -> Boolean,
): MotionResult {
    requireShownValues(model)
    val travel = travelOf(model, joint)
    val shapeOf = shapesByDefinition(model)
    val instances = expandedInstances(model)
    val unchecked =
        ArrayList(AssemblyInterference.uncheckedUsages(model.roots, model.shapes.map { it.productDefinition }))
    val usable = usableDefinitions(instances, shapeOf, unchecked)
    addNotInAssembly(model, instances, unchecked)
    val moving = movingInstances(instances, model.placements, travel.mechanism)
    val bodies = ArrayList<Body>()
    try {
        collectBodies(instances, moving, shapeOf, usable, unchecked, bodies)
        val world = moving.firstOrNull { it.link != null }?.world ?: RigidPlacement.IDENTITY
        val checked = prove(travel, world, bodies, instances, ContactRules(model.contacts), timeLeft)
        return MotionResult(
            travel = travelInfo(travel, model.display.clean(travel.mechanism.name)),
            instances = instances.map { ReportInstance(pathText(it), it.productDefinition.formation.ofProduct.id) },
            pairs = checked.pairs.map { reportPair(it, bodies[it.first].number, bodies[it.second].number) },
            boxSeparatedPairs = checked.boxSeparatedPairs,
            boxSeparatedMinimumMm = checked.boxSeparatedMinimumMm,
            unchecked = unchecked,
        )
    } finally {
        bodies.forEach { runCatching { it.reference.close() } }
    }
}

private fun collectBodies(
    instances: List<PlacedInstance>,
    moving: List<MovingInstance>,
    shapeOf: Map<ProductDefinition, ShapeAssignment>,
    usable: Map<ProductDefinition, Boolean>,
    unchecked: MutableList<UncheckedPart>,
    bodies: MutableList<Body>,
) {
    instances.forEachIndexed { index, instance ->
        if (!usable.getValue(instance.productDefinition)) return@forEachIndexed
        val shape = shapeOf.getValue(instance.productDefinition).shape
        var copy: OcctShape? = null
        try {
            val local = OcctKernel.outerBox(shape)
            copy = OcctKernel.transformed(shape, instance.placement.toGeometryPlacement())
            if (local == null) {
                unchecked += uncheckedInstance(instance, "no_shape")
            } else {
                bodies += Body(index, moving[index], shape, local, copy)
                copy = null
            }
        } catch (_: OcctGeometryException) {
            unchecked += uncheckedInstance(instance, "geometry_error")
        } catch (_: IllegalArgumentException) {
            unchecked += uncheckedInstance(instance, "geometry_error")
        } finally {
            copy?.close()
        }
    }
}

private fun prove(
    travel: Travel,
    world: RigidPlacement,
    bodies: List<Body>,
    instances: List<PlacedInstance>,
    contacts: ContactRules,
    timeLeft: () -> Boolean,
): dev.kstep.shape.kinematics.TravelCheck {
    // The one turning joint of the freedom, in world coordinates; without one symmetry does not matter.
    val turning = travel.joints.firstOrNull { it.joint.kind != JointKind.PRISMATIC }?.joint
    val travelBodies =
        bodies.map { body ->
            val box = requireNotNull(OcctKernel.outerBox(body.reference)) { "a placed body has no box" }
            val symmetric =
                turning != null &&
                    isSymmetric(
                        body.reference,
                        world.translation + world.rotation.apply(turning.at),
                        world.rotation.apply(turning.axis),
                    )
            TravelBody(box, body.moving.link, symmetric)
        }
    var solved: Pair<Double, SolvedPosition>? = null

    fun pose(
        body: Body,
        t: Double,
    ): RigidPlacement {
        val known = solved?.takeIf { it.first == t } ?: (t to travel.at(t)).also { solved = it }
        return body.moving.pose(known.second)
    }

    // The reference copy of a body that is in its place position, else a copy the caller closes.
    fun <T> placed(
        body: Body,
        t: Double,
        use: (OcctShape) -> T,
    ): T {
        val pose = pose(body, t)
        if (pose == body.moving.reference) return use(body.reference)
        return OcctKernel.transformed(body.shape, pose.toGeometryPlacement()).use(use)
    }
    return TravelProof.check(
        travelBodies,
        travel,
        world,
        { i, j -> contacts.allows(instances[bodies[i].number].usagePath, instances[bodies[j].number].usagePath) },
        timeLeft,
        { i, j, t ->
            AssemblyInterference.boxGap(
                placedBox(bodies[i].local, pose(bodies[i], t)),
                placedBox(bodies[j].local, pose(bodies[j], t)),
            )
        },
        { i, j, t ->
            try {
                placed(bodies[i], t) { a -> placed(bodies[j], t) { b -> OcctKernel.bodyRelation(a, b) } }
            } catch (e: IllegalArgumentException) {
                throw OcctGeometryException("a body could not be placed", e)
            }
        },
    )
}
