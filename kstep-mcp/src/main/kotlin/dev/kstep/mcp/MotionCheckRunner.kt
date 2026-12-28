package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `motion` and `list_joints` tools need from the outside: checking the travel of a mechanism of a script file in a supervised
 * subprocess (ADR-0226). Like [InterferenceCheckRunner], `kstep-cli` supplies the implementation and
 * `kstep mcp --allow-scripts` hands it to [buildServer]. Without a runner the tools do not exist.
 */
interface MotionCheckRunner {
    suspend fun check(request: MotionRunRequest): MotionRunResponse

    /** The joints of the script's mechanisms, for `list_joints`; nothing is checked. [scriptPath] as in a request. */
    suspend fun joints(scriptPath: Path): JointListResponse
}

/** How a run of `list_joints` ended. */
sealed interface JointListResponse {
    /** [document] is hostile input; only the tool's rebuilt copy may leave. */
    class Listed(
        val document: JsonObject,
    ) : JointListResponse

    /** No list, like [MotionRunResponse.Failed]. */
    class Failed(
        val kind: MotionFailureKind,
        val message: String,
        val code: String? = null,
        val details: List<String> = emptyList(),
    ) : JointListResponse
}

/** One run. [scriptPath] was checked by the tool: a real path inside the working folder, no links. */
data class MotionRunRequest(
    val scriptPath: Path,
    /** The joint that names the freedom to check, `null` for the only one. */
    val joint: String?,
) {
    init {
        require(joint == null || isJointId(joint)) { "joint must be a joint id" }
    }

    companion object {
        /** A letter, then up to 63 letters, digits, `_` or `-`; the whole text, so no line break at the end. */
        private val JOINT_ID = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")

        fun isJointId(text: String): Boolean = JOINT_ID.matches(text)
    }
}

/** How a run ended. */
sealed interface MotionRunResponse {
    /** [document] is hostile input; only the tool's rebuilt copy may leave. */
    class Checked(
        val document: JsonObject,
    ) : MotionRunResponse

    /** No report. [message] and [details] may hold script text; the tool cleans them before they leave. */
    class Failed(
        val kind: MotionFailureKind,
        val message: String,
        val code: String? = null,
        val details: List<String> = emptyList(),
    ) : MotionRunResponse
}

/** The `errorKind` of a run without a report. */
enum class MotionFailureKind(
    val id: String,
) {
    SCRIPT_FAILED("script_failed"),
    MOTION_ERROR("motion_error"),
    GEOMETRY_UNAVAILABLE("geometry_unavailable"),
    TIMEOUT("timeout"),
    LIMIT_EXCEEDED("limit_exceeded"),
    WORKER_FAILED("worker_failed"),
    INVALID_RESULT("invalid_result"),
}

/** Lets at most one motion worker run at a time, for both tools: each may use a large heap. */
internal class SerializingMotionCheckRunner(
    private val delegate: MotionCheckRunner,
) : MotionCheckRunner {
    private val lock = Mutex()

    override suspend fun check(request: MotionRunRequest): MotionRunResponse = lock.withLock { delegate.check(request) }

    override suspend fun joints(scriptPath: Path): JointListResponse = lock.withLock { delegate.joints(scriptPath) }
}
