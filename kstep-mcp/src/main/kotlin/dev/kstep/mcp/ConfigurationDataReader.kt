package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `read_configuration` tool needs from the outside: reading the configuration data of a STEP file in a
 * supervised subprocess (ADR-0240). `kstep-mcp` depends only on `kstep-core` and `kstep-step21` (ADR-0024), so
 * `kstep-cli` supplies the implementation and `kstep mcp --allow-configuration-read` hands it to [buildServer]. Without
 * a reader the tool does not exist.
 */
fun interface ConfigurationDataReader {
    suspend fun read(request: ConfigurationReadRequest): ConfigurationReadResponse
}

/** One read. [stepPath] was checked by the tool (inside the working folder, no links). */
data class ConfigurationReadRequest(
    val stepPath: Path,
)

/**
 * The worker's one result document: `{"status":"success","command":"configuration",...}` or
 * `{"status":"error","errorKind":..,"message":..}`; [json] is `null` when there was no readable result. The worker's
 * stderr is never part of this, and the document is treated as hostile input by the tool. Deliberately not a
 * `data class`: the values can be personal data and stay out of `toString`.
 */
class ConfigurationReadResponse(
    val json: JsonObject?,
) {
    override fun toString(): String = "ConfigurationReadResponse(values not shown)"
}

/** Lets at most one configuration worker run at a time: every worker may use a large heap. */
internal class SerializingConfigurationDataReader(
    private val delegate: ConfigurationDataReader,
) : ConfigurationDataReader {
    private val lock = Mutex()

    override suspend fun read(request: ConfigurationReadRequest): ConfigurationReadResponse =
        lock.withLock { delegate.read(request) }
}
