package dev.kstep.cli

import dev.kstep.rules.pack.CsvDecimal
import dev.kstep.rules.pack.CsvSeparator
import dev.kstep.rules.pack.PlausibilityReport
import dev.kstep.rules.pack.RulePackageException
import dev.kstep.rules.pack.RulePackageLimits
import dev.kstep.rules.pack.RuleSkeleton
import dev.kstep.rules.pack.RuleSkeletonFormat
import dev.kstep.rules.pack.RuleValuesCsv
import dev.kstep.rules.pack.RuleValuesCsvException
import dev.kstep.rules.pack.RuleValuesFormat
import dev.kstep.rules.pack.SkeletonTable
import dev.kstep.rules.pack.ValueSource
import dev.kstep.rules.pack.checkPlausibility
import dev.kstep.rules.pack.emptyValues
import dev.kstep.rules.pack.fill
import dev.kstep.rules.pack.importCsv
import dev.kstep.rules.pack.verifyEntry
import dev.kstep.rules.report.parseReportDay
import java.io.IOError
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Clock
import java.time.LocalDate

// `kstep standards new|export-template|import` (ADR-0207), `verify-entry` (ADR-0209) and `check` (ADR-0208). No message
// holds a path, a value or a text of the input, also no usage error: unexpectedArgument and unknownOption echo the
// argument and are not used here.

private const val COMMAND = "standards"
private const val SKELETON = "--skeleton"
private const val OUT = "--out"
private const val DOCUMENT = "--document"
private const val LICENSEE = "--licensee"
private const val ACQUIRED = "--acquired"
private const val TABLE = "--table"
private const val SEPARATOR = "--separator"
private const val DECIMAL = "--decimal"
private const val VALUES = "--values"
private const val PLACE = "--place"
private const val BY = "--by"
private const val REPLACE = "--replace"

private const val FINDING_EXIT_CODE = 3
private const val INCOMPLETE_EXIT_CODE = 4

private const val VALUES_ENDING = ".kstep-values.json"
private const val CSV_ENDING = ".kstep-values.csv"

internal fun resolveStandardsCommand(
    rest: List<String>,
    clock: Clock,
): CliCommand {
    val options = rest.drop(1)
    return when (rest.firstOrNull()) {
        "new" -> resolveNew(options)
        "export-template" -> resolveTemplate(options)
        "import" -> resolveImport(options, clock)
        "verify-entry" -> resolveVerifyEntry(options, clock)
        "check" -> resolveCheck(options)
        null -> usageError(COMMAND, "missing subcommand: new, export-template, import, verify-entry or check")
        else -> usageError(COMMAND, "unknown subcommand: expected new, export-template, import, verify-entry or check")
    }
}

/** The arguments of one subcommand: option values, flags and positional arguments, or why they are wrong. */
private class Options(
    val values: Map<String, String>,
    val flags: Set<String>,
    val positional: List<String>,
)

private sealed interface Read {
    class Ok(
        val options: Options,
    ) : Read

    class Wrong(
        val command: CliCommand,
    ) : Read
}

private fun readOptions(
    args: List<String>,
    valued: Set<String>,
    required: List<String>,
    flags: Set<String> = emptySet(),
    positionals: Int = 0,
): Read {
    val values = LinkedHashMap<String, String>()
    val given = LinkedHashSet<String>()
    val positional = ArrayList<String>()

    fun wrong(message: String): Read = Read.Wrong(usageError(COMMAND, message))
    var i = 0
    while (i < args.size) {
        val arg = args[i]
        when {
            arg in valued -> {
                if (arg in values) return wrong("$arg given twice")
                values[arg] = args.getOrNull(i + 1) ?: return wrong("$arg needs a value")
                i += 2
                continue
            }
            arg in flags -> if (!given.add(arg)) return wrong("$arg given twice")
            arg.startsWith("-") ->
                return wrong("unknown option (argument ${i + 2}); a value is the next argument, without '='")
            positional.size >= positionals -> return wrong("unexpected argument (argument ${i + 2})")
            else -> positional.add(arg)
        }
        i += 1
    }
    required.firstOrNull { it !in values }?.let { return wrong("missing $it") }
    return Read.Ok(Options(values, given, positional))
}

private fun resolveNew(args: List<String>): CliCommand {
    val read =
        readOptions(args, setOf(SKELETON, OUT, DOCUMENT, LICENSEE, ACQUIRED), listOf(SKELETON, OUT, DOCUMENT))
    val options = if (read is Read.Ok) read.options else return (read as Read.Wrong).command
    val out = options.values.getValue(OUT)
    if (!out.endsWith(VALUES_ENDING)) return usageError(COMMAND, "$OUT must end in $VALUES_ENDING")
    val acquired =
        options.values[ACQUIRED]?.let {
            parseReportDay(it) ?: return usageError(COMMAND, "invalid value for $ACQUIRED (YYYY-MM-DD)")
        }
    return CliCommand.StandardsNew(
        skeletonPath = options.values.getValue(SKELETON),
        outPath = out,
        document = options.values.getValue(DOCUMENT),
        licensee = options.values[LICENSEE],
        acquired = acquired,
    )
}

private fun resolveTemplate(args: List<String>): CliCommand {
    val all = listOf(SKELETON, TABLE, SEPARATOR, OUT)
    val read = readOptions(args, all.toSet(), all)
    val options = if (read is Read.Ok) read.options else return (read as Read.Wrong).command
    val separator = separatorOf(options) ?: return usageError(COMMAND, "$SEPARATOR must be comma or semicolon")
    val out = options.values.getValue(OUT)
    if (!out.endsWith(CSV_ENDING)) return usageError(COMMAND, "$OUT must end in $CSV_ENDING")
    return CliCommand.StandardsTemplate(
        skeletonPath = options.values.getValue(SKELETON),
        tableId = options.values.getValue(TABLE),
        separator = separator,
        outPath = out,
    )
}

private fun resolveImport(
    args: List<String>,
    clock: Clock,
): CliCommand {
    val all = listOf(SKELETON, VALUES, TABLE, SEPARATOR, DECIMAL, PLACE, BY)
    val read = readOptions(args, all.toSet(), all, flags = setOf(REPLACE), positionals = 1)
    val options = if (read is Read.Ok) read.options else return (read as Read.Wrong).command
    val csv = options.positional.firstOrNull() ?: return usageError(COMMAND, "missing <file.csv>")
    csvFormError(options)?.let { return usageError(COMMAND, it) }
    return CliCommand.StandardsImport(
        csvPath = csv,
        skeletonPath = options.values.getValue(SKELETON),
        valuesPath = options.values.getValue(VALUES),
        tableId = options.values.getValue(TABLE),
        separator = checkNotNull(separatorOf(options)),
        decimal = checkNotNull(decimalOf(options)),
        place = options.values.getValue(PLACE),
        by = options.values.getValue(BY),
        replace = REPLACE in options.flags,
        on = LocalDate.now(clock),
    )
}

private fun resolveVerifyEntry(
    args: List<String>,
    clock: Clock,
): CliCommand {
    val all = listOf(SKELETON, VALUES, TABLE, SEPARATOR, DECIMAL, BY)
    val read = readOptions(args, all.toSet(), all, positionals = 1)
    val options = if (read is Read.Ok) read.options else return (read as Read.Wrong).command
    val csv = options.positional.firstOrNull() ?: return usageError(COMMAND, "missing <second.csv>")
    csvFormError(options)?.let { return usageError(COMMAND, it) }
    return CliCommand.StandardsVerifyEntry(
        csvPath = csv,
        skeletonPath = options.values.getValue(SKELETON),
        valuesPath = options.values.getValue(VALUES),
        tableId = options.values.getValue(TABLE),
        separator = checkNotNull(separatorOf(options)),
        decimal = checkNotNull(decimalOf(options)),
        by = options.values.getValue(BY),
        on = LocalDate.now(clock),
    )
}

private fun resolveCheck(args: List<String>): CliCommand {
    val all = listOf(SKELETON, VALUES)
    val read = readOptions(args, all.toSet(), all)
    val options = if (read is Read.Ok) read.options else return (read as Read.Wrong).command
    return CliCommand.StandardsCheck(
        skeletonPath = options.values.getValue(SKELETON),
        valuesPath = options.values.getValue(VALUES),
    )
}

private fun separatorOf(options: Options): CsvSeparator? =
    CsvSeparator.entries.firstOrNull { it.id == options.values[SEPARATOR] }

private fun decimalOf(options: Options): CsvDecimal? =
    CsvDecimal.entries.firstOrNull {
        it.id == options.values[DECIMAL]
    }

/** What is wrong with `--separator` and `--decimal`, or null. */
private fun csvFormError(options: Options): String? {
    val separator = separatorOf(options) ?: return "$SEPARATOR must be comma or semicolon"
    val decimal = decimalOf(options) ?: return "$DECIMAL must be point or comma"
    return if (separator.char == decimal.char) "$SEPARATOR comma cannot be combined with $DECIMAL comma" else null
}

/**
 * Exit 0 done, 1 error; nothing is written on an error. `check` writes nothing at all and also exits with 3 (finding)
 * and 4 (incomplete). `verify-entry` exits with 3 (a difference) and 4 (incomplete) too, and has then written the
 * matching cells.
 */
internal fun runStandards(
    command: CliCommand.Standards,
    out: PrintStream = System.out,
    err: PrintStream = System.err,
): Int =
    try {
        when (command) {
            is CliCommand.StandardsNew -> {
                runNew(command, out, err)
                0
            }
            is CliCommand.StandardsTemplate -> {
                runTemplate(command, out, err)
                0
            }
            is CliCommand.StandardsImport -> {
                runImportValues(command, out, err)
                0
            }
            is CliCommand.StandardsVerifyEntry -> runVerifyEntry(command, out, err)
            is CliCommand.StandardsCheck -> runCheck(command, out, err)
        }
    } catch (e: StandardsFileException) {
        err.printLine("${e.code} ${e.message}")
        1
    } catch (e: RulePackageException) {
        err.printLine(e.message)
        1
    } catch (e: RuleValuesCsvException) {
        val head =
            if (e.code == "KSTEP-N-019") "cells are already captured" else "the CSV file or table is not acceptable"
        err.printLine("${e.code} $head; nothing was written")
        e.problems.forEach { err.printLine("  ${it.text()}") }
        if (e.more > 0) err.printLine("  and ${e.more} more")
        1
    } catch (e: IOException) {
        unexpected(err, e)
    } catch (e: IOError) {
        unexpected(err, e)
    } catch (e: RuntimeException) {
        unexpected(err, e)
    }

// The class only: a message of a library can quote a path or the input.
private fun unexpected(
    err: PrintStream,
    failure: Throwable,
): Int {
    err.printLine("KSTEP-N-020 unexpected failure (${failure::class.simpleName})")
    return 1
}

/** The skeleton and the folder it lies in. */
private fun readSkeleton(text: String): Pair<RuleSkeleton, Path> {
    val path = StandardsFiles.path(text, "skeleton")
    val json = StandardsFiles.readText(path, "skeleton", RulePackageLimits.MAX_DOCUMENT_BYTES)
    val skeleton = RuleSkeletonFormat.read(json.toByteArray().inputStream())
    return skeleton to path.toAbsolutePath().parent
}

private fun tableOf(
    skeleton: RuleSkeleton,
    id: String,
): SkeletonTable =
    skeleton.table(id) ?: throw StandardsFileException("KSTEP-N-014", "the skeleton has no table with this id")

private fun warnIfInProject(
    file: Path,
    folder: Path,
    what: String,
    err: PrintStream,
) {
    if (StandardsFiles.liesInProject(file, folder)) {
        err.printLine(
            "KSTEP-N-017 warning: $what lies in a project (the folder of the skeleton or a Git work tree); " +
                "keep licensed values outside it",
        )
    }
}

private fun runNew(
    command: CliCommand.StandardsNew,
    out: PrintStream,
    err: PrintStream,
) {
    val (skeleton, folder) = readSkeleton(command.skeletonPath)
    val target = StandardsFiles.path(command.outPath, "values file")
    val source = ValueSource.of(command.document, command.licensee, command.acquired)
    val empty = skeleton.emptyValues(source)
    StandardsFiles.createNew(target, RuleValuesFormat.write(empty.values))
    warnIfInProject(target, folder, "the values file", err)
    val listed = empty.values.tables.sumOf { it.cells.size }
    out.printLine("Wrote an empty values file for ${skeleton.id} ${skeleton.edition}: $listed cells listed.")
    if (!empty.allCellsListed) {
        out.printLine("Only the first cell of each table is listed; missing cells count as empty.")
    }
}

private fun runTemplate(
    command: CliCommand.StandardsTemplate,
    out: PrintStream,
    err: PrintStream,
) {
    val (skeleton, folder) = readSkeleton(command.skeletonPath)
    val table = tableOf(skeleton, command.tableId)
    val target = StandardsFiles.path(command.outPath, "template")
    val text = RuleValuesCsv.template(table, command.separator)
    StandardsFiles.createNew(target, text.toByteArray())
    warnIfInProject(target, folder, "the template", err)
    out.printLine(
        "Wrote the CSV template of table ${table.id} of ${skeleton.id} ${skeleton.edition}: ${table.rows.size} rows.",
    )
}

private fun runImportValues(
    command: CliCommand.StandardsImport,
    out: PrintStream,
    err: PrintStream,
) {
    val (skeleton, folder) = readSkeleton(command.skeletonPath)
    val valuesPath = StandardsFiles.path(command.valuesPath, "values file")
    val valuesText = readValues(valuesPath)
    val filled = skeleton.fill(RuleValuesFormat.read(valuesText.toByteArray().inputStream()))
    val table = tableOf(skeleton, command.tableId)
    val csvPath = StandardsFiles.path(command.csvPath, "CSV file")
    val csvText = StandardsFiles.readText(csvPath, "CSV file", RuleValuesCsv.MAX_BYTES, "KSTEP-N-018")
    val csv = RuleValuesCsv.read(csvText, table, command.separator, command.decimal)
    val result = filled.importCsv(csv, command.place, command.by, command.on, command.replace)
    if (result.captured + result.replaced > 0) {
        StandardsFiles.replace(valuesPath, RuleValuesFormat.write(result.values), valuesText)
    }
    warnIfInProject(valuesPath, folder, "the values file", err)
    warnIfInProject(csvPath, folder, "the CSV file", err)
    val replaced = if (result.replaced > 0) "${result.replaced} replaced, " else ""
    out.printLine(
        "Imported into ${skeleton.id} ${skeleton.edition}, table ${table.id}: ${result.captured} captured " +
            "(entered, not verified), $replaced${result.unchanged} unchanged, ${csv.emptyFields} left empty.",
    )
}

// Fixed wording only: no value, key cell, place, person, document or path (ADR-0209). Nothing is printed before the
// values file is written.
private fun runVerifyEntry(
    command: CliCommand.StandardsVerifyEntry,
    out: PrintStream,
    err: PrintStream,
): Int {
    val (skeleton, folder) = readSkeleton(command.skeletonPath)
    val valuesPath = StandardsFiles.path(command.valuesPath, "values file")
    val valuesText = readValues(valuesPath)
    val filled = skeleton.fill(RuleValuesFormat.read(valuesText.toByteArray().inputStream()))
    val table = tableOf(skeleton, command.tableId)
    val csvPath = StandardsFiles.path(command.csvPath, "CSV file")
    val csvText = StandardsFiles.readText(csvPath, "CSV file", RuleValuesCsv.MAX_BYTES, "KSTEP-N-018")
    val csv = RuleValuesCsv.read(csvText, table, command.separator, command.decimal)
    val result = filled.verifyEntry(csv, command.by, command.on)
    if (result.verified > 0) {
        StandardsFiles.replace(valuesPath, RuleValuesFormat.write(result.values), valuesText)
    }
    warnIfInProject(valuesPath, folder, "the values file", err)
    warnIfInProject(csvPath, folder, "the CSV file", err)

    out.printLine(
        "Compared with ${skeleton.id} ${skeleton.edition}, table ${table.id}: ${result.verified} verified " +
            "(${result.verifiedByOther} double-entry, ${result.verifiedBySamePerson} double-entry-same-person), " +
            "${result.alreadyVerified} already verified, ${result.differing} differing, " +
            "${result.withoutFirstEntry} without a first entry, ${result.withoutSecondEntry} not entered again, " +
            "${csv.emptyFields} left empty.",
    )
    result.problems.forEach { out.printLine(it.text()) }
    if (result.more > 0) out.printLine("and ${result.more} more")
    if (result.verifiedBySamePerson > 0) {
        out.printLine("Results that use a cell entered twice by the same person stay not_checked.")
    }
    out.printLine("Persons are statements, not signatures; kSTEP cannot tell whether the second entry was independent.")
    return when {
        result.differing > 0 -> FINDING_EXIT_CODE
        !result.complete -> INCOMPLETE_EXIT_CODE
        else -> 0
    }
}

/** The text of an existing values file: bounded in size and never through a link. */
private fun readValues(valuesPath: Path): String {
    if (!Files.exists(valuesPath, LinkOption.NOFOLLOW_LINKS)) {
        throw StandardsFileException(
            "KSTEP-N-002",
            "values file: the file does not exist; create it with 'kstep standards new'",
        )
    }
    return StandardsFiles.readText(valuesPath, "values file", RulePackageLimits.MAX_DOCUMENT_BYTES)
}

// Fixed wording only: no value, key cell, place, person, document or path (ADR-0208 D7).
private fun runCheck(
    command: CliCommand.StandardsCheck,
    out: PrintStream,
    err: PrintStream,
): Int {
    val (skeleton, folder) = readSkeleton(command.skeletonPath)
    val valuesPath = StandardsFiles.path(command.valuesPath, "values file")
    val valuesText = readValues(valuesPath)
    val filled = skeleton.fill(RuleValuesFormat.read(valuesText.toByteArray().inputStream()))
    val report = filled.checkPlausibility()
    warnIfInProject(valuesPath, folder, "the values file", err)

    val found =
        if (report.findingCount == 0L) {
            "no findings" + if (report.complete) "" else ", incomplete"
        } else {
            counted(report.findingCount, "finding")
        }
    out.printLine("Checked ${skeleton.id} ${skeleton.edition}: $found.")
    printTables(report, out)
    out.printLine("sample calculations: not performed (not supported)")
    report.findings.forEach { out.printLine(it.text()) }
    if (report.more > 0) out.printLine("and ${report.more} more")
    out.printLine("No status was changed. A value without a finding is not verified.")
    return when {
        report.findingCount > 0 -> FINDING_EXIT_CODE
        !report.complete -> INCOMPLETE_EXIT_CODE
        else -> 0
    }
}

private fun printTables(
    report: PlausibilityReport,
    out: PrintStream,
) {
    val outcomes = report.outcomes.groupBy { it.table }
    for (table in report.tables) {
        out.printLine(
            "table ${table.table}: ${table.cells} cells, ${table.filled} with a value, " +
                "${table.checked} covered by a performed check",
        )
        for (outcome in outcomes[table.table].orEmpty()) {
            val result =
                if (outcome.possible == 0L) {
                    "not performed (nothing to compare)"
                } else {
                    "${outcome.done} of ${outcome.possible} comparisons performed, " +
                        counted(outcome.findings, "finding")
                }
            out.printLine("  check ${outcome.check} ${outcome.kind.id}: $result")
        }
        if (table.undeclared.isNotEmpty()) {
            out.printLine("  ${table.undeclared.joinToString { it.id }}: not performed (not declared)")
        }
    }
}

private fun counted(
    count: Long,
    noun: String,
): String = if (count == 1L) "1 $noun" else "$count ${noun}s"
