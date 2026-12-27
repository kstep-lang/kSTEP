package dev.kstep.cli

import dev.kstep.mcp.InterferenceCheckRunner
import dev.kstep.mcp.InterferenceFailureKind
import dev.kstep.mcp.InterferenceRunRequest
import dev.kstep.mcp.InterferenceRunResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs the MCP tool `interference` (ADR-0216) with the same supervised worker and the same fail closed judge as
 * `kstep interference` ([InterferenceRunner]); the child's stderr is dropped and never reaches the MCP client.
 */
class McpInterferenceRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) : InterferenceCheckRunner {
    override suspend fun check(request: InterferenceRunRequest): InterferenceRunResponse =
        withContext(Dispatchers.IO) {
            InterferenceRunner(timeoutMillis, supervisorFactory)
                .outcome(CliCommand.Interference(request.scriptPath.toString(), request.clearanceMm, json = true))
                .toMcpResponse()
        }
}

/** The codes of a structure that cannot be checked. */
private val STRUCTURE_CODES =
    setOf(
        KStepInterferenceCodes.NO_ASSEMBLY,
        KStepInterferenceCodes.UNUSABLE_STRUCTURE,
        KStepInterferenceCodes.SEVERAL_TOP_ASSEMBLIES,
    )

internal fun InterferenceOutcome.toMcpResponse(): InterferenceRunResponse =
    when (this) {
        is InterferenceOutcome.Accepted ->
            document?.let { InterferenceRunResponse.Checked(it) }
                ?: InterferenceRunResponse.Failed(
                    InterferenceFailureKind.INVALID_RESULT,
                    "the worker left no readable report",
                    KStepInterferenceCodes.WORKER,
                )
        is InterferenceOutcome.WorkerError -> InterferenceRunResponse.Failed(kindOf(code), message, code, details)
        is InterferenceOutcome.NoReport ->
            InterferenceRunResponse.Failed(
                when (problem) {
                    NoReportProblem.TIMEOUT -> InterferenceFailureKind.TIMEOUT
                    NoReportProblem.OUTPUT_LIMIT -> InterferenceFailureKind.LIMIT_EXCEEDED
                    NoReportProblem.WORKER -> InterferenceFailureKind.WORKER_FAILED
                    NoReportProblem.INVALID -> InterferenceFailureKind.INVALID_RESULT
                },
                "$message; nothing is known about the assembly",
                KStepInterferenceCodes.WORKER,
            )
    }

// A code of the script, or none, is a failure of the script.
private fun kindOf(code: String?): InterferenceFailureKind =
    when (code) {
        in STRUCTURE_CODES -> InterferenceFailureKind.INTERFERENCE_ERROR
        KStepInterferenceCodes.OCCT_UNAVAILABLE -> InterferenceFailureKind.GEOMETRY_UNAVAILABLE
        KStepInterferenceCodes.LIMIT -> InterferenceFailureKind.LIMIT_EXCEEDED
        KStepInterferenceCodes.WORKER -> InterferenceFailureKind.WORKER_FAILED
        else -> InterferenceFailureKind.SCRIPT_FAILED
    }
