package dev.kstep.cli

import dev.kstep.script.BillOfMaterials
import dev.kstep.script.BomException
import dev.kstep.script.BomMass
import dev.kstep.script.KStepBomCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.PurchaseInfo
import dev.kstep.script.StandardsException
import dev.kstep.script.billOfMaterials
import java.io.File
import java.nio.file.Path

// `kstep bom <script.kstep.kts>` (ADR-0212, experimental): the parts list of the script's assemblies.

private const val WHAT = "parts list"
internal const val MAX_BOM_BYTES = 8 * 1024 * 1024
private const val MAX_BOM_DETAILS = 5
private const val FORMAT = "--format"
private const val OUT = "--out"
private const val TOTALS = "--totals"
private const val FAILED = 1

/** The output format of `kstep bom`. */
enum class BomFormat(
    val id: String,
) {
    CSV("csv"),
    JSON("json"),
}

// `bom <script> [--format csv|json] [--out <file>] [--totals] [--standard-values <file>]...`
internal fun resolveBomCommand(rest: List<String>): CliCommand {
    var scriptPath: String? = null
    var format: BomFormat? = null
    var outPath: String? = null
    var totals = false
    val standardValuePaths = ArrayList<String>()
    var i = 0
    while (i < rest.size) {
        when (val arg = rest[i]) {
            STANDARD_VALUES -> {
                standardValuePaths += rest.getOrNull(i + 1) ?: return missingValue("bom", STANDARD_VALUES)
                i += 2
            }
            FORMAT -> {
                if (format != null) return givenTwice("bom", FORMAT)
                val text = rest.getOrNull(i + 1) ?: return missingValue("bom", FORMAT)
                format = BomFormat.entries.firstOrNull { it.id == text } ?: return invalidValue("bom", FORMAT, text)
                i += 2
            }
            OUT -> {
                if (outPath != null) return givenTwice("bom", OUT)
                val text = rest.getOrNull(i + 1) ?: return missingValue("bom", OUT)
                if (formatOfName(text) == null) return invalidValue("bom", OUT, text)
                outPath = text
                i += 2
            }
            TOTALS -> {
                if (totals) return givenTwice("bom", TOTALS)
                totals = true
                i += 1
            }
            else -> {
                if (arg.startsWith("-")) return unknownOption("bom", arg)
                if (scriptPath != null) return unexpectedArgument("bom", arg)
                scriptPath = arg
                i += 1
            }
        }
    }
    val script = scriptPath ?: return missingArg("bom", "<script.kstep.kts>")
    val byName = outPath?.let { formatOfName(it) }
    if (format != null && byName != null && format != byName) {
        return usageError("bom", "$FORMAT ${format.id} does not match the extension of $OUT")
    }
    val effective = format ?: byName ?: BomFormat.CSV
    if (totals && effective == BomFormat.JSON) return notWith("bom", TOTALS, "the json format")
    return CliCommand.Bom(script, effective, outPath, totals, standardValuePaths)
}

private fun formatOfName(name: String): BomFormat? =
    BomFormat.entries.firstOrNull { name.endsWith(".${it.id}", ignoreCase = true) }

/**
 * A failure that ends `bom` with exit 1 and nothing written. [problem] is the plain message, [cliText] the text of the
 * command line (with the code in front, where it has one).
 */
internal class BomFailure(
    val code: String?,
    val problem: String,
    val cliText: String = problem,
    val details: List<String> = emptyList(),
)

/**
 * Where a run of `bom` reports to. The run itself is the same for every output, so the list and the refusals come from
 * one place (the command line and the MCP worker, ADR-0212).
 */
internal interface BomOutput {
    fun failed(failure: BomFailure)

    /** The process is being ended before the run finished (shutdown hook). */
    fun aborted(outRequested: Boolean)

    /** The list was written, to [file] or, when `null`, to stdout. */
    fun written(
        bom: BillOfMaterials,
        file: Path?,
    )
}

/** The text output of `kstep bom`. */
internal object CliBomOutput : BomOutput {
    override fun failed(failure: BomFailure) = errLine(printableReport("kstep bom: ${failure.cliText}"))

    override fun aborted(outRequested: Boolean) {
        errLine("kstep bom: the process was ended before the parts list was finished")
        if (outRequested) errLine("kstep bom: no file was written; an existing file was left unchanged")
    }

    override fun written(
        bom: BillOfMaterials,
        file: Path?,
    ) {
        file?.let { outLine("Parts list written: ${printableReport(it.fileName.toString(), keepBreaks = false)}") }
        notes(bom)
    }
}

/** [runBom], guarded against a script that ends the process itself, see [guardAgainstScriptExit]. */
internal fun runBomGuarded(
    command: CliCommand.Bom,
    output: BomOutput = CliBomOutput,
): Int = guardAgainstScriptExit({ output.aborted(command.outPath != null) }) { runBom(command, output) }

/** 0 written (also with an incomplete mass), 1 error with nothing written. */
internal fun runBom(
    command: CliCommand.Bom,
    output: BomOutput = CliBomOutput,
): Int =
    try {
        writeBom(command, output)
    } catch (e: OutputFileException) {
        output.report(coded(KStepBomCodes.OUTPUT, e.message.orEmpty()))
    } catch (e: BomException) {
        output.report(coded(e.code, e.message.orEmpty()))
    } catch (e: StandardsException) {
        output.report(coded(e.code, e.message.orEmpty()))
    }

private fun coded(
    code: String,
    problem: String,
) = BomFailure(code, problem, "$code: $problem")

private fun BomOutput.report(failure: BomFailure): Int {
    failed(failure)
    return FAILED
}

private fun writeBom(
    command: CliCommand.Bom,
    output: BomOutput,
): Int {
    val script = File(command.scriptPath)
    if (!script.isFile) {
        return output.report(BomFailure(null, "'${shown(command.scriptPath)}' is not a readable script file"))
    }
    val scriptPath = script.toPath().toAbsolutePath().normalize()
    val target = command.outPath?.let { OutputFile.target(it, WHAT) }
    // Before anything runs: a target that must not be overwritten is refused at once.
    target?.let { OutputFile.check(it, listOf(scriptPath), WHAT) }
    // ADR-0205: read once, before the script runs.
    val standardValues = loadStandardValues(command.standardValuePaths)
    projectWarnings(standardValues, command.scriptPath).forEach { errLine("kstep bom: $it") }
    val inputs = listOf(scriptPath) + command.standardValuePaths.map { Path.of(it) }
    target?.let { OutputFile.check(it, inputs, WHAT) }

    val recorded = KStepScriptHost.evalRecording(script, standardValues = standardValues)
    val outcome = recorded.outcome
    if (outcome !is KStepScriptOutcome.Success) return output.report(bomScriptFailure(outcome))
    val bom =
        try {
            billOfMaterials(outcome.model)
        } finally {
            closeShapes(outcome.model)
        }
    val text = render(bom, command)
    if (target == null) {
        outBytes(text)
        if (System.out.checkError()) {
            return output.report(coded(KStepBomCodes.OUTPUT, "the parts list was not written"))
        }
    } else {
        val folder = scriptPath.parent
        OutputFile.write(target, text, inputs + recorded.dependencies.map { folder.resolve(it) }, WHAT)
    }
    output.written(bom, target)
    return 0
}

internal fun bomScriptFailure(outcome: KStepScriptOutcome): BomFailure {
    val text =
        if (outcome is KStepScriptOutcome.RuntimeError) {
            "script failed (${outcome.exceptionClass}): ${outcome.message}"
        } else {
            errorText(outcome)
        }
    val code =
        when (outcome) {
            is KStepScriptOutcome.RuntimeError -> outcome.code
            is KStepScriptOutcome.CompilationError -> KStepScriptOutcomeCodes.COMPILATION_ERROR
            is KStepScriptOutcome.NoModelProduced -> KStepScriptOutcomeCodes.NO_MODEL_PRODUCED
            else -> null
        }
    val details =
        (outcome as? KStepScriptOutcome.CompilationError)
            ?.diagnostics
            .orEmpty()
            .filter { it.severity == "ERROR" }
            .take(MAX_BOM_DETAILS)
            .map { d -> (d.line?.let { "line $it: " } ?: "") + d.message }
    return BomFailure(code, text, details = details)
}

/** The whole text, at most [MAX_BOM_BYTES]; a longer list is refused, never cut. */
private fun render(
    bom: BillOfMaterials,
    command: CliCommand.Bom,
): String {
    fun tooLarge(): Nothing =
        throw BomException(KStepBomCodes.LIMIT, "the bill of materials would be larger than $MAX_BOM_BYTES bytes")
    // Before building anything: one long name repeated on thousands of lines must not exhaust the memory.
    if (textLength(bom) + repeatedLabelLength(bom, command) > MAX_BOM_BYTES) tooLarge()
    val text =
        when (command.format) {
            BomFormat.CSV -> bomCsv(bom, command.totals)
            BomFormat.JSON -> asciiJson(bomJson(bom).toString()) + "\n"
        }
    if (text.toByteArray(Charsets.UTF_8).size > MAX_BOM_BYTES) tooLarge()
    return text
}

private fun textLength(bom: BillOfMaterials): Long {
    fun length(vararg texts: String?): Long = texts.sumOf { it?.length?.toLong() ?: 0L }

    fun bought(p: PurchaseInfo?): Long = length(p?.designation, p?.supplier, p?.orderNumber)
    return bom.assemblies.sumOf { assembly ->
        (listOf(assembly.root) + assembly.items).sumOf {
            length(it.partNumber, it.name, it.material) + bought(it.purchased)
        } +
            assembly.totals.sumOf { length(it.partNumber, it.name, it.material) + bought(it.purchased) }
    } + bom.unusedParts.sumOf { length(it.partNumber, it.name) }
}

// The CSV column `assembly` repeats the label of the top assembly on every row, the JSON names it once.
private fun repeatedLabelLength(
    bom: BillOfMaterials,
    command: CliCommand.Bom,
): Long {
    if (command.format != BomFormat.CSV) return 0
    return bom.assemblies.sumOf { assembly ->
        val rows = if (command.totals) assembly.totals.size else assembly.items.size + 1
        csvText(assembly.label()).length.toLong() * rows
    }
}

// Hints on stderr; they never change the exit code.
private fun notes(bom: BillOfMaterials) {
    for (assembly in bom.assemblies) {
        val label = shown(assembly.root.partNumber ?: assembly.root.name.orEmpty())
        when (assembly.root.mass) {
            is BomMass.Known -> Unit
            BomMass.Withheld -> errLine("kstep bom: $label: total mass withheld")
            else ->
                errLine(
                    "kstep bom: $label: total mass incomplete: ${assembly.partsWithoutMass} part(s) without mass",
                )
        }
    }
    if (bom.unusedParts.isNotEmpty()) {
        errLine("kstep bom: ${bom.unusedParts.size} registered part(s) are not used in an assembly")
    }
    val withBody =
        bom.assemblies
            .flatMap { listOf(it.root) + it.items }
            .filter { it.includesOwnBody }
            .map { it.partNumber ?: it.name.orEmpty() }
            .distinct()
    withBody.forEach {
        errLine("kstep bom: assembly ${shown(it)} has a body of its own; its mass counts in the assembly mass")
    }
}
