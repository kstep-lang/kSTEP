package dev.kstep.cli

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.rules.pack.RulePackageLoader
import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.ReportInput
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.rules.report.VerifyReportFormatException
import dev.kstep.rules.report.parseReportDay
import dev.kstep.rules.report.statementCounts
import dev.kstep.rules.report.statementLines
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.KStepStandardsCodes
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.StandardsException
import dev.kstep.script.UsedRulePackage
import dev.kstep.script.input.InputPathRules
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

// `kstep verify <script.kstep.kts>` (ADR-0198, experimental): evaluates the requirement(...) and expectShape checks of
// a script and reports them as verify-report/1. Every failure path ends with exit 1, never with a verdict code.

/** Error codes of `kstep verify`. */
internal object VerifyCodes {
    /** The script or an input file cannot be read or used. */
    const val INPUT = "KSTEP-R-001"

    /** The report cannot be built. */
    const val REPORT = "KSTEP-R-002"

    /** The report file was not written. */
    const val OUTPUT = "KSTEP-R-003"
}

/** Exit codes of `kstep verify`; 2 is the usage error of every command. */
internal object VerifyExit {
    const val PASSED = 0
    const val ERROR = 1
    const val VIOLATED = 3
    const val INCOMPLETE = 4
}

private const val MAX_SCRIPT_BYTES = 8 * 1024 * 1024
private const val DIGEST_BUFFER = 64 * 1024
private const val STATUS_WIDTH = 13
private const val SCRIPT_ROLE = "script"
private const val INPUT_ROLE = "input"
private const val NO_REPORT_NOTE = "no report was written; an existing report file was left unchanged"
private const val MAX_DETAILS = 5
private const val ENDED_AT_VALUE_NOTE =
    "kstep verify: the script ended at this point; what follows in it was not declared and not checked"

internal fun exitCodeOf(verdict: Verdict): Int =
    when (verdict) {
        Verdict.PASSED, Verdict.PASSED_WITH_WAIVERS -> VerifyExit.PASSED
        Verdict.VIOLATED -> VerifyExit.VIOLATED
        Verdict.INCOMPLETE -> VerifyExit.INCOMPLETE
    }

// `verify <script> [--as-of YYYY-MM-DD] [--out <report.json>]`; any malformed combination -> UsageError.
internal fun resolveVerifyCommand(
    rest: List<String>,
    clock: Clock,
): CliCommand {
    var scriptPath: String? = null
    var asOf: LocalDate? = null
    var reportPath: String? = null
    val standardValuePaths = ArrayList<String>()
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            STANDARD_VALUES -> {
                standardValuePaths += rest.getOrNull(i + 1) ?: return missingValue("verify", STANDARD_VALUES)
                i += 2
            }
            "--as-of" -> {
                if (asOf != null) return givenTwice("verify", "--as-of")
                val text = rest.getOrNull(i + 1) ?: return missingValue("verify", "--as-of")
                asOf = parseReportDay(text) ?: return invalidValue("verify", "--as-of", text)
                i += 2
            }
            "--out" -> {
                if (reportPath != null) return givenTwice("verify", "--out")
                val text = rest.getOrNull(i + 1) ?: return missingValue("verify", "--out")
                if (!text.endsWith(".json", ignoreCase = true)) return invalidValue("verify", "--out", text)
                reportPath = text
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("-")) return unknownOption("verify", arg)
                if (scriptPath != null) return unexpectedArgument("verify", arg)
                scriptPath = arg
                i += 1
            }
        }
    }
    return CliCommand.Verify(
        scriptPath = scriptPath ?: return missingArg("verify", "<script.kstep.kts>"),
        asOf = asOf ?: LocalDate.now(clock),
        reportPath = reportPath,
        standardValuePaths = standardValuePaths,
    )
}

/** A failure that ends `verify` with exit 1; [message] is the whole stderr text. */
internal class VerifyFailure(
    val code: String?,
    message: String,
    val details: List<String> = emptyList(),
) : RuntimeException(message)

/**
 * Where a run of `verify` reports to. The run itself is the same for every output, so the report, the verdict and the
 * refusals come from one place (the CLI and the MCP worker, ADR-0199).
 */
internal interface VerifyOutput {
    /**
     * A failed `expectShape` or a value that was not delivered (ADR-0206) ended the script; the results collected
     * until then are still judged.
     */
    fun endedEarly(message: String)

    /** The run ended without a verdict. */
    fun failed(
        failure: VerifyFailure,
        reportRequested: Boolean,
    )

    /** The process is being ended before the run finished (shutdown hook). */
    fun aborted(reportRequested: Boolean)

    /** The run ended with a report. */
    fun judged(
        report: VerifyReport,
        reportPath: String?,
    )
}

/** The text output of `kstep verify`. */
internal object CliVerifyOutput : VerifyOutput {
    override fun endedEarly(message: String) = errLine(printableReport(message))

    override fun failed(
        failure: VerifyFailure,
        reportRequested: Boolean,
    ) {
        errLine(printableReport(failure.message.orEmpty()))
        if (reportRequested) errLine("kstep verify: $NO_REPORT_NOTE")
    }

    override fun aborted(reportRequested: Boolean) {
        errLine("kstep verify: the process was ended before the verification finished")
        if (reportRequested) errLine("kstep verify: $NO_REPORT_NOTE")
    }

    override fun judged(
        report: VerifyReport,
        reportPath: String?,
    ) {
        outLine(verifyText(report))
        reportPath?.let { outLine("Report written: ${printableReport(it, keepBreaks = false)}") }
    }
}

/**
 * [runVerify], guarded against a script that ends the process itself: without the shutdown hook an `exitProcess(0)` in
 * a script would report success without any check. `Runtime.halt` in a script stays unguarded (ADR-0198).
 */
internal fun runVerifyGuarded(
    command: CliCommand.Verify,
    output: VerifyOutput = CliVerifyOutput,
): Int {
    val finished = AtomicBoolean(false)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            if (!finished.get()) {
                output.aborted(command.reportPath != null)
                System.out.flush()
                System.err.flush()
                Runtime.getRuntime().halt(VerifyExit.ERROR)
            }
        },
    )
    try {
        return runVerify(command, output)
    } finally {
        System.out.flush()
        System.err.flush()
        finished.set(true)
    }
}

private fun fail(
    code: String,
    problem: String,
): Nothing = throw VerifyFailure(code, "kstep verify: $code: $problem")

internal fun runVerify(
    command: CliCommand.Verify,
    output: VerifyOutput = CliVerifyOutput,
): Int =
    try {
        verify(command, output)
    } catch (e: VerifyFailure) {
        output.failed(e, command.reportPath != null)
        VerifyExit.ERROR
    }

private class ScriptSource(
    val file: File,
    val name: String,
    val code: String,
    val sha256: String,
)

private fun verify(
    command: CliCommand.Verify,
    output: VerifyOutput,
): Int {
    val script = readScript(command.scriptPath)
    val scriptPath = script.file.toPath()
    val reportTarget = command.reportPath?.let { reportTargetOf(it) }
    // Before anything runs: a target that must not be overwritten is refused at once.
    reportTarget?.let { checkReportTarget(it, listOf(scriptPath)) }
    // ADR-0205: read once, before the script runs.
    val standardValues =
        try {
            loadStandardValues(command.standardValuePaths)
        } catch (e: StandardsException) {
            fail(e.code, e.message.orEmpty())
        }
    projectWarnings(standardValues, command.scriptPath).forEach { errLine("kstep verify: $it") }
    // A report must not replace a values file either.
    val valuePaths = command.standardValuePaths.map { Path.of(it) }
    reportTarget?.let { checkReportTarget(it, valuePaths) }

    val folder = scriptPath.toAbsolutePath().normalize().parent
    val recorded =
        KStepScriptHost.evalRecording(
            script.code,
            script.name,
            folder.toFile(),
            asOf = command.asOf,
            standardValues = standardValues,
        )
    val outcome = recorded.outcome
    var endedEarly = false
    val results: List<RuleResult> =
        when {
            outcome is KStepScriptOutcome.Success -> {
                val model = outcome.model
                model.shapes.forEach { assignment -> runCatching { assignment.shape.close() } }
                model.ruleResults
            }
            outcome is KStepScriptOutcome.RuntimeError &&
                outcome.code == KStepScriptOutcomeCodes.EXPECTATION_FAILED &&
                outcome.ruleResults != null -> {
                endedEarly = true
                output.endedEarly(outcome.message)
                outcome.ruleResults!!
            }
            outcome is KStepScriptOutcome.RuntimeError &&
                outcome.code == KStepStandardsCodes.NOT_VERIFIED &&
                outcome.ruleResults != null -> {
                endedEarly = true
                output.endedEarly("${outcome.message}\n$ENDED_AT_VALUE_NOTE")
                outcome.ruleResults!!
            }
            else -> throw scriptFailure(outcome)
        }

    // Results are collected per stepFile call and only the returned model is read: the rest would be lost silently.
    if (recorded.stepFileCalls > 1) {
        fail(
            VerifyCodes.REPORT,
            "the script calls stepFile ${recorded.stepFileCalls} times; verify judges only scripts with one call",
        )
    }

    val dependencies = dependencyInputs(folder, recorded.dependencies, standardValues)
    requireUnchangedEvidence(results, recorded.rulePackages, dependencies.map { it.first })
    val report =
        try {
            VerifyReport.of(
                tool = ToolInfo("kstep", cliVersion()),
                asOf = command.asOf,
                inputs = listOf(ReportInput(SCRIPT_ROLE, script.name, script.sha256)) + dependencies.map { it.first },
                // Only packages that apply were "used"; the others are still listed as inputs.
                packages = recorded.rulePackages.filter { it.applies }.map { it.ref },
                results = results,
            )
        } catch (e: IllegalArgumentException) {
            fail(VerifyCodes.REPORT, "the report cannot be built: ${e.message}")
        }
    if (endedEarly && exitCodeOf(report.verdict) == VerifyExit.PASSED) {
        fail(VerifyCodes.REPORT, "the reason why the script ended early is missing from the results")
    }
    if (reportTarget != null) {
        writeReport(report, reportTarget, listOf(scriptPath) + valuePaths + dependencies.map { it.second })
    }

    output.judged(report, command.reportPath)
    return exitCodeOf(report.verdict)
}

private fun scriptFailure(outcome: KStepScriptOutcome): VerifyFailure =
    when (outcome) {
        is KStepScriptOutcome.NoModelProduced ->
            VerifyFailure(KStepScriptOutcomeCodes.NO_MODEL_PRODUCED, "Script produced no model to verify")
        is KStepScriptOutcome.RuntimeError ->
            VerifyFailure(outcome.code, "Script verify failed (${outcome.exceptionClass}): ${outcome.message}")
        is KStepScriptOutcome.CompilationError ->
            VerifyFailure(
                KStepScriptOutcomeCodes.COMPILATION_ERROR,
                errorText(outcome),
                outcome.diagnostics
                    .filter { it.severity == "ERROR" }
                    .take(MAX_DETAILS)
                    .map { d -> (d.line?.let { "line $it: " } ?: "") + d.message },
            )
        else -> VerifyFailure(null, errorText(outcome))
    }

/** The script bytes, read once: the hash covers exactly what is evaluated. */
private fun readScript(path: String): ScriptSource {
    val file = File(path)
    if (!file.isFile) fail(VerifyCodes.INPUT, "'${shown(path)}' is not a readable script file")
    val name =
        reportInputPath(file.name)
            ?: fail(VerifyCodes.INPUT, "the script file name cannot be written into a report")
    val bytes =
        try {
            file.inputStream().use { it.readNBytes(MAX_SCRIPT_BYTES + 1) }
        } catch (e: IOException) {
            fail(VerifyCodes.INPUT, "the script cannot be read (${e::class.simpleName})")
        }
    if (bytes.size > MAX_SCRIPT_BYTES) fail(VerifyCodes.INPUT, "the script is larger than $MAX_SCRIPT_BYTES bytes")
    val decoder =
        Charsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
    val text =
        try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            fail(VerifyCodes.INPUT, "the script is not valid UTF-8")
        }
    val sha256 = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    return ScriptSource(file, name, text.removePrefix("\uFEFF"), sha256)
}

/** [fileName] if `verify-report/1` accepts it as an input path, else `null`. */
internal fun reportInputPath(fileName: String): String? =
    try {
        ReportInput(SCRIPT_ROLE, fileName, "0".repeat(64)).path
    } catch (_: IllegalArgumentException) {
        null
    }

/** One `input` entry and its file per dependency; an input that cannot be hashed ends the run (fail closed). */
private fun dependencyInputs(
    folder: Path,
    dependencies: List<String>,
    standardValues: StandardValueFiles,
): List<Pair<ReportInput, Path>> {
    if (dependencies.isEmpty()) return emptyList()
    return try {
        val baseReal = folder.toRealPath()
        dependencies.map { relative ->
            val resolved = InputPathRules.resolve(baseReal, relative) as? InputPathRules.Resolution.Ok
            val name = reportInputPath(relative)
            if (resolved == null ||
                name == null ||
                !Files.isRegularFile(resolved.absolute, LinkOption.NOFOLLOW_LINKS)
            ) {
                fail(VerifyCodes.INPUT, "input file '${shown(relative)}' is missing or cannot be recorded in a report")
            }
            // ADR-0205: no hash of a values file in a report; its few numbers could be guessed from it.
            if (isValuesFile(resolved.absolute, standardValues)) {
                fail(VerifyCodes.INPUT, "a values file must not be an input file of the script")
            }
            ReportInput(INPUT_ROLE, name, sha256Of(resolved.absolute)) to resolved.absolute
        }
    } catch (e: IOException) {
        fail(VerifyCodes.INPUT, "an input file cannot be read (${e::class.simpleName})")
    }
}

private const val VALUES_SUFFIX = ".kstep-values.json"

// ADR-0207: the filled CSV template holds the same numbers.
private const val VALUES_CSV_SUFFIX = ".kstep-values.csv"

private fun isValuesFile(
    file: Path,
    standardValues: StandardValueFiles,
): Boolean =
    file.fileName.toString().endsWith(VALUES_SUFFIX, ignoreCase = true) ||
        file.fileName.toString().endsWith(VALUES_CSV_SUFFIX, ignoreCase = true) ||
        standardValues.contains(file) ||
        RulePackageLoader.isValuesDocument(file)

// attest(...) and use(...) hashed their files while the script ran; the report must list the very same bytes.
private fun requireUnchangedEvidence(
    results: List<RuleResult>,
    packages: List<UsedRulePackage>,
    inputs: List<ReportInput>,
) {
    val hashes = inputs.associate { it.path to it.sha256 }
    for (used in packages) {
        if (hashes[used.file] != used.ref.sha256) {
            fail(VerifyCodes.INPUT, "a rule package changed during the run")
        }
    }
    for (evidence in results.mapNotNull { it.attestation?.evidence }) {
        if (hashes[evidence.path] != evidence.sha256) {
            fail(VerifyCodes.INPUT, "an evidence file changed during the run")
        }
    }
}

private fun sha256Of(file: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { stream ->
        val buffer = ByteArray(DIGEST_BUFFER)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return hex(digest.digest())
}

private fun hex(bytes: ByteArray): String =
    java.util.HexFormat
        .of()
        .formatHex(bytes)

// Normalised here, so that the check and AtomicFileWriter (which normalises lexically) see the same file:
// "link/../x" is otherwise checked behind the link and written next to it.
private fun reportTargetOf(path: String): Path =
    try {
        Path.of(path).toAbsolutePath().normalize()
    } catch (_: InvalidPathException) {
        fail(VerifyCodes.OUTPUT, "'${shown(path)}' is not a valid path")
    }

/** The report never replaces a link, a non-regular file or one of [protected] (the script and its inputs). */
private fun checkReportTarget(
    target: Path,
    protected: List<Path>,
) {
    if (Files.isSymbolicLink(target)) fail(VerifyCodes.OUTPUT, "the report path is a symbolic link")
    if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return
    if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
        fail(VerifyCodes.OUTPUT, "the report path is not a regular file")
    }
    val isInput =
        try {
            protected.any { Files.exists(it) && Files.isSameFile(target, it) }
        } catch (e: IOException) {
            fail(VerifyCodes.OUTPUT, "the report path cannot be checked (${e::class.simpleName})")
        }
    if (isInput) fail(VerifyCodes.OUTPUT, "the report would overwrite the script or one of its input files")
}

private fun writeReport(
    report: VerifyReport,
    target: Path,
    protected: List<Path>,
) {
    val text =
        try {
            VerifyReportFormat.encode(report)
        } catch (e: VerifyReportFormatException) {
            fail(VerifyCodes.REPORT, "the report cannot be written: ${e.message}")
        }
    // Again: the script ran in between.
    checkReportTarget(target, protected)
    try {
        AtomicFileWriter.writeString(target, text, createParentDirectories = false)
    } catch (e: IOException) {
        fail(VerifyCodes.OUTPUT, "the report file was not written (${e::class.simpleName})")
    }
}

/** No terminal control or format characters; with [keepBreaks] line breaks and tabs stay. */
private fun printableReport(
    text: String,
    keepBreaks: Boolean = true,
): String =
    buildString {
        for (c in text) {
            append(
                when {
                    c == '\n' || c == '\t' -> if (keepBreaks) c else ' '
                    Character.isISOControl(c) || Character.getType(c) == Character.FORMAT.toInt() -> '?'
                    else -> c
                },
            )
        }
    }

/** The text output of a report, without a trailing newline. */
internal fun verifyText(report: VerifyReport): String {
    val lines = ArrayList<String>()
    val script =
        report.inputs
            .firstOrNull { it.role == SCRIPT_ROLE }
            ?.path
            .orEmpty()
    lines += "kstep verify: $script (asOf ${report.asOf})"
    for (result in report.results) {
        val reason = result.reason?.let { ": ${printableReport(it, keepBreaks = false)}" }.orEmpty()
        val subject = "${result.subject.kind} ${result.subject.id}"
        // At least one space, also after the longest status id (not_applicable).
        val status = result.status.id.padEnd(STATUS_WIDTH - 1) + " "
        lines += "  $status${result.rule} [$subject]$reason"
        measurementText(result.measurement)?.let { lines += " ".repeat(STATUS_WIDTH + 2) + it }
        for (statement in result.statementLines(report.asOf)) {
            lines += " ".repeat(STATUS_WIDTH + 2) + printableReport(statement, keepBreaks = false)
        }
    }
    if (report.results.isEmpty()) lines += "  no requirement and no check was declared"
    val count = report.results.groupingBy { it.status }.eachCount()
    lines +=
        "Results: ${count[RuleStatus.SATISFIED] ?: 0} satisfied, ${count[RuleStatus.VIOLATED] ?: 0} violated, " +
        "${count[RuleStatus.NOT_CHECKED] ?: 0} not checked, ${count[RuleStatus.NOT_APPLICABLE] ?: 0} not applicable"
    val statements = report.statementCounts()
    if (!statements.isEmpty) lines += statements.text()
    lines += "Verdict: ${report.verdict.id}"
    lines += printableReport(report.notice)
    return lines.joinToString("\n")
}

private fun measurementText(measurement: Measurement?): String? {
    if (measurement !is Measurement.Values) return null
    val unit = measurement.unit?.let { " $it" }.orEmpty()
    return listOfNotNull(
        "value ${measurement.value}$unit",
        measurement.limit?.let { "limit $it$unit" },
        measurement.margin?.let { "margin $it$unit" },
    ).joinToString(", ")
}
