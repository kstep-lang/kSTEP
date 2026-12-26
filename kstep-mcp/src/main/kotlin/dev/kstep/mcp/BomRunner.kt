package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `bill_of_materials` tool needs from the outside: listing the parts of a script file in a supervised
 * subprocess (ADR-0212). `kstep-mcp` has no dependency on the script host (ADR-0024); `kstep-cli` supplies the
 * implementation and `kstep mcp --allow-scripts` hands it to [buildServer]. Without a runner the tool does not exist.
 */
fun interface BomRunner {
    suspend fun list(request: BomRunRequest): BomRunResponse
}

/** One run. [scriptPath] was checked by the tool: a real path inside the working folder, no links. */
data class BomRunRequest(
    val scriptPath: Path,
)

/** How a run ended. */
sealed interface BomRunResponse {
    /** [document] is hostile input; only the tool's rebuilt copy may leave. */
    class Listed(
        val document: JsonObject,
    ) : BomRunResponse

    /** No list. [message] and [details] may hold script text; the tool cleans them before they leave. */
    class Failed(
        val kind: BomFailureKind,
        val message: String,
        val code: String? = null,
        val details: List<String> = emptyList(),
    ) : BomRunResponse
}

/** The `errorKind` of a run without a list. */
enum class BomFailureKind(
    val id: String,
) {
    SCRIPT_FAILED("script_failed"),
    BOM_ERROR("bom_error"),
    TIMEOUT("timeout"),
    LIMIT_EXCEEDED("limit_exceeded"),
    WORKER_FAILED("worker_failed"),
    INVALID_RESULT("invalid_result"),
}

/** Lets at most one parts list worker run at a time: each may use a large heap. */
internal class SerializingBomRunner(
    private val delegate: BomRunner,
) : BomRunner {
    private val lock = Mutex()

    override suspend fun list(request: BomRunRequest): BomRunResponse = lock.withLock { delegate.list(request) }
}
