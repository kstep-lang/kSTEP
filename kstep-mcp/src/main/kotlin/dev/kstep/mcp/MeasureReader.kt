package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `measure` tool needs from the outside: measuring the parts of a STEP file in a supervised subprocess
 * (ADR-0188). `kstep-mcp` depends only on `kstep-core` and `kstep-step21` (ADR-0024), so `kstep-cli` supplies the
 * implementation and `kstep mcp --allow-measure` hands it to [buildServer]. Without a reader the tool does not exist.
 */
fun interface MeasureReader {
    suspend fun measure(request: MeasureRequest): MeasureResponse
}

/** One measurement. [stepPath] was checked by the tool (inside the working folder, no links). */
data class MeasureRequest(
    val stepPath: Path,
)

/**
 * The worker's one result document: `{"status":"success","command":"measure","parts":[...]}` or
 * `{"status":"error","errorKind":..,"message":..}`; [json] is `null` when there was no readable result. The worker's
 * stderr is never part of this, and the document is treated as hostile input by the tool.
 */
data class MeasureResponse(
    val json: JsonObject?,
)

/** Lets at most one measure worker run at a time: every worker may use a large heap, so parallel runs are not allowed. */
internal class SerializingMeasureReader(
    private val delegate: MeasureReader,
) : MeasureReader {
    private val lock = Mutex()

    override suspend fun measure(request: MeasureRequest): MeasureResponse = lock.withLock { delegate.measure(request) }
}
