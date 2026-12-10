package dev.kstep.mcp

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
