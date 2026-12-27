package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `interference` tool needs from the outside: checking the assembly of a script file in a supervised
 * subprocess (ADR-0216). `kstep-mcp` has no dependency on the script host (ADR-0024); `kstep-cli` supplies the
 * implementation and `kstep mcp --allow-scripts` hands it to [buildServer]. Without a runner the tool does not exist.
 */
fun interface InterferenceCheckRunner {
    suspend fun check(request: InterferenceRunRequest): InterferenceRunResponse
}

/**
 * One run. [scriptPath] was checked by the tool: a real path inside the working folder, no links. [clearanceMm] is from
 * 0 to [MAX_CLEARANCE_MM].
 */
data class InterferenceRunRequest(
    val scriptPath: Path,
    val clearanceMm: Double,
) {
    init {
        require(clearanceMm.isFinite() && clearanceMm in 0.0..MAX_CLEARANCE_MM) {
            "clearanceMm must be from 0 to $MAX_CLEARANCE_MM"
        }
    }

    companion object {
        /** The largest clearance, the same as of `kstep interference`. */
        const val MAX_CLEARANCE_MM: Double = 1e6
    }
}

/** How a run ended. */
sealed interface InterferenceRunResponse {
    /** [document] is hostile input; only the tool's rebuilt copy may leave. */
    class Checked(
        val document: JsonObject,
    ) : InterferenceRunResponse

    /** No report. [message] and [details] may hold script text; the tool cleans them before they leave. */
    class Failed(
        val kind: InterferenceFailureKind,
        val message: String,
        val code: String? = null,
        val details: List<String> = emptyList(),
    ) : InterferenceRunResponse
}

/** The `errorKind` of a run without a report. */
enum class InterferenceFailureKind(
    val id: String,
) {
    SCRIPT_FAILED("script_failed"),
    INTERFERENCE_ERROR("interference_error"),
    GEOMETRY_UNAVAILABLE("geometry_unavailable"),
    TIMEOUT("timeout"),
    LIMIT_EXCEEDED("limit_exceeded"),
    WORKER_FAILED("worker_failed"),
    INVALID_RESULT("invalid_result"),
}

/** Lets at most one interference worker run at a time: each may use a large heap. */
internal class SerializingInterferenceCheckRunner(
    private val delegate: InterferenceCheckRunner,
) : InterferenceCheckRunner {
    private val lock = Mutex()

    override suspend fun check(request: InterferenceRunRequest): InterferenceRunResponse =
        lock.withLock { delegate.check(request) }
}
