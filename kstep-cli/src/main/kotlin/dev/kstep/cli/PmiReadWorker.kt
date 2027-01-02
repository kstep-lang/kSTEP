package dev.kstep.cli

import dev.kstep.shape.importer.StepImportOptions
import dev.kstep.shape.importer.StepPmiReadResult
import dev.kstep.shape.importer.StepPmiReader
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import kotlin.system.exitProcess

/**
 * Entry point of the PMI worker subprocess of the MCP tool `read_pmi` (ADR-0164 wave 6h). Not a user command: only
 * [McpPmiReader] starts this class, as a separate JVM with its own main class, supervised like the `kstep import` worker
 * ([ImportWorkerSupervisor]: heap bound, wall-clock kill, orphan bound, private temp directory). The input file can
 * be hostile, so it is never read inside the MCP server process.
 *
 * The one argument is the STEP file; the worker prints exactly one JSON line (`command` is `pmi`) and exits with 0 or 1.
 * No OCCT is needed: the PMI is read by [StepPmiReader].
 */
object PmiReadWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.PmiReadWorker"

    /** Exit code of a worker started with arguments that are not one file path (never happens via the MCP server). */
    const val USAGE_EXIT_CODE: Int = 2

    /** The item cap of the MCP tool: the answer has to fit into a model's context. */
    const val MCP_MAX_PMI_ITEMS: Int = 500

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val path = parse(args.toList())
        if (path == null) {
            errLine("kstep pmi worker: invalid arguments")
            exitProcess(USAGE_EXIT_CODE)
        }
        startOrphanBound()
        val options = StepImportOptions(timeout = Duration.ofMillis(ImportWatchdog.resolveTimeoutMillis()))
        when (val result = StepPmiReader.read(path, options, MCP_MAX_PMI_ITEMS)) {
            is StepPmiReadResult.Success ->
                outLine(
                    buildJsonObject {
                        put("status", "success")
                        put("command", "pmi")
                        put("pmi", jsonPmi(result.pmi))
                    },
                )
            is StepPmiReadResult.Failure -> {
                outLine(importErrorReport(true, result.kind, result.message, command = "pmi"))
                exitProcess(1)
            }
        }
    }

    /** The file path, or `null` unless the arguments are exactly one non-empty path that is no option and has no control character. */
    internal fun parse(args: List<String>): String? {
        if (args.size != 1) return null
        val path = args[0]
        if (path.isEmpty() || path.startsWith("-") || path.any { it.isISOControl() }) return null
        return path
    }
}
