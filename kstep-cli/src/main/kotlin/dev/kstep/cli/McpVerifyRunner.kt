package dev.kstep.cli

import dev.kstep.core.io.PrivateFiles
import dev.kstep.mcp.VerifyFailureKind
import dev.kstep.mcp.VerifyRunRequest
import dev.kstep.mcp.VerifyRunResponse
import dev.kstep.mcp.VerifyRunner
import dev.kstep.rules.report.ReportLimits
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.rules.report.VerifyReportFormatException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Path

private const val REPORT_FILE = "report.json"

/**
 * Runs the MCP tool `verify` (ADR-0199) in a supervised child JVM ([McpVerifyWorker]), which writes the report into a
 * private folder of this run. A verdict is only accepted when the exit code, the status line and the report agree
 * ([judgeVerifyWorker]); the child's stderr is dropped and never reaches the MCP client.
 */
class McpVerifyRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) : VerifyRunner {
    override suspend fun verify(request: VerifyRunRequest): VerifyRunResponse =
        withContext(Dispatchers.IO) {
            // Not inside the supervisor's temp folder: that one is removed before the outcome is returned.
            val folder =
                try {
                    PrivateFiles.createTempDirectory("kstep-mcp-verify").toRealPath()
                } catch (_: IOException) {
                    return@withContext VerifyRunResponse.Failed(
                        VerifyFailureKind.WORKER_FAILED,
                        "the private folder of the run could not be created",
                    )
                }
            try {
                val reportFile = folder.resolve(REPORT_FILE)
                val outcome =
                    supervisorFactory(timeoutMillis, McpScriptRunner.MAX_STDOUT_BYTES).runWith { workerTmp ->
                        ImportWorkerLaunch.command(
                            listOf(
                                request.scriptPath.toString(),
                                "--as-of",
                                request.asOf.toString(),
                                "--out",
                                reportFile.toString(),
                            ),
                            timeoutMillis,
                            mainClass = McpVerifyWorker.MAIN_CLASS,
                            tmpDir = workerTmp,
                            extraJvmOptions = listOf("-Djava.awt.headless=true"),
                        )
                    }
                judgeVerifyWorker(outcome, reportFile, request)
            } finally {
                deleteTreeQuietly(folder)
            }
        }
}

/**
 * Judges the end of [McpVerifyWorker] (ADR-0199). Fail closed: exit 3 alone proves nothing (an OutOfMemoryError ends
 * the JVM with 3 too), so a verdict needs the status line, the exit code and the re-read report to agree.
 */
internal fun judgeVerifyWorker(
    outcome: WorkerOutcome,
    reportFile: Path,
    request: VerifyRunRequest,
): VerifyRunResponse =
    when (outcome) {
        is WorkerOutcome.TimedOut ->
            failed(VerifyFailureKind.TIMEOUT, "the script ran longer than the limit and was stopped")
        is WorkerOutcome.OutputOverflow ->
            failed(VerifyFailureKind.LIMIT_EXCEEDED, "the script printed more than the limit and was stopped")
        is WorkerOutcome.StartFailed ->
            failed(VerifyFailureKind.WORKER_FAILED, "the verification worker could not be started")
        is WorkerOutcome.IncompleteOutput ->
            failed(VerifyFailureKind.WORKER_FAILED, "the verification worker did not end cleanly")
        is WorkerOutcome.Exited -> judgeExitedVerify(outcome, reportFile, request)
    }

private fun judgeExitedVerify(
    outcome: WorkerOutcome.Exited,
    reportFile: Path,
    request: VerifyRunRequest,
): VerifyRunResponse {
    val line = lastJsonLine(outcome.stdout)
    if (line == null || line.text("command") != "verify") {
        return failed(
            VerifyFailureKind.WORKER_FAILED,
            "the verification worker ended without a result (exit code ${outcome.exitCode})",
        )
    }
    val status = line.text("status")
    return when {
        status == "error" && outcome.exitCode == VerifyExit.ERROR -> workerError(line)
        status == "success" && outcome.exitCode in VERDICT_EXIT_CODES ->
            judgeReport(line, outcome.exitCode, reportFile, request)
        else -> failed(VerifyFailureKind.INVALID_RESULT, "the verification worker returned a contradictory result")
    }
}

private val VERDICT_EXIT_CODES = setOf(VerifyExit.PASSED, VerifyExit.VIOLATED, VerifyExit.INCOMPLETE)

private fun workerError(line: JsonObject): VerifyRunResponse {
    val code = line.text("code")
    val kind =
        when (code) {
            VerifyCodes.INPUT -> VerifyFailureKind.INPUT_ERROR
            VerifyCodes.REPORT, VerifyCodes.OUTPUT -> VerifyFailureKind.REPORT_ERROR
            else -> VerifyFailureKind.SCRIPT_FAILED
        }
    val details =
        (line["details"] as? JsonArray)
            .orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
    return VerifyRunResponse.Failed(kind, line.text("message") ?: "the script failed", code, details)
}

private fun judgeReport(
    line: JsonObject,
    exitCode: Int,
    reportFile: Path,
    request: VerifyRunRequest,
): VerifyRunResponse {
    val report =
        readWorkerReport(reportFile)
            ?: return failed(VerifyFailureKind.INVALID_RESULT, "the verification worker left no readable report")
    val consistent =
        exitCodeOf(report.verdict) == exitCode &&
            line.text("verdict") == report.verdict.id &&
            report.asOf == request.asOf
    return if (consistent) {
        VerifyRunResponse.Judged(report)
    } else {
        failed(VerifyFailureKind.INVALID_RESULT, "the report does not match the result of the verification worker")
    }
}

/** The report read with the strict reader (which recomputes the verdict), or `null`. */
private fun readWorkerReport(file: Path): VerifyReport? {
    val bytes = readBoundedRegularFile(file, ReportLimits.MAX_DOCUMENT_BYTES) as? BoundedRead.Ok ?: return null
    return try {
        VerifyReportFormat.read(bytes.bytes.inputStream())
    } catch (_: VerifyReportFormatException) {
        null
    } catch (_: IOException) {
        null
    }
}

private fun failed(
    kind: VerifyFailureKind,
    message: String,
): VerifyRunResponse = VerifyRunResponse.Failed(kind, message)

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> = this ?: emptyList()
