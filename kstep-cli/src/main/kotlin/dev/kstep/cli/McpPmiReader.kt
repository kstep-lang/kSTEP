package dev.kstep.cli

import dev.kstep.mcp.PmiReadRequest
import dev.kstep.mcp.PmiReadResponse
import dev.kstep.mcp.PmiReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Reads the PMI for the MCP tool `read_pmi` (ADR-0164 wave 6h): [PmiReadWorker] in a supervised child JVM, with the same
 * bounds as `kstep import` (heap 2g, `ExitOnOutOfMemoryError`, wall-clock kill, orphan bound, own temp directory). An
 * abnormal end is judged by [judgeWorkerOutcome] with the command `pmi`: a timeout, an out-of-memory end or an output
 * overflow gives `limit_exceeded`, a crash `read_failed`. The child's stderr is dropped here and never reaches the MCP
 * client.
 */
class McpPmiReader(
    private val timeoutMillis: Long = ImportWatchdog.resolveTimeoutMillis(),
    private val maxStdoutBytes: Int = MAX_STDOUT_BYTES,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
    private val workerCommand: (path: String, workerTmp: java.nio.file.Path, timeoutMillis: Long) -> List<String> =
        { path, workerTmp, timeout ->
            ImportWorkerLaunch.command(
                listOf(path),
                timeout,
                mainClass = PmiReadWorker.MAIN_CLASS,
                tmpDir = workerTmp,
                extraJvmOptions = listOf("-Djava.awt.headless=true"),
            )
        },
) : PmiReader {
    override suspend fun read(request: PmiReadRequest): PmiReadResponse =
        withContext(Dispatchers.IO) {
            val outcome =
                try {
                    supervisorFactory(timeoutMillis, maxStdoutBytes).runWith { workerTmp ->
                        workerCommand(request.stepPath.toString(), workerTmp, timeoutMillis)
                    }
                } catch (e: IllegalStateException) {
                    WorkerOutcome.StartFailed(e.message.orEmpty())
                }
            when (val verdict = judgeWorkerOutcome(true, timeoutMillis, outcome, "pmi")) {
                is WorkerVerdict.PassThrough -> PmiReadResponse(parseJson(verdict.stdout))
                is WorkerVerdict.Failure ->
                    PmiReadResponse(
                        buildJsonObject {
                            put("status", "error")
                            put("command", "pmi")
                            put("errorKind", verdict.kind.jsonKind)
                            put("message", verdict.message)
                        },
                    )
            }
        }

    private fun parseJson(stdout: ByteArray): JsonObject? =
        try {
            Json.parseToJsonElement(String(stdout, ImportWorkerLaunch.stdoutCharset())) as? JsonObject
        } catch (_: Exception) {
            null
        }

    companion object {
        /** What the child may print: one JSON line of at most 500 items; 1 MiB is generous. */
        const val MAX_STDOUT_BYTES: Int = 1024 * 1024
    }
}
