package dev.kstep.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

// `kstep interference <script.kstep.kts>` (ADR-0216, experimental): interference and clearance check of an assembly.
// The check runs in a supervised worker JVM (InterferenceWorker); this file parses the command line, runs the worker
// and accepts its report only when everything agrees.

private const val COMMAND = "interference"
private const val CLEARANCE = "--clearance"
private const val FORMAT = "--format"
private const val REPORT_FILE = "report"
internal const val MAX_CLEARANCE_MM = 1e6
internal const val MAX_INTERFERENCE_REPORT_BYTES = 8 * 1024 * 1024
private const val MAX_SHOWN_DETAILS = 5
private const val NOTHING_KNOWN = "nothing is known about the assembly"

/** The stable codes of `kstep interference` (ADR-0216). */
internal object KStepInterferenceCodes {
    const val NO_ASSEMBLY = "KSTEP-X-001"
    const val UNUSABLE_STRUCTURE = "KSTEP-X-002"
    const val SEVERAL_TOP_ASSEMBLIES = "KSTEP-X-003"
    const val OCCT_UNAVAILABLE = "KSTEP-X-004"
    const val LIMIT = "KSTEP-X-005"
    const val WORKER = "KSTEP-X-006"
}

/** The verdict of a report and the exit code that goes with it (ADR-0216 D5). */
internal enum class InterferenceVerdict(
    val id: String,
    val exitCode: Int,
) {
    CLEAR("clear", 0),
    FINDINGS("findings", 3),
    INCOMPLETE("incomplete", 4),
}

// `interference <script> [--clearance <mm>] [--format text|json]`
internal fun resolveInterferenceCommand(rest: List<String>): CliCommand {
    var scriptPath: String? = null
    var clearance: Double? = null
    var json: Boolean? = null
    var i = 0
    while (i < rest.size) {
        when (val arg = rest[i]) {
            CLEARANCE -> {
                if (clearance != null) return givenTwice(COMMAND, CLEARANCE)
                val text = rest.getOrNull(i + 1) ?: return missingValue(COMMAND, CLEARANCE)
                clearance = parseClearance(text) ?: return invalidValue(COMMAND, CLEARANCE, text)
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
    return CliCommand.Interference(script, clearance ?: 0.0, json ?: false)
}

/** A finite number from 0 to [MAX_CLEARANCE_MM], or `null`. */
internal fun parseClearance(text: String): Double? {
    val value = text.toDoubleOrNull() ?: return null
    if (!value.isFinite() || value < 0.0 || value > MAX_CLEARANCE_MM) return null
    return if (value == 0.0) 0.0 else value
}

/** How a run ended: the [report] for stdout (only when accepted) and the lines for stderr. */
internal class InterferenceEnd(
    val exitCode: Int,
    val report: ByteArray? = null,
    val errors: List<String> = emptyList(),
)

/**
 * Runs the check in a supervised child JVM, which writes the report into a private folder of this run. The child's
 * stdout carries whatever the script prints and one status line; its stderr is dropped.
 */
internal class InterferenceRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) {
    fun run(command: CliCommand.Interference): InterferenceEnd {
        // Not inside the supervisor's temp folder: that one is removed before the outcome is returned.
        val folder =
            try {
                Files.createTempDirectory("kstep-interference").toRealPath()
            } catch (_: IOException) {
                return noReport("the private folder of the run could not be created")
            }
        try {
            val report = folder.resolve(REPORT_FILE)
            val script = File(command.scriptPath).toPath().toAbsolutePath().normalize()
            val outcome =
                supervisorFactory(timeoutMillis, McpScriptRunner.MAX_STDOUT_BYTES).runWith { workerTmp ->
                    ImportWorkerLaunch.command(
                        listOf(
                            script.toString(),
                            CLEARANCE,
                            command.clearanceMm.toString(),
                            FORMAT,
                            if (command.json) "json" else "text",
                            "--out",
                            report.toString(),
                        ),
                        timeoutMillis,
                        mainClass = InterferenceWorker.MAIN_CLASS,
                        tmpDir = workerTmp,
                        extraJvmOptions = listOf("-Djava.awt.headless=true"),
                    )
                }
            return judgeInterferenceWorker(outcome, report, command.json)
        } finally {
            deleteTreeQuietly(folder)
        }
    }
}

private fun noReport(problem: String): InterferenceEnd =
    InterferenceEnd(1, errors = listOf("${KStepInterferenceCodes.WORKER}: $problem; $NOTHING_KNOWN"))

/**
 * Judges the end of [InterferenceWorker]. Fail closed: a report needs a `success` status line whose verdict fits the
 * exit code, and a readable bounded file (in the JSON format with the same schema and verdict).
 */
internal fun judgeInterferenceWorker(
    outcome: WorkerOutcome,
    report: Path,
    json: Boolean,
): InterferenceEnd =
    when (outcome) {
        is WorkerOutcome.TimedOut -> noReport("the check ran longer than the limit and was stopped")
        is WorkerOutcome.OutputOverflow -> noReport("the script printed more than the limit and was stopped")
        is WorkerOutcome.StartFailed -> noReport("the worker could not be started")
        is WorkerOutcome.IncompleteOutput -> noReport("the worker did not end cleanly")
        is WorkerOutcome.Exited -> judgeExitedInterference(outcome, report, json)
    }

private fun judgeExitedInterference(
    outcome: WorkerOutcome.Exited,
    report: Path,
    json: Boolean,
): InterferenceEnd {
    val line = lastJsonLine(outcome.stdout)
    if (line == null || line.text("command") != COMMAND) {
        return noReport("the worker ended without a result (exit code ${outcome.exitCode})")
    }
    val status = line.text("status")
    if (status == "error" && outcome.exitCode == 1) return InterferenceEnd(1, errors = workerErrors(line))
    val verdict = InterferenceVerdict.entries.firstOrNull { it.id == line.text("verdict") }
    if (status != "success" || verdict == null || verdict.exitCode != outcome.exitCode) {
        return noReport("the worker returned a contradictory result")
    }
    val read = readBoundedRegularFile(report, MAX_INTERFERENCE_REPORT_BYTES) as? BoundedRead.Ok
    if (read == null || (json && !reportAgrees(read.bytes, verdict))) {
        return noReport("the worker left no readable report")
    }
    return InterferenceEnd(verdict.exitCode, read.bytes)
}

private fun workerErrors(line: JsonObject): List<String> {
    val message = line.text("message") ?: "the check failed"
    val code = line.text("code")?.let { "$it: " }.orEmpty()
    val details =
        (line["details"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            .orEmpty()
            .take(MAX_SHOWN_DETAILS)
    return listOf(code + message) + details
}

/** Hostile: the depth of the nesting is not limited by the size of the file. */
private fun reportAgrees(
    bytes: ByteArray,
    verdict: InterferenceVerdict,
): Boolean {
    val document =
        try {
            Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    return document != null && document.text("schema") == INTERFERENCE_SCHEMA && document.text("verdict") == verdict.id
}

/** `kstep interference`: the report on stdout, everything else on stderr. */
internal fun runInterference(
    command: CliCommand.Interference,
    runner: InterferenceRunner = InterferenceRunner(),
): Int {
    if (!File(command.scriptPath).isFile) {
        errLine("kstep interference: '${shown(command.scriptPath)}' is not a readable script file")
        return 1
    }
    val end = runner.run(command)
    end.errors.forEach { errLine(printableReport("kstep interference: $it")) }
    val report = end.report ?: return end.exitCode
    System.out.write(report)
    System.out.flush()
    if (System.out.checkError()) {
        errLine("kstep interference: the report was not written completely")
        return 1
    }
    return end.exitCode
}
