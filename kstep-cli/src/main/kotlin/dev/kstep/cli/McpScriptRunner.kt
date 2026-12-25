package dev.kstep.cli

import dev.kstep.mcp.ScriptRunRequest
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Runs the scripts of the MCP tool `run_script` (ADR-0133): the same export worker the desktop uses
 * ([DesktopExportWorker], i.e. `--format step|dxf|svg --output json`) in a supervised child JVM. The supervisor
 * kills the whole process tree at [timeoutMillis] and bounds what the child may print; the child's stderr is dropped
 * here and never reaches the MCP client.
 */
class McpScriptRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val maxStdoutBytes: Int = MAX_STDOUT_BYTES,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) : ScriptRunner {
    override suspend fun run(request: ScriptRunRequest): ScriptRunResponse =
        withContext(Dispatchers.IO) {
            val outcome =
                supervisorFactory(timeoutMillis, maxStdoutBytes).runWith { workerTmp ->
                    ImportWorkerLaunch.command(
                        buildList {
                            add(request.scriptPath.toString())
                            addAll(
                                listOf("--format", request.format, "--out", request.out.toString(), "--output", "json"),
                            )
                            // ADR-0188: STEP output always reports the measured shapes; fixed order before --validate.
                            if (request.format == "step") add("--measure")
                            if (request.validateModel) add("--validate")
                        },
                        timeoutMillis,
                        mainClass = DesktopExportWorker.MAIN_CLASS,
                        tmpDir = workerTmp,
                        extraJvmOptions = listOf("-Djava.awt.headless=true"),
                    )
                }
            when (outcome) {
                is WorkerOutcome.Exited ->
                    ScriptRunResponse(lastJsonLine(outcome.stdout), exitCode = outcome.exitCode)
                is WorkerOutcome.TimedOut -> ScriptRunResponse(null, timedOut = true)
                is WorkerOutcome.IncompleteOutput -> ScriptRunResponse(null, exitCode = outcome.exitCode)
                is WorkerOutcome.OutputOverflow, is WorkerOutcome.StartFailed -> ScriptRunResponse(null)
            }
        }

    private fun lastJsonLine(stdout: ByteArray): JsonObject? {
        val line =
            String(stdout, ImportWorkerLaunch.stdoutCharset())
                .lineSequence()
                .filter { it.isNotBlank() }
                .lastOrNull() ?: return null
        return try {
            Json.parseToJsonElement(line) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /** What the child may print: one JSON line, so 1 MiB is generous. */
        const val MAX_STDOUT_BYTES: Int = 1024 * 1024
    }
}
