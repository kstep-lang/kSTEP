package dev.kstep.cli

import dev.kstep.mcp.MeasureReader
import dev.kstep.mcp.MeasureRequest
import dev.kstep.mcp.MeasureResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Measures the STEP file for the MCP tool `measure` (ADR-0188): [MeasureWorker] in a supervised child JVM, with the same
 * bounds as `kstep import` (heap 2g, `ExitOnOutOfMemoryError`, wall-clock kill, orphan bound, own temp directory). An
 * abnormal end is judged by [judgeWorkerOutcome] with the command `measure`: a timeout, an out-of-memory end or an
 * output overflow gives `limit_exceeded`, a crash `read_failed`. The child's stderr is dropped here and never reaches the
 * MCP client.
 */
class McpMeasureReader(
    private val timeoutMillis: Long = ImportWatchdog.resolveTimeoutMillis(),
    private val maxStdoutBytes: Int = MAX_STDOUT_BYTES,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
    private val workerCommand: (path: String, workerTmp: java.nio.file.Path, timeoutMillis: Long) -> List<String> =
        { path, workerTmp, timeout ->
            ImportWorkerLaunch.command(
                listOf(path),
                timeout,
                mainClass = MeasureWorker.MAIN_CLASS,
                tmpDir = workerTmp,
                extraJvmOptions = listOf("-Djava.awt.headless=true"),
            )
        },
) : MeasureReader {
    override suspend fun measure(request: MeasureRequest): MeasureResponse =
        withContext(Dispatchers.IO) {
            val outcome =
                try {
                    supervisorFactory(timeoutMillis, maxStdoutBytes).runWith { workerTmp ->
                        workerCommand(request.stepPath.toString(), workerTmp, timeoutMillis)
                    }
                } catch (e: IllegalStateException) {
                    WorkerOutcome.StartFailed(e.message.orEmpty())
                }
            when (val verdict = judgeWorkerOutcome(true, timeoutMillis, outcome, "measure")) {
                is WorkerVerdict.PassThrough -> MeasureResponse(parseJson(verdict.stdout))
                is WorkerVerdict.Failure ->
                    MeasureResponse(
                        buildJsonObject {
                            put("status", "error")
                            put("command", "measure")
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

    companion object {
        /** What the child may print: one JSON line of at most 100 parts; 1 MiB is generous. */
        const val MAX_STDOUT_BYTES: Int = 1024 * 1024
    }
}
