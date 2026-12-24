package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `read_pmi` tool (and `run_script`'s `include_pmi`) needs from the outside: reading the semantic PMI of a
 * STEP file in a supervised subprocess (ADR-0164 wave 6h). `kstep-mcp` depends only on `kstep-core` and `kstep-step21`
 * (ADR-0024), so `kstep-cli` supplies the implementation and `kstep mcp --allow-pmi-read` hands it to [buildServer].
 * Without a reader the tool does not exist.
 */
fun interface PmiReader {
    suspend fun read(request: PmiReadRequest): PmiReadResponse
}

/** One read. [stepPath] was checked by the tool (inside the working folder, no links) or is a file the tool owns. */
data class PmiReadRequest(
    val stepPath: Path,
)

/**
 * The worker's one result document: `{"status":"success","command":"pmi","pmi":{...}}` or
 * `{"status":"error","errorKind":..,"code":..,"message":..}`; [json] is `null` when there was no readable result. The
 * worker's stderr is never part of this, and the document is treated as hostile input by the tools.
 */
data class PmiReadResponse(
    val json: JsonObject?,
)

/** Lets at most one PMI worker run at a time: every worker may use a large heap, so parallel reads are not allowed. */
internal class SerializingPmiReader(
    private val delegate: PmiReader,
) : PmiReader {
    private val lock = Mutex()

    override suspend fun read(request: PmiReadRequest): PmiReadResponse = lock.withLock { delegate.read(request) }
}
