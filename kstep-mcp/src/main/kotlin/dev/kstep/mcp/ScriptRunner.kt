package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `run_script` tool needs from the outside: running a script file in a supervised subprocess (ADR-0133).
 * `kstep-mcp` has no dependency on the script host (ADR-0024); `kstep-cli` supplies the implementation and
 * `kstep mcp --allow-scripts` hands it to [buildServer]. Without a runner the tool does not exist.
 */
fun interface ScriptRunner {
    suspend fun run(request: ScriptRunRequest): ScriptRunResponse
}

/**
 * One run. [scriptPath] and [out] were checked by the tool (inside the working folder, no links); [out] is always a
 * file that does not exist yet: either the caller's `out` or a file in a throw-away folder (a dry run).
 */
data class ScriptRunRequest(
    val scriptPath: Path,
    val validateModel: Boolean,
    val out: Path,
    /** The worker's format id: `step` (default), `dxf` or `svg` (sketch drawings, ADR-0137). */
    val format: String = "step",
    /** Part parameter overrides keyed `<partId>.<name>` (ADR-0193); values only, never script text. */
    val parameters: Map<String, Double> = emptyMap(),
    /** Measure the registered shapes (STEP output only, ADR-0188). */
    val measure: Boolean = true,
    /** Ask the worker for its `partReport` object (ADR-0193). */
    val partReport: Boolean = false,
)

/**
 * How the run ended: [json] is the worker's one result line (`status` `success` or `error`), or `null` when there was no
 * readable result; [timedOut] says the run was stopped for taking too long. The worker's stderr is never part of this.
 */
data class ScriptRunResponse(
    val json: JsonObject?,
    val timedOut: Boolean = false,
    val exitCode: Int? = null,
)

/**
 * Lets at most one run of [delegate] happen at a time. `list_parameters` and `set_parameters` share one instance
 * (ADR-0193); `run_script` is not serialised.
 */
internal class SerializingScriptRunner(
    private val delegate: ScriptRunner,
) : ScriptRunner {
    private val lock = Mutex()

    override suspend fun run(request: ScriptRunRequest): ScriptRunResponse = lock.withLock { delegate.run(request) }
}
