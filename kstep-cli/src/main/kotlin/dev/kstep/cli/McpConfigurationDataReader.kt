package dev.kstep.cli

import dev.kstep.mcp.ConfigurationDataReader
import dev.kstep.mcp.ConfigurationReadRequest
import dev.kstep.mcp.ConfigurationReadResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Reads the configuration data of a STEP file for the MCP tool `read_configuration` (ADR-0240): [ConfigurationWorker]
 * in a supervised child JVM, with the same bounds as `kstep import` (heap 2g, `ExitOnOutOfMemoryError`, wall-clock
 * kill, orphan bound, own temp directory, 16 MiB of output). An abnormal end is judged by [judgeWorkerOutcome]. The
 * child's stderr is dropped here and never reaches the MCP client.
 */
class McpConfigurationDataReader(
    private val timeoutMillis: Long = ImportWatchdog.resolveTimeoutMillis(),
    private val maxStdoutBytes: Int = ImportWorkerSupervisor.MAX_STDOUT_BYTES,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
    private val workerCommand: (path: String, workerTmp: java.nio.file.Path, timeoutMillis: Long) -> List<String> =
        { path, workerTmp, timeout ->
            ImportWorkerLaunch.command(
                listOf(path),
                timeout,
                mainClass = ConfigurationWorker.MAIN_CLASS,
                tmpDir = workerTmp,
                extraJvmOptions = listOf("-Djava.awt.headless=true"),
            )
        },
) : ConfigurationDataReader {
    override suspend fun read(request: ConfigurationReadRequest): ConfigurationReadResponse =
        withContext(Dispatchers.IO) {
            val outcome =
                try {
                    supervisorFactory(timeoutMillis, maxStdoutBytes).runWith { workerTmp ->
                        workerCommand(request.stepPath.toString(), workerTmp, timeoutMillis)
                    }
                } catch (e: IllegalStateException) {
                    WorkerOutcome.StartFailed(e.message.orEmpty())
                }
            when (val verdict = judgeWorkerOutcome(true, timeoutMillis, outcome, "configuration")) {
                is WorkerVerdict.PassThrough -> ConfigurationReadResponse(parseJson(verdict.stdout))
                is WorkerVerdict.Failure ->
                    ConfigurationReadResponse(
                        buildJsonObject {
                            put("status", "error")
                            put("command", "configuration")
                            put("errorKind", verdict.kind.jsonKind)
                            put("message", verdict.message)
                        },
                    )
            }
        }

    private fun parseJson(stdout: ByteArray): JsonObject? =
        try {
            Json.parseToJsonElement(String(stdout, ImportWorkerLaunch.stdoutCharset()).trim()) as? JsonObject
        } catch (_: Exception) {
            null
        }
}
