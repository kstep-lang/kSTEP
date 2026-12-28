package dev.kstep.cli

import dev.kstep.mcp.JointListResponse
import dev.kstep.mcp.MotionCheckRunner
import dev.kstep.mcp.MotionFailureKind
import dev.kstep.mcp.MotionRunRequest
import dev.kstep.mcp.MotionRunResponse
import dev.kstep.shape.kinematics.KStepKinematicsCodes
import dev.kstep.shape.kinematics.KStepTravelCodes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path

/**
 * Runs the MCP tools `motion` and `list_joints` (ADR-0226) with the same supervised worker and the same fail closed judge as
 * `kstep motion` ([MotionRunner]); the child's stderr is dropped and never reaches the MCP client.
 */
class McpMotionRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) : MotionCheckRunner {
    override suspend fun check(request: MotionRunRequest): MotionRunResponse =
        withContext(Dispatchers.IO) {
            MotionRunner(timeoutMillis, supervisorFactory)
                .outcome(CliCommand.Motion(request.scriptPath.toString(), request.joint, json = true))
                .toMotionResponse()
        }

    override suspend fun joints(scriptPath: Path): JointListResponse =
        withContext(Dispatchers.IO) {
            JointListRunner(timeoutMillis, supervisorFactory).outcome(scriptPath.toString()).toJointListResponse()
        }
}

/** The codes of a mechanism or assembly that cannot be checked. */
private val MOTION_CODES =
    setOf(
        KStepTravelCodes.NO_MECHANISM,
        KStepTravelCodes.SEVERAL_FREEDOMS,
        KStepTravelCodes.NO_RANGE,
        KStepTravelCodes.NO_TRAVEL,
        KStepKinematicsCodes.UNKNOWN_JOINT,
        KStepKinematicsCodes.OUT_OF_RANGE,
        KStepKinematicsCodes.NOTHING_MOVES,
        KStepInterferenceCodes.NO_ASSEMBLY,
        KStepInterferenceCodes.UNUSABLE_STRUCTURE,
        KStepInterferenceCodes.SEVERAL_TOP_ASSEMBLIES,
    )

internal fun InterferenceOutcome.toMotionResponse(): MotionRunResponse =
    when (this) {
        is InterferenceOutcome.Accepted ->
            document?.let { MotionRunResponse.Checked(it) }
                ?: MotionRunResponse.Failed(
                    MotionFailureKind.INVALID_RESULT,
                    "the worker left no readable report",
                    KStepInterferenceCodes.WORKER,
                )
        is InterferenceOutcome.WorkerError -> MotionRunResponse.Failed(motionKindOf(code), message, code, details)
        is InterferenceOutcome.NoReport ->
            MotionRunResponse.Failed(
                motionKindOf(problem),
                "$message; nothing is known about the travel",
                KStepInterferenceCodes.WORKER,
            )
    }

internal fun InterferenceOutcome.toJointListResponse(): JointListResponse =
    when (this) {
        is InterferenceOutcome.Accepted ->
            document?.let { JointListResponse.Listed(it) }
                ?: JointListResponse.Failed(
                    MotionFailureKind.INVALID_RESULT,
                    "the worker left no readable list",
                    KStepInterferenceCodes.WORKER,
                )
        is InterferenceOutcome.WorkerError -> JointListResponse.Failed(motionKindOf(code), message, code, details)
        is InterferenceOutcome.NoReport ->
            JointListResponse.Failed(
                motionKindOf(problem),
                "$message; nothing is known about the joints",
                KStepInterferenceCodes.WORKER,
            )
    }

internal fun motionKindOf(problem: NoReportProblem): MotionFailureKind =
    when (problem) {
        NoReportProblem.TIMEOUT -> MotionFailureKind.TIMEOUT
        NoReportProblem.OUTPUT_LIMIT -> MotionFailureKind.LIMIT_EXCEEDED
        NoReportProblem.WORKER -> MotionFailureKind.WORKER_FAILED
        NoReportProblem.INVALID -> MotionFailureKind.INVALID_RESULT
    }

// A code of the script, or none, is a failure of the script.
internal fun motionKindOf(code: String?): MotionFailureKind =
    when (code) {
        in MOTION_CODES -> MotionFailureKind.MOTION_ERROR
        KStepInterferenceCodes.OCCT_UNAVAILABLE -> MotionFailureKind.GEOMETRY_UNAVAILABLE
        KStepInterferenceCodes.LIMIT -> MotionFailureKind.LIMIT_EXCEEDED
        KStepInterferenceCodes.WORKER -> MotionFailureKind.WORKER_FAILED
        else -> MotionFailureKind.SCRIPT_FAILED
    }
