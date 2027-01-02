package dev.kstep.cli

import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.parseReportDay
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.PrintStream
import kotlin.system.exitProcess

private const val MAX_MESSAGE_CHARS = 2_000
private const val MAX_DETAIL_CHARS = 500
private const val MAX_WORKER_DETAILS = 5

/**
 * Entry point of the subprocess behind the MCP tool `verify` (ADR-0199). Not a user command: only [McpVerifyRunner]
 * starts it. It runs the same [runVerify] as `kstep verify`, with the report written to a private file, and prints one
 * short status line instead of the text output (the report itself travels in the file).
 */
object McpVerifyWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.McpVerifyWorker"

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val command = parse(args.toList())
        if (command == null) {
            errLine("kstep mcp verify worker: invalid arguments")
            exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        }
        ImportWatchdog(DesktopExportWorker.ORPHAN_ARM_MILLIS) {
            Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE)
        }.start()
        // Taken before the script runs: a script may replace System.out.
        val out = System.out
        exitProcess(runVerifyGuarded(command, WorkerVerifyOutput(out)))
    }

    /** Exactly `<script> --as-of <day> --out <report.json>`; `null` for everything else. */
    internal fun parse(args: List<String>): CliCommand.Verify? {
        if (args.size != ARG_COUNT) return null
        val (script, asOfFlag, day, outFlag, report) = args
        if (script.startsWith("-") || script.isBlank()) return null
        if (asOfFlag != "--as-of" || outFlag != "--out") return null
        val asOf = parseReportDay(day) ?: return null
        if (report.startsWith("-") || !report.endsWith(".json")) return null
        return CliCommand.Verify(scriptPath = script, asOf = asOf, reportPath = report)
    }

    private const val ARG_COUNT = 5
}

/**
 * One ASCII-escaped JSON line on [out], with a leading line break so that what a script printed before cannot join it.
 * The console encoding of a pipe differs per platform; ASCII is the same in all of them.
 */
internal class WorkerVerifyOutput(
    private val out: PrintStream,
) : VerifyOutput {
    override fun endedEarly(message: String) = Unit

    override fun failed(
        failure: VerifyFailure,
        reportRequested: Boolean,
    ) = writeError(failure.code, failure.message.orEmpty(), failure.details)

    override fun aborted(reportRequested: Boolean) =
        writeError(null, "the process was ended before the verification finished", emptyList())

    override fun judged(
        report: VerifyReport,
        reportPath: String?,
    ) = write(
        buildJsonObject {
            put("command", "verify")
            put("status", "success")
            put("verdict", report.verdict.id)
        },
    )

    private fun writeError(
        code: String?,
        message: String,
        details: List<String>,
    ) = write(
        buildJsonObject {
            put("command", "verify")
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
