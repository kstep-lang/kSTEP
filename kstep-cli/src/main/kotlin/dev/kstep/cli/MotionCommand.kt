package dev.kstep.cli

import dev.kstep.core.io.PrivateFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Path

// `kstep motion <script.kstep.kts>` (ADR-0219, experimental): the travel check of a mechanism. Like `interference`
// the work runs in a supervised worker JVM, and its report is only accepted when everything agrees.

private const val COMMAND = "motion"
private const val FORMAT = "--format"
private const val REPORT_FILE = "report"
internal const val JOINT = "--joint"

private val MOTION_JOINT_ID = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")

/** The verdict of a motion report and the exit code that goes with it (ADR-0219). */
internal enum class MotionVerdict(
    val id: String,
    val exitCode: Int,
) {
    CLEAR("clear", 0),
    FINDINGS("findings", 3),
    INCOMPLETE("incomplete", 4),
    UNPROVEN("unproven", 5),
}

internal fun isJointId(text: String): Boolean = MOTION_JOINT_ID.matches(text)

// `motion <script> [--joint <id>] [--format text|json]`
internal fun resolveMotionCommand(rest: List<String>): CliCommand {
    var scriptPath: String? = null
    var joint: String? = null
    var json: Boolean? = null
    var i = 0
    while (i < rest.size) {
        when (val arg = rest[i]) {
            JOINT -> {
                if (joint != null) return givenTwice(COMMAND, JOINT)
                val text = rest.getOrNull(i + 1) ?: return missingValue(COMMAND, JOINT)
                if (!isJointId(text)) return invalidValue(COMMAND, JOINT, text)
                joint = text
                i += 2
            }
            FORMAT -> {
                if (json != null) return givenTwice(COMMAND, FORMAT)
                val text = rest.getOrNull(i + 1) ?: return missingValue(COMMAND, FORMAT)
                json =
                    when (text) {
                        "text" -> false
                        "json" -> true
                        else -> return invalidValue(COMMAND, FORMAT, text)
                    }
                i += 2
            }
            else -> {
                if (arg.startsWith("-")) return unknownOption(COMMAND, arg)
                if (scriptPath != null) return unexpectedArgument(COMMAND, arg)
                scriptPath = arg
                i += 1
            }
        }
    }
    val script = scriptPath ?: return missingArg(COMMAND, "<script.kstep.kts>")
    return CliCommand.Motion(script, joint, json ?: false)
}

/** Runs the travel check in a supervised child JVM, which writes the report into a private folder of this run. */
internal class MotionRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) {
    fun run(command: CliCommand.Motion): InterferenceEnd = outcome(command).toEnd()

    /** The judged end of one run, for the command line and the MCP tool alike. */
    fun outcome(command: CliCommand.Motion): InterferenceOutcome {
        val folder =
            try {
                PrivateFiles.createTempDirectory("kstep-motion").toRealPath()
            } catch (_: IOException) {
                return interferenceNoReport(
                    NoReportProblem.WORKER,
                    "the private folder of the run could not be created",
                )
            }
        try {
            val report = folder.resolve(REPORT_FILE)
            val script = File(command.scriptPath).toPath().toAbsolutePath().normalize()
            val outcome =
                supervisorFactory(timeoutMillis, McpScriptRunner.MAX_STDOUT_BYTES).runWith { workerTmp ->
                    ImportWorkerLaunch.command(
                        listOf(
                            script.toString(),
                            FORMAT,
                            if (command.json) "json" else "text",
                            "--out",
                            report.toString(),
                        ) + command.joint?.let { listOf(JOINT, it) }.orEmpty(),
                        timeoutMillis,
                        mainClass = MotionWorker.MAIN_CLASS,
                        tmpDir = workerTmp,
                        extraJvmOptions = listOf("-Djava.awt.headless=true"),
                    )
                }
            return judgeMotionOutcome(outcome, report, command.json, command.joint)
        } finally {
            deleteTreeQuietly(folder)
        }
    }
}

/**
 * Lists the joints of a script in a supervised child JVM (the second form of [MotionWorker], ADR-0226). There is no
 * report file: the joints are in the status line, which is the document of an accepted outcome.
 */
internal class JointListRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) {
    fun outcome(scriptPath: String): InterferenceOutcome {
        val script = File(scriptPath).toPath().toAbsolutePath().normalize()
        val outcome =
            supervisorFactory(timeoutMillis, McpScriptRunner.MAX_STDOUT_BYTES).runWith { workerTmp ->
                ImportWorkerLaunch.command(
                    listOf(script.toString(), MotionWorker.LIST_JOINTS),
                    timeoutMillis,
                    mainClass = MotionWorker.MAIN_CLASS,
                    tmpDir = workerTmp,
                    extraJvmOptions = listOf("-Djava.awt.headless=true"),
                )
            }
        if (outcome !is WorkerOutcome.Exited) return unfinished(outcome)
        val line = lastJsonLine(outcome.stdout)
        if (line == null || line.text("command") != MotionWorker.JOINT_LIST) return noResult(outcome.exitCode)
        val status = line.text("status")
        if (status == "error" && outcome.exitCode == 1) return interferenceWorkerError(line)
        if (status != "success" || outcome.exitCode != 0) return invalid("the worker returned a contradictory result")
        return InterferenceOutcome.Accepted(0, ByteArray(0), line)
    }
}

/**
 * Judges the end of [MotionWorker]. Fail closed: a report needs a `success` status line whose verdict fits the exit
 * code, and a readable bounded file (in the JSON format with the same schema and verdict). With [joint] the status line
 * and the JSON report must name it.
 */
internal fun judgeMotionOutcome(
    outcome: WorkerOutcome,
    report: Path,
    json: Boolean,
    joint: String?,
): InterferenceOutcome =
    if (outcome is WorkerOutcome.Exited) judgeExitedMotion(outcome, report, json, joint) else unfinished(outcome)

// The ends that leave no status line to judge.
private fun unfinished(outcome: WorkerOutcome): InterferenceOutcome =
    when (outcome) {
        is WorkerOutcome.TimedOut ->
            interferenceNoReport(NoReportProblem.TIMEOUT, "the check ran longer than the limit and was stopped")
        is WorkerOutcome.OutputOverflow ->
            interferenceNoReport(NoReportProblem.OUTPUT_LIMIT, "the script printed more than the limit and was stopped")
        is WorkerOutcome.StartFailed -> interferenceNoReport(NoReportProblem.WORKER, "the worker could not be started")
        is WorkerOutcome.IncompleteOutput ->
            interferenceNoReport(NoReportProblem.WORKER, "the worker did not end cleanly")
        is WorkerOutcome.Exited -> noResult(outcome.exitCode)
    }

private fun noResult(exitCode: Int): InterferenceOutcome =
    interferenceNoReport(NoReportProblem.WORKER, "the worker ended without a result (exit code $exitCode)")

private fun invalid(message: String): InterferenceOutcome = interferenceNoReport(NoReportProblem.INVALID, message)

private fun judgeExitedMotion(
    outcome: WorkerOutcome.Exited,
    report: Path,
    json: Boolean,
    joint: String?,
): InterferenceOutcome {
    val line = lastJsonLine(outcome.stdout)
    if (line == null || line.text("command") != COMMAND) return noResult(outcome.exitCode)
    val status = line.text("status")
    if (status == "error" && outcome.exitCode == 1) return interferenceWorkerError(line)
    val verdict = MotionVerdict.entries.firstOrNull { it.id == line.text("verdict") }
    if (status != "success" || verdict == null || verdict.exitCode != outcome.exitCode) {
        return invalid("the worker returned a contradictory result")
    }
    val jointAgrees = if (joint == null) "joint" !in line else line.text("joint") == joint
    if (!jointAgrees) return invalid("the worker did not check the requested joint")
    val read = readBoundedRegularFile(report, MAX_INTERFERENCE_REPORT_BYTES) as? BoundedRead.Ok
    val document = if (read != null && json) agreeingMotionReport(read.bytes, verdict, joint) else null
    if (read == null || (json && document == null)) return invalid("the worker left no readable report")
    return InterferenceOutcome.Accepted(verdict.exitCode, read.bytes, document)
}

/** Hostile: the depth of the nesting is not limited by the size of the file. */
private fun agreeingMotionReport(
    bytes: ByteArray,
    verdict: MotionVerdict,
    joint: String?,
): JsonObject? {
    val document =
        try {
            Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    return document?.takeIf {
        it.text("schema") == MOTION_SCHEMA &&
            it.text("verdict") == verdict.id &&
            (joint == null || (it["travel"] as? JsonObject)?.text("joint") == joint)
    }
}

/** `kstep motion`: the report on stdout, everything else on stderr. */
internal fun runMotion(
    command: CliCommand.Motion,
    runner: MotionRunner = MotionRunner(),
): Int {
    if (!File(command.scriptPath).isFile) {
        errLine("kstep motion: '${shown(command.scriptPath)}' is not a readable script file")
        return 1
    }
    val end = runner.run(command)
    end.errors.forEach { errLine(printableReport("kstep motion: $it")) }
    val report = end.report ?: return end.exitCode
    System.out.write(report)
    System.out.flush()
    if (System.out.checkError()) {
        errLine("kstep motion: the report was not written completely")
        return 1
    }
    return end.exitCode
}
