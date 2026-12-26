package dev.kstep.mcp

import dev.kstep.rules.report.VerifyReport
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path
import java.time.LocalDate

/**
 * What the `verify` tool needs from the outside: judging a script file in a supervised subprocess (ADR-0199).
 * `kstep-mcp` has no dependency on the script host (ADR-0024); `kstep-cli` supplies the implementation and
 * `kstep mcp --allow-scripts` hands it to [buildServer]. Without a runner the tool does not exist.
 */
fun interface VerifyRunner {
    suspend fun verify(request: VerifyRunRequest): VerifyRunResponse
}

/** One run. [scriptPath] was checked by the tool: a real path inside the working folder, no links. */
data class VerifyRunRequest(
    val scriptPath: Path,
    val asOf: LocalDate,
)

/** How a run ended. */
sealed interface VerifyRunResponse {
    /** The verdict is computed by [VerifyReport] itself; a runner cannot state one. */
    class Judged(
        val report: VerifyReport,
    ) : VerifyRunResponse

    /** No verdict. [message] and [details] may hold script text; the tool cleans them before they leave. */
    class Failed(
        val kind: VerifyFailureKind,
        val message: String,
        val code: String? = null,
        val details: List<String> = emptyList(),
    ) : VerifyRunResponse
}

/** The `errorKind` of a run without a verdict. */
enum class VerifyFailureKind(
    val id: String,
) {
    SCRIPT_FAILED("script_failed"),
    INPUT_ERROR("input_error"),
    REPORT_ERROR("report_error"),
    TIMEOUT("timeout"),
    LIMIT_EXCEEDED("limit_exceeded"),
    WORKER_FAILED("worker_failed"),
    INVALID_RESULT("invalid_result"),
}

/** Lets at most one verify worker run at a time: each may use a large heap. */
internal class SerializingVerifyRunner(
    private val delegate: VerifyRunner,
) : VerifyRunner {
    private val lock = Mutex()

    override suspend fun verify(request: VerifyRunRequest): VerifyRunResponse =
        lock.withLock { delegate.verify(request) }
}
