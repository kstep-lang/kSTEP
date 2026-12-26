package dev.kstep.mcp.tools

import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.VerifyFailureKind
import dev.kstep.mcp.VerifyRunRequest
import dev.kstep.mcp.VerifyRunResponse
import dev.kstep.mcp.VerifyRunner
import dev.kstep.mcp.mcpToolCall
import dev.kstep.mcp.verifyFailedError
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.rules.report.VerifyReportFormatException
import dev.kstep.rules.report.WaiverState
import dev.kstep.rules.report.parseReportDay
import dev.kstep.rules.report.stateOn
import dev.kstep.rules.report.statementCounts
import dev.kstep.rules.report.statementLines
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Path
import java.time.Clock
import java.time.LocalDate

private val logger = KotlinLogging.logger {}

private const val TOOL_NAME = "verify"
private const val MAX_LISTED_RESULTS = 20
private const val MAX_RESULT_LINE_CHARS = 300

/**
 * Registers `verify` (ADR-0199). Only called when the server was started with `--allow-scripts`. The working folder is
 * fixed here once; the clock gives the default day of each call, not of the server start.
 */
fun registerVerifyTool(
    server: Server,
    runner: VerifyRunner,
    workDir: Path = Path.of("").toRealPath(),
    clock: Clock = Clock.systemDefaultZone(),
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = TOOL_NAME,
        description =
            "Executes the script as local code with your user rights. " +
                "Judges the requirement(...) and expectShape checks of a *.kstep.kts script from the working folder, " +
                "like `kstep verify`, in a separate, time-limited process, and returns " +
                "verdict, passed, counts and the " +
                "verify-report/1 report. violated and incomplete are results, not errors: always check passed. " +
                "passed can rest on waivers or attestations written in the script: read statements. " +
                "passed never means that a rule of a standards { } package was checked: none is evaluated yet. " +
                "Values read with standard(...) are listed, not checked. " +
                "Values files of rule skeletons are never loaded over MCP: what needs such a value is not_checked. " +
                "Writes no file. Use only scripts you trust.",
        inputSchema =
            ToolSchema(
                properties =
                    buildJsonObject {
                        putJsonObject("path") {
                            put("type", "string")
                            put("description", "Script file (*.kstep.kts), relative to the server's working folder.")
                        }
                        putJsonObject("as_of") {
                            put("type", "string")
                            put("description", "Day YYYY-MM-DD the rules are judged on; default today.")
                        }
                    },
                required = listOf("path"),
            ),
    ) { request ->
        mcpToolCall(TOOL_NAME) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val unknown = args.keys - setOf("path", "as_of")
            if (unknown.isNotEmpty()) throw ToolInputException("unknown argument: ${plainText(unknown.first(), 40)}")
            val script =
                resolveScript(
                    root,
                    strictString(args["path"], "path") ?: throw ToolInputException("path is required"),
                )
            val asOf =
                if ("as_of" in args) {
                    strictString(args["as_of"], "as_of")?.let { parseReportDay(it) }
                        ?: throw ToolInputException("as_of must be a day YYYY-MM-DD")
                } else {
                    LocalDate.now(clock)
                }
            logger.info { "verify started" }
            val roots = HostPaths.roots(root, script)
            when (val response = runner.verify(VerifyRunRequest(script, asOf))) {
                is VerifyRunResponse.Failed ->
                    verifyFailedError(response.kind.id, response.message, response.code, response.details, roots)
                is VerifyRunResponse.Judged -> judged(response.report, script, asOf, roots)
            }
        }
    }
}

private fun judged(
    report: VerifyReport,
    script: Path,
    asOf: LocalDate,
    roots: List<Path>,
): CallToolResult {
    val scripts = report.inputs.filter { it.role == "script" }
    if (report.asOf != asOf || scripts.singleOrNull()?.path != script.fileName.toString()) {
        return verifyFailedError(
            VerifyFailureKind.INVALID_RESULT.id,
            "the report does not belong to this call",
        )
    }
    val encoded =
        try {
            VerifyReportFormat.encode(report)
        } catch (e: VerifyReportFormatException) {
            return verifyFailedError(VerifyFailureKind.REPORT_ERROR.id, "the report cannot be written: ${e.message}")
        }
    // Parsed from the encoder's text, so the report is the one `kstep verify --out` writes, number texts included.
    val json = Json.parseToJsonElement(encoded)
    if (HostPaths.containsRoot(json, roots)) {
        return verifyFailedError(
            VerifyFailureKind.REPORT_ERROR.id,
            "the report holds a local path of this computer (for example in a reason text) and is not returned; " +
                "remove the path from the script, or write the report with 'kstep verify --out'",
        )
    }
    return verifyResult(report, json, encoded.toByteArray(Charsets.UTF_8).size)
}

/** The answer; the report is either whole or left out, never cut under its schema name. */
private fun verifyResult(
    report: VerifyReport,
    json: JsonElement,
    reportBytes: Int,
): CallToolResult {
    val passed = report.verdict == Verdict.PASSED || report.verdict == Verdict.PASSED_WITH_WAIVERS
    val counts = report.results.groupingBy { it.status }.eachCount()

    fun structured(withReport: Boolean): JsonObject =
        buildJsonObject {
            put("verdict", report.verdict.id)
            put("passed", passed)
            put("asOf", report.asOf.toString())
            putJsonObject("counts") {
                for (status in listOf(
                    RuleStatus.SATISFIED,
                    RuleStatus.VIOLATED,
                    RuleStatus.NOT_CHECKED,
                    RuleStatus.NOT_APPLICABLE,
                )) {
                    put(status.id, counts[status] ?: 0)
                }
            }
            val statements = report.statementCounts()
            putJsonObject("statements") {
                put("waived", statements.waived)
                put("waiversNotEffective", statements.waiversNotEffective)
                put("attested", statements.attested)
            }
            if (withReport) {
                put("report", json)
            } else {
                put("reportOmitted", true)
                put("reportBytes", reportBytes)
            }
        }

    val text = verifyToolText(report, passed, counts)
    val full = structured(true)
    val tooBig =
        full.toString().toByteArray(Charsets.UTF_8).size +
            JsonPrimitive(text).toString().toByteArray(Charsets.UTF_8).size > MAX_RESPONSE_BYTES
    return if (tooBig) {
        val note = "\nThe report is too large for this answer and is left out; write it with 'kstep verify --out'."
        CallToolResult(content = listOf(TextContent(text = text + note)), structuredContent = structured(false))
    } else {
        CallToolResult(content = listOf(TextContent(text = text)), structuredContent = full)
    }
}

private fun verifyToolText(
    report: VerifyReport,
    passed: Boolean,
    counts: Map<RuleStatus, Int>,
): String {
    val lines = ArrayList<String>()
    lines += "Verdict: ${report.verdict.id}" + (if (passed) "" else " - NOT passed")
    lines +=
        "Results: ${counts[RuleStatus.SATISFIED] ?: 0} satisfied, ${counts[RuleStatus.VIOLATED] ?: 0} violated, " +
        "${counts[RuleStatus.NOT_CHECKED] ?: 0} not checked, ${counts[RuleStatus.NOT_APPLICABLE] ?: 0} not applicable"
    val statements = report.statementCounts()
    if (!statements.isEmpty) lines += statements.text()
    val listed = listedResults(report)
    for (result in listed.take(MAX_LISTED_RESULTS)) {
        lines += resultLine(result)
        // A line of its own, so that a long reason cannot cut the statement off.
        for (statement in result.statementLines(report.asOf)) {
            lines += "  " + cutWhole(oneLine(statement), MAX_RESULT_LINE_CHARS)
        }
    }
    if (listed.size > MAX_LISTED_RESULTS) lines += "... and ${listed.size - MAX_LISTED_RESULTS} more"
    if (report.results.isEmpty()) lines += "no requirement and no check was declared"
    lines += oneLine(report.notice)
    return lines.joinToString("\n")
}

/** What the text names: open results first, then what rests on a statement or had no use for one. */
private fun listedResults(report: VerifyReport): List<RuleResult> {
    val (waived, open) =
        report.results
            .filter { it.status == RuleStatus.VIOLATED }
            .partition { it.waiver?.stateOn(report.asOf) == WaiverState.EFFECTIVE }
    return open +
        report.results.filter { it.status == RuleStatus.NOT_CHECKED } +
        waived +
        report.results.filter { it.status == RuleStatus.SATISFIED && it.attestation != null } +
        report.results.filter { it.status == RuleStatus.NOT_APPLICABLE && it.rule.startsWith("kstep#") }
}

private fun resultLine(result: RuleResult): String {
    val reason = result.reason?.let { ": $it" }.orEmpty()
    val line = "- ${result.status.id} ${result.rule} [${result.subject.kind} ${result.subject.id}]$reason"
    return cutWhole(oneLine(line), MAX_RESULT_LINE_CHARS)
}

internal fun oneLine(text: String): String =
    text
        .map {
            when {
                it == '\n' || it == '\t' -> ' '
                Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() -> '?'
                else -> it
            }
        }.joinToString("")

/** The first [max] characters, without splitting a surrogate pair. */
internal fun cutWhole(
    text: String,
    max: Int,
): String =
    when {
        text.length <= max -> text
        Character.isHighSurrogate(text[max - 1]) -> text.substring(0, max - 1)
        else -> text.substring(0, max)
    }
