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
import dev.kstep.shape.AssemblyInterference
import dev.kstep.shape.ContactRules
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private const val FAILED = 1

/**
 * Entry point of the subprocess behind `kstep interference` (ADR-0216). Not a user command: only
 * [InterferenceRunner] starts it. It writes the report to a private file and prints one status line.
 */
object InterferenceWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.InterferenceWorker"

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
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
) = writeErrorStatus(out, "interference", code, message, details)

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
            throw AssemblyCheckFailure(
                KStepInterferenceCodes.OCCT_UNAVAILABLE,
                "interference check is not available: ${withoutPaths(occt.reason)}",
            )
        }
        val result = check(command, start, clock)
        val text = renderReport(command, result)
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
                put("command", "interference")
                put("status", "success")
                put("verdict", result.verdict.id)
                command.at?.let { put("position", positionArgument(it)) }
            },
        )
        result.verdict.exitCode
    } catch (e: AssemblyCheckFailure) {
        writeInterferenceError(out, e.code, e.problem, e.details)
        FAILED
    } catch (e: InterferenceLimitException) {
        writeInterferenceError(out, KStepInterferenceCodes.LIMIT, e.message.orEmpty())
        FAILED
    }
}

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
    if (!script.isFile) throw AssemblyCheckFailure(null, "the script file is not readable")
    // ADR-0205: no values files, the volumes and distances of the report would reveal them.
    val outcome = KStepScriptHost.evalRecording(script).outcome
    if (outcome !is KStepScriptOutcome.Success) {
        val failure = bomScriptFailure(outcome)
        throw AssemblyCheckFailure(failure.code, failure.problem, failure.details)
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
        throw AssemblyCheckFailure(e.code, model.display.clean(e.message.orEmpty()))
    }

private fun checkModel(
    model: KStepModel,
    clearanceMm: Double,
    start: Long,
    clock: () -> Long,
    position: SolvedPosition? = null,
): InterferenceResult {
    val shapeOf = shapesByDefinition(model)
    val instances = expandedInstances(model)
    val unchecked =
        ArrayList(AssemblyInterference.uncheckedUsages(model.roots, model.shapes.map { it.productDefinition }))
    val usable = usableDefinitions(instances, shapeOf, unchecked)
    addNotInAssembly(model, instances, unchecked)
    val result =
        relateInstances(instances, shapeOf, usable, unchecked, clearanceMm, ContactRules(model.contacts)) {
            clock() - start < CHECK_TIME_BUDGET_NANOS
        }
    return if (position == null) result else result.at(position, model.display.clean(position.mechanism.name))
}

private fun relateInstances(
    instances: List<PlacedInstance>,
    shapeOf: Map<ProductDefinition, ShapeAssignment>,
    usable: Map<ProductDefinition, Boolean>,
    unchecked: MutableList<UncheckedPart>,
    clearanceMm: Double,
    contacts: ContactRules,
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
            AssemblyInterference.check(
                boxes,
                clearanceMm,
                timeLeft,
                { i, j -> contacts.allows(instances[numbers[i]].usagePath, instances[numbers[j]].usagePath) },
            ) { i, j -> OcctKernel.bodyRelation(copies[i], copies[j]) }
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
