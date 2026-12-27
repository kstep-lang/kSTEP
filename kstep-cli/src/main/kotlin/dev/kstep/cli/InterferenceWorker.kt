package dev.kstep.cli

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PositionedModel
import dev.kstep.script.at
import dev.kstep.shape.AssemblyInstanceExpander
import dev.kstep.shape.AssemblyInterference
import dev.kstep.shape.InterferenceLimitException
import dev.kstep.shape.PlacedInstance
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.UncheckedPart
import dev.kstep.shape.kinematics.JointPosition
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.SolvedPosition
import dev.kstep.shape.toGeometryPlacement
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

private const val MAX_MESSAGE_CHARS = 2_000
private const val MAX_DETAIL_CHARS = 500
private const val MAX_DETAILS = 5
private const val FAILED = 1

/** New pairs are only started this long after the worker started; the rest is reported as not checked. */
private val TIME_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(90)

private val ABSOLUTE_PATH = Regex("""(?<![\w.<])(?:[A-Za-z]:[\\/]|/)[^\s,;:'"()=]+""")

/** A failure that ends the check without a report. */
private class InterferenceFailure(
    val code: String?,
    val problem: String,
    val details: List<String> = emptyList(),
) : RuntimeException(problem)

/**
 * Entry point of the subprocess behind `kstep interference` (ADR-0216). Not a user command: only
 * [InterferenceRunner] starts it. It writes the report to a private file and prints one status line.
 */
object InterferenceWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.InterferenceWorker"

    @JvmStatic
    fun main(args: Array<String>) {
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val parsed = parse(args.toList())
        if (parsed == null) {
            errLine("kstep interference worker: invalid arguments")
            exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        }
        val (command, report) = parsed
        ImportWatchdog(DesktopExportWorker.ORPHAN_ARM_MILLIS) {
            Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE)
        }.start()
        // Taken before the script runs: a script may replace System.out.
        val out = System.out
        exitProcess(
            guardAgainstScriptExit({
                writeInterferenceError(out, null, "the process was ended before the check was finished")
            }) { runInterferenceWork(command, report, out) },
        )
    }

    /** Exactly `<script> --clearance <mm> --format <f> --out <file> [--at <joint>=<value>]`; else `null`. */
    internal fun parse(args: List<String>): Pair<CliCommand.Interference, Path>? {
        if (args.size != ARG_COUNT && args.size != ARG_COUNT_AT) return null
        val script = args[0]
        val report = args[ARG_COUNT - 1]
        var at: JointPosition? = null
        if (args.size == ARG_COUNT_AT) {
            if (args[ARG_COUNT] != AT) return null
            at = parseJointPosition(args[ARG_COUNT + 1]) ?: return null
        }
        if (script.startsWith("-") || script.isBlank() || report.startsWith("-") || report.isBlank()) return null
        if (args[1] != "--clearance" || args[3] != "--format" || args[5] != "--out") return null
        val clearance = parseClearance(args[2]) ?: return null
        val json =
            when (args[4]) {
                "json" -> true
                "text" -> false
                else -> return null
            }
        return CliCommand.Interference(script, clearance, json, at) to Path.of(report)
    }

    private const val ARG_COUNT = 7
    private const val ARG_COUNT_AT = 9
}

private fun writeInterferenceError(
    out: PrintStream,
    code: String?,
    message: String,
    details: List<String> = emptyList(),
) = writeStatus(
    out,
    buildJsonObject {
        put("command", "interference")
        put("status", "error")
        put("code", code)
        put("message", message.take(MAX_MESSAGE_CHARS))
        put("details", JsonArray(details.take(MAX_DETAILS).map { JsonPrimitive(it.take(MAX_DETAIL_CHARS)) }))
    },
)

// With a leading line break so that what a script printed before cannot join the line.
private fun writeStatus(
    out: PrintStream,
    line: JsonObject,
) {
    out.print("\n" + asciiJson(line.toString()) + "\n")
    out.flush()
}

/** Writes [report] and the status line; the return value is the exit code (0, 3, 4 or 1 for an error). */
internal fun runInterferenceWork(
    command: CliCommand.Interference,
    report: Path,
    out: PrintStream,
    availability: () -> OcctAvailability = OcctKernel::availability,
    clock: () -> Long = System::nanoTime,
): Int {
    val start = clock()
    return try {
        // Before the script runs: without the bridge a script would fail with an unclear error of its first solid.
        val occt = availability()
        if (occt is OcctAvailability.Unavailable) {
            throw InterferenceFailure(
                KStepInterferenceCodes.OCCT_UNAVAILABLE,
                "interference check is not available: ${withoutPaths(occt.reason)}",
            )
        }
        val result = check(command, start, clock)
        val text = renderReport(command, result)
        try {
            Files.writeString(report, text)
        } catch (e: IOException) {
            throw InterferenceFailure(
                KStepInterferenceCodes.WORKER,
                "the report was not written (${e::class.simpleName})",
            )
        }
        writeStatus(
            out,
            buildJsonObject {
                put("command", "interference")
                put("status", "success")
                put("verdict", result.verdict.id)
                command.at?.let { put("position", positionArgument(it)) }
            },
        )
        result.verdict.exitCode
    } catch (e: InterferenceFailure) {
        writeInterferenceError(out, e.code, e.problem, e.details)
        FAILED
    } catch (e: InterferenceLimitException) {
        writeInterferenceError(out, KStepInterferenceCodes.LIMIT, e.message.orEmpty())
        FAILED
    }
}

private fun withoutPaths(text: String): String = ABSOLUTE_PATH.replace(text, "<path>")

private fun renderReport(
    command: CliCommand.Interference,
    result: InterferenceResult,
): String {
    fun tooLarge(): Nothing =
        throw InterferenceLimitException("the report would be larger than $MAX_INTERFERENCE_REPORT_BYTES bytes")
    // Before building anything: one long name repeated on many lines must not exhaust the memory.
    if (estimatedReportLength(result, command.json) > MAX_INTERFERENCE_REPORT_BYTES) tooLarge()
    val text = if (command.json) interferenceJson(result) else interferenceText(result)
    if (text.toByteArray(Charsets.UTF_8).size > MAX_INTERFERENCE_REPORT_BYTES) tooLarge()
    return text
}

private fun check(
    command: CliCommand.Interference,
    start: Long,
    clock: () -> Long,
): InterferenceResult {
    val script = File(command.scriptPath)
    if (!script.isFile) throw InterferenceFailure(null, "the script file is not readable")
    // ADR-0205: no values files, the volumes and distances of the report would reveal them.
    val outcome = KStepScriptHost.evalRecording(script).outcome
    if (outcome !is KStepScriptOutcome.Success) {
        val failure = bomScriptFailure(outcome)
        throw InterferenceFailure(failure.code, failure.problem, failure.details)
    }
    return try {
        val at = command.at
        if (at == null) {
            checkModel(outcome.model, command.clearanceMm, start, clock)
        } else {
            val positioned = positionedModel(outcome.model, at)
            checkModel(positioned.model, command.clearanceMm, start, clock, positioned.position)
        }
    } finally {
        closeShapes(outcome.model)
    }
}

// ADR-0218: a refused position ends the check without a report.
private fun positionedModel(
    model: KStepModel,
    at: JointPosition,
): PositionedModel =
    try {
        model.at(at)
    } catch (e: KinematicsException) {
        throw InterferenceFailure(e.code, model.display.clean(e.message.orEmpty()))
    }

private fun checkModel(
    model: KStepModel,
    clearanceMm: Double,
    start: Long,
    clock: () -> Long,
    position: SolvedPosition? = null,
): InterferenceResult {
    val shapeOf = IdentityHashMap<ProductDefinition, ShapeAssignment>()
    for (assignment in model.shapes) {
        if (shapeOf.put(assignment.productDefinition, assignment) != null) {
            throw InterferenceFailure(
                KStepInterferenceCodes.UNUSABLE_STRUCTURE,
                "more than one shape is bound to product definition '${assignment.productDefinition.id}'; " +
                    "combine several bodies with OcctKernel.compound(...) (ADR-0036)",
            )
        }
    }
    // As the export does: with both on one definition it is unclear what a placement moves.
    for (sketch in model.sketches) {
        if (shapeOf.containsKey(sketch.productDefinition)) {
            throw InterferenceFailure(
                KStepInterferenceCodes.UNUSABLE_STRUCTURE,
                "product definition '${sketch.productDefinition.id}' is bound to both a shape and a sketch",
            )
        }
    }
    val instances = expandedInstances(model)
    val unchecked =
        ArrayList(AssemblyInterference.uncheckedUsages(model.roots, model.shapes.map { it.productDefinition }))
    val usable = usableDefinitions(instances, shapeOf, unchecked)
    addNotInAssembly(model, instances, unchecked)
    val result =
        relateInstances(instances, shapeOf, usable, unchecked, clearanceMm) {
            clock() - start < TIME_BUDGET_NANOS
        }
    return if (position == null) result else result.at(position, model.display.clean(position.mechanism.name))
}

private fun expandedInstances(model: KStepModel): List<PlacedInstance> {
    val expansion =
        try {
            AssemblyInterference.rejectUsageCycles(model.roots)
            val shaped = model.shapes.map { it.productDefinition }
            AssemblyInstanceExpander.expand(
                model.roots,
                shaped,
                // sketch products have no body (ADR-0144): their placements are not an error here
                AssemblyInterference.bodyPlacements(
                    model.roots,
                    shaped,
                    model.sketches.map { it.productDefinition },
                    model.placements,
                ),
            )
        } catch (e: ShapeExportException) {
            throw InterferenceFailure(
                KStepInterferenceCodes.UNUSABLE_STRUCTURE,
                "the assembly structure cannot be used: ${withoutPaths(printableReport(e.message.orEmpty(), false))}",
            )
        }
    if (expansion.instances.isEmpty()) {
        throw InterferenceFailure(KStepInterferenceCodes.NO_ASSEMBLY, "there is no assembly with placed bodies")
    }
    if (expansion.rootCount > 1) {
        throw InterferenceFailure(
            KStepInterferenceCodes.SEVERAL_TOP_ASSEMBLIES,
            "there are ${expansion.rootCount} top assemblies; they have no common coordinate system",
        )
    }
    if (expansion.instances.size > AssemblyInterference.MAX_INSTANCES) {
        throw InterferenceLimitException(
            "more than ${AssemblyInterference.MAX_INSTANCES} instances (${expansion.instances.size})",
        )
    }
    return expansion.instances
}

// One measurement per definition; a definition without a usable solid is reported once and left out.
private fun usableDefinitions(
    instances: List<PlacedInstance>,
    shapeOf: Map<ProductDefinition, ShapeAssignment>,
    unchecked: MutableList<UncheckedPart>,
): IdentityHashMap<ProductDefinition, Boolean> {
    val usable = IdentityHashMap<ProductDefinition, Boolean>()
    for (instance in instances) {
        val definition = instance.productDefinition
        if (usable.containsKey(definition)) continue
        val problem =
            try {
                val measurement = shapeOf.getValue(definition).shape.measurement
                when {
                    measurement.solidCount == 0 -> "no_solid"
                    !measurement.valid || !(measurement.volume > 0.0) -> "invalid_shape"
                    else -> null
                }
            } catch (_: IllegalStateException) {
                "invalid_shape"
            }
        usable[definition] = problem == null
        if (problem != null) unchecked += uncheckedInstance(instance, problem)
    }
    return usable
}

private fun addNotInAssembly(
    model: KStepModel,
    instances: List<PlacedInstance>,
    unchecked: MutableList<UncheckedPart>,
) {
    val used = IdentityHashMap<ProductDefinition, Boolean>()
    instances.forEach { used[it.productDefinition] = true }
    for (assignment in model.shapes) {
        val definition = assignment.productDefinition
        if (!used.containsKey(definition)) {
            unchecked += UncheckedPart(definition.id, definition.formation.ofProduct.id, "not_in_assembly")
        }
    }
}

private fun pathText(instance: PlacedInstance): String = instance.path.joinToString("/").ifEmpty { "root" }

private fun uncheckedInstance(
    instance: PlacedInstance,
    reason: String,
) = UncheckedPart(pathText(instance), instance.productDefinition.formation.ofProduct.id, reason)

private fun relateInstances(
    instances: List<PlacedInstance>,
    shapeOf: Map<ProductDefinition, ShapeAssignment>,
    usable: Map<ProductDefinition, Boolean>,
    unchecked: MutableList<UncheckedPart>,
    clearanceMm: Double,
    timeLeft: () -> Boolean,
): InterferenceResult {
    val copies = ArrayList<OcctShape>()
    try {
        // Position in the list of all instances of each placed copy.
        val numbers = ArrayList<Int>()
        val boxes = ArrayList<dev.kstep.geometry.BoundingBox>()
        instances.forEachIndexed { index, instance ->
            if (usable.getValue(instance.productDefinition)) {
                try {
                    val copy =
                        OcctKernel.transformed(
                            shapeOf.getValue(instance.productDefinition).shape,
                            instance.placement.toGeometryPlacement(),
                        )
                    copies += copy
                    val box = OcctKernel.outerBox(copy)
                    if (box == null) {
                        unchecked += uncheckedInstance(instance, "no_shape")
                        copies.removeAt(copies.lastIndex).close()
                    } else {
                        numbers += index
                        boxes += box
                    }
                } catch (_: OcctGeometryException) {
                    unchecked += uncheckedInstance(instance, "geometry_error")
                    if (copies.size > numbers.size) copies.removeAt(copies.lastIndex).close()
                } catch (_: ShapeExportException) {
                    unchecked += uncheckedInstance(instance, "geometry_error")
                } catch (_: IllegalArgumentException) {
                    unchecked += uncheckedInstance(instance, "geometry_error")
                }
            }
        }
        val checked =
            AssemblyInterference.check(boxes, clearanceMm, timeLeft) { i, j ->
                OcctKernel.bodyRelation(copies[i], copies[j])
            }
        return InterferenceResult(
            clearanceMm = clearanceMm,
            instances =
                instances.map { ReportInstance(pathText(it), it.productDefinition.formation.ofProduct.id) },
            pairs = checked.pairs.map { it.copy(first = numbers[it.first], second = numbers[it.second]) },
            boxSeparatedPairs = checked.boxSeparatedPairs,
            boxSeparatedMinimumMm = checked.boxSeparatedMinimumMm,
            unchecked = unchecked,
        )
    } finally {
        copies.forEach { runCatching { it.close() } }
    }
}
