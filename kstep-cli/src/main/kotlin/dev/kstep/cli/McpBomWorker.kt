package dev.kstep.cli

import dev.kstep.script.BillOfMaterials
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.PrintStream
import java.nio.file.Path
import kotlin.system.exitProcess

private const val MAX_MESSAGE_CHARS = 2_000
private const val MAX_DETAIL_CHARS = 500
private const val MAX_WORKER_DETAILS = 5

/**
 * Entry point of the subprocess behind the MCP tool `bill_of_materials` (ADR-0212). Not a user command: only
 * [McpBomRunner] starts it. It runs the same [runBom] as `kstep bom --format json`, with the list written to a private
 * file, and prints one short status line instead of the text output (the list itself travels in the file).
 */
object McpBomWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.McpBomWorker"

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val command = parse(args.toList())
        if (command == null) {
            errLine("kstep mcp bom worker: invalid arguments")
            exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        }
        ImportWatchdog(DesktopExportWorker.ORPHAN_ARM_MILLIS) {
            Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE)
        }.start()
        // Taken before the script runs: a script may replace System.out.
        val out = System.out
        exitProcess(runBomGuarded(command, WorkerBomOutput(out)))
    }

    /** Exactly `<script> --out <file.json>`; `null` for everything else. Values files cannot be named. */
    internal fun parse(args: List<String>): CliCommand.Bom? {
        if (args.size != ARG_COUNT) return null
        val (script, outFlag, list) = args
        if (script.startsWith("-") || script.isBlank()) return null
        if (outFlag != "--out") return null
        if (list.startsWith("-") || !list.endsWith(".json")) return null
        return CliCommand.Bom(scriptPath = script, format = BomFormat.JSON, outPath = list, totals = false)
    }

    private const val ARG_COUNT = 3
}

/**
 * One ASCII-escaped JSON line on [out], with a leading line break so that what a script printed before cannot join it.
 */
internal class WorkerBomOutput(
    private val out: PrintStream,
) : BomOutput {
    override fun failed(failure: BomFailure) = writeError(failure.code, failure.problem, failure.details)

    override fun aborted(outRequested: Boolean) =
        writeError(null, "the process was ended before the parts list was finished", emptyList())

    override fun written(
        bom: BillOfMaterials,
        file: Path?,
    ) = write(
        buildJsonObject {
            put("command", "bill_of_materials")
            put("status", "success")
        },
    )

    private fun writeError(
        code: String?,
        message: String,
        details: List<String>,
    ) = write(
        buildJsonObject {
            put("command", "bill_of_materials")
            put("status", "error")
            put("code", code)
            put("message", message.take(MAX_MESSAGE_CHARS))
            put("details", JsonArray(details.take(MAX_WORKER_DETAILS).map { JsonPrimitive(it.take(MAX_DETAIL_CHARS)) }))
        },
    )

    private fun write(line: JsonObject) {
        out.print("\n" + asciiJson(line.toString()) + "\n")
        out.flush()
    }
}
