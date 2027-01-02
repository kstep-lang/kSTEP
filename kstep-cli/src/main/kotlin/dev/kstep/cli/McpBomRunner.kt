package dev.kstep.cli

import dev.kstep.core.io.PrivateFiles
import dev.kstep.mcp.BomFailureKind
import dev.kstep.mcp.BomRunRequest
import dev.kstep.mcp.BomRunResponse
import dev.kstep.mcp.BomRunner
import dev.kstep.script.KStepBomCodes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Path

private const val BOM_FILE = "bom.json"
private const val STATUS_COMMAND = "bill_of_materials"
private const val SUCCESS_EXIT = 0
private const val ERROR_EXIT = 1

/** The codes `kstep bom` reports for a structure it cannot list. */
private val BOM_CODES =
    setOf(
        KStepBomCodes.NO_ASSEMBLY,
        KStepBomCodes.CYCLE,
        KStepBomCodes.UNUSABLE_USAGE,
        KStepBomCodes.DUPLICATE_NUMBER,
        KStepBomCodes.LIMIT,
    )

/**
 * Runs the MCP tool `bill_of_materials` (ADR-0212) in a supervised child JVM ([McpBomWorker]), which writes the list
 * into a private folder of this run. A list is only accepted when the exit code, the status line and the file agree
 * ([judgeBomWorker]); the child's stderr is dropped and never reaches the MCP client.
 */
class McpBomRunner(
    private val timeoutMillis: Long = DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
    private val supervisorFactory: (Long, Int) -> ImportWorkerSupervisor =
        { timeout, stdout -> ImportWorkerSupervisor(timeout, maxStdoutBytes = stdout) },
) : BomRunner {
    override suspend fun list(request: BomRunRequest): BomRunResponse =
        withContext(Dispatchers.IO) {
            // Not inside the supervisor's temp folder: that one is removed before the outcome is returned.
            val folder =
                try {
                    PrivateFiles.createTempDirectory("kstep-mcp-bom").toRealPath()
                } catch (_: IOException) {
                    return@withContext failed(
                        BomFailureKind.WORKER_FAILED,
                        "the private folder of the run could not be created",
                    )
                }
            try {
                val bomFile = folder.resolve(BOM_FILE)
                val outcome =
                    supervisorFactory(timeoutMillis, McpScriptRunner.MAX_STDOUT_BYTES).runWith { workerTmp ->
                        ImportWorkerLaunch.command(
                            listOf(request.scriptPath.toString(), "--out", bomFile.toString()),
                            timeoutMillis,
                            mainClass = McpBomWorker.MAIN_CLASS,
                            tmpDir = workerTmp,
                            extraJvmOptions = listOf("-Djava.awt.headless=true"),
                        )
                    }
                judgeBomWorker(outcome, bomFile)
            } finally {
                deleteTreeQuietly(folder)
            }
        }
}

/**
 * Judges the end of [McpBomWorker]. Fail closed: a list needs the exit code 0, the status line `success` and a readable
 * JSON object in the private file.
 */
internal fun judgeBomWorker(
    outcome: WorkerOutcome,
    bomFile: Path,
): BomRunResponse =
    when (outcome) {
        is WorkerOutcome.TimedOut ->
            failed(BomFailureKind.TIMEOUT, "the script ran longer than the limit and was stopped")
        is WorkerOutcome.OutputOverflow ->
            failed(BomFailureKind.LIMIT_EXCEEDED, "the script printed more than the limit and was stopped")
        is WorkerOutcome.StartFailed ->
            failed(BomFailureKind.WORKER_FAILED, "the parts list worker could not be started")
        is WorkerOutcome.IncompleteOutput ->
            failed(BomFailureKind.WORKER_FAILED, "the parts list worker did not end cleanly")
        is WorkerOutcome.Exited -> judgeExitedBom(outcome, bomFile)
    }

private fun judgeExitedBom(
    outcome: WorkerOutcome.Exited,
    bomFile: Path,
): BomRunResponse {
    val line = lastJsonLine(outcome.stdout)
    if (line == null || line.text("command") != STATUS_COMMAND) {
        return failed(
            BomFailureKind.WORKER_FAILED,
            "the parts list worker ended without a result (exit code ${outcome.exitCode})",
        )
    }
    val status = line.text("status")
    return when {
        status == "error" && outcome.exitCode == ERROR_EXIT -> bomWorkerError(line)
        status == "success" && outcome.exitCode == SUCCESS_EXIT ->
            readWorkerBom(bomFile)?.let { BomRunResponse.Listed(it) }
                ?: failed(BomFailureKind.INVALID_RESULT, "the parts list worker left no readable list")
        else -> failed(BomFailureKind.INVALID_RESULT, "the parts list worker returned a contradictory result")
    }
}

private fun bomWorkerError(line: JsonObject): BomRunResponse {
    val code = line.text("code")
    val kind =
        when (code) {
            in BOM_CODES -> BomFailureKind.BOM_ERROR
            KStepBomCodes.OUTPUT -> BomFailureKind.WORKER_FAILED
            else -> BomFailureKind.SCRIPT_FAILED
        }
    val details =
        (line["details"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            .orEmpty()
    return BomRunResponse.Failed(kind, line.text("message") ?: "the script failed", code, details)
}

/** The file of the worker as a JSON object, or `null`. Hostile: the depth of its nesting is not limited by its size. */
private fun readWorkerBom(file: Path): JsonObject? {
    val bytes = readBoundedRegularFile(file, MAX_BOM_BYTES) as? BoundedRead.Ok ?: return null
    return try {
        Json.parseToJsonElement(bytes.bytes.toString(Charsets.UTF_8)) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: StackOverflowError) {
        null
    }
}

private fun failed(
    kind: BomFailureKind,
    message: String,
): BomRunResponse = BomRunResponse.Failed(kind, message)
