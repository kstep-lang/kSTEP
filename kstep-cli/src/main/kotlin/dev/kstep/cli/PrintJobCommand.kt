package dev.kstep.cli

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.preview.PreviewContentKind
import dev.kstep.preview.PreviewEncodingException
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.RenderFallbackReasons
import dev.kstep.preview.RenderFormat
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.input.InputPathRules
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path

// `kstep print-job prepare|approve|check` (ADR-0222, experimental): slices one part with PrusaSlicer into a self-contained
// job folder, records what was and was not checked, and lets a person approve it. It controls no printer.

private const val COMMAND = "print-job"
private const val PREPARE = "print-job prepare"

private const val SLICER = "--slicer"
private const val PROFILE = "--profile"
private const val VOLUME = "--volume"
private const val MAX_NOZZLE = "--max-nozzle"
private const val MAX_BED = "--max-bed"
private const val OUT = "--out"

private const val MAX_SCRIPT_BYTES = 4 * 1024 * 1024
private const val MAX_NUMBER_CHARS = 12
private val NUMBER = Regex("""-?(\d+(\.\d+)?|\.\d+)""")

/** The codes of `kstep print-job` (ADR-0222). */
internal object PrintJobCodes {
    const val PART: String = "KSTEP-J-001"
    const val WITHHELD: String = "KSTEP-J-002"
    const val SLICER_PROGRAM: String = "KSTEP-J-003"
    const val PROFILE: String = "KSTEP-J-004"
    const val SLICER_RUN: String = "KSTEP-J-005"
    const val OUTPUT: String = "KSTEP-J-006"
    const val NOT_APPROVABLE: String = "KSTEP-J-007"
    const val APPROVAL_INVALID: String = "KSTEP-J-008"
}

internal class PrintJobException(
    val code: String,
    message: String,
) : RuntimeException(message)

/** The STL of the one part and what the run read to produce it. */
internal class PrintModel(
    val stl: ByteArray,
    val watertight: Boolean,
    val dependencies: List<String>,
)

internal fun resolvePrintJobCommand(rest: List<String>): CliCommand {
    val action = rest.firstOrNull() ?: return usageError(COMMAND, "missing prepare, approve or check")
    val args = rest.drop(1)
    return when (action) {
        "prepare" -> resolvePrepare(args)
        "approve" -> resolveFolder(args, "$COMMAND approve") { CliCommand.PrintJobApprove(it) }
        "check" -> resolveFolder(args, "$COMMAND check") { CliCommand.PrintJobCheck(it) }
        else -> usageError(COMMAND, "unknown action '${shown(action)}'; expected prepare, approve or check")
    }
}

private fun resolveFolder(
    args: List<String>,
    name: String,
    build: (String) -> CliCommand,
): CliCommand {
    var folder: String? = null
    for (arg in args) {
        if (arg.startsWith("-")) return unknownOption(COMMAND, arg)
        if (folder != null) return unexpectedArgument(COMMAND, arg)
        folder = arg
    }
    val path = folder ?: return missingArg(name, "<folder>")
    if (!isPath(path)) return invalidValue(COMMAND, "<folder>", path)
    return build(path)
}

private fun isPath(text: String): Boolean =
    try {
        Path.of(text)
        text.isNotEmpty()
    } catch (_: InvalidPathException) {
        false
    }

private fun resolvePrepare(args: List<String>): CliCommand {
    var script: String? = null
    val values = LinkedHashMap<String, String>()
    var i = 0
    while (i < args.size) {
        when (val arg = args[i]) {
            SLICER, PROFILE, VOLUME, MAX_NOZZLE, MAX_BED, OUT -> {
                if (arg in values) return givenTwice(COMMAND, arg)
                // The next argument is the value, also when it starts with '-'.
                values[arg] = args.getOrNull(i + 1) ?: return missingValue(COMMAND, arg)
                i += 2
            }
            else -> {
                if (arg.startsWith("-")) return unknownOption(COMMAND, arg)
                if (script != null) return unexpectedArgument(COMMAND, arg)
                script = arg
                i += 1
            }
        }
    }
    val scriptPath = script ?: return missingArg(PREPARE, "<script.kstep.kts>")
    for ((option, hint) in listOf(
        SLICER to "<program>",
        PROFILE to "<file.ini>",
        VOLUME to "<x0:x1,y0:y1,z0:z1>",
        MAX_NOZZLE to "<C>",
        MAX_BED to "<C>",
        OUT to "<new folder>",
    )) {
        if (option !in values) return missingArg(PREPARE, "$option $hint")
    }
    val volumeText = values.getValue(VOLUME)
    val volume = parseVolume(volumeText) ?: return invalidValue(COMMAND, VOLUME, volumeText)
    val nozzleText = values.getValue(MAX_NOZZLE)
    val nozzle =
        parseNumber(nozzleText)?.takeIf { it > 0.0 } ?: return invalidValue(COMMAND, MAX_NOZZLE, nozzleText)
    val bedText = values.getValue(MAX_BED)
    val bed = parseNumber(bedText)?.takeIf { it >= 0.0 } ?: return invalidValue(COMMAND, MAX_BED, bedText)
    for (option in listOf(SLICER, PROFILE, OUT)) {
        val path = values.getValue(option)
        if (!isPath(path)) return invalidValue(COMMAND, option, path)
    }
    if (!isPath(scriptPath)) return invalidValue(COMMAND, "<script.kstep.kts>", scriptPath)
    return CliCommand.PrintJobPrepare(
        scriptPath,
        values.getValue(SLICER),
        values.getValue(PROFILE),
        PrintLimits(volume[0], volume[1], volume[2], nozzle, bed),
        values.getValue(OUT),
    )
}

/** Plain decimals only: `toDoubleOrNull` alone would accept `NaN`, `1e5` and `5f`. */
private fun parseNumber(text: String): Double? =
    if (text.length > MAX_NUMBER_CHARS || !NUMBER.matches(text)) null else text.toDouble()

private fun parseVolume(text: String): List<AxisRange>? {
    val parts = text.split(",")
    if (parts.size != 3) return null
    return parts.map { part ->
        val ends = part.split(":")
        if (ends.size != 2) return null
        val min = parseNumber(ends[0]) ?: return null
        val max = parseNumber(ends[1]) ?: return null
        if (min >= max) return null
        AxisRange(min, max)
    }
}

private fun renderStl(script: File): PreviewOutcome =
    PreviewRenderer.render(PreviewRequest(PreviewSource.ScriptFile(script), format = RenderFormat.STL))

/** Refuses everything but one closed or open part; pure, so that every refusal is testable without OCCT. */
internal fun printModelOf(outcome: PreviewOutcome): PrintModel {
    val rendered =
        when (outcome) {
            is PreviewOutcome.Rendered -> outcome
            is PreviewOutcome.ScriptFailed -> throw noPart(bomScriptFailure(outcome.outcome).cliText)
            is PreviewOutcome.ModelValidationFailed -> throw noPart("the model is not valid")
            is PreviewOutcome.PositionFailed -> throw noPart(outcome.message)
            is PreviewOutcome.InvalidRequest -> throw noPart("the model cannot be rendered")
        }
    // First of all: nothing of a run with withheld values is measured, written or described.
    if (rendered.withholds) {
        throw PrintJobException(
            PrintJobCodes.WITHHELD,
            "the script read withheld values; no print job is made with them",
        )
    }
    val export = rendered.meshExport
    val model = rendered.model
    val geometry = rendered.geometry
    if (rendered.contentKind != PreviewContentKind.GEOMETRY || export == null || model == null || geometry == null) {
        if (rendered.fallbackReason == RenderFallbackReasons.OCCT_UNAVAILABLE) {
            throw noPart("the geometry kernel (OCCT) is not available, so there is no part to slice")
        }
        throw noPart("the script gives no printable geometry")
    }
    if (model.shapeCount != 1) {
        throw noPart("the script has ${model.shapeCount} shapes; exactly one part can be printed")
    }
    if (geometry.instanceCount != 1) {
        throw noPart("the part is placed ${geometry.instanceCount} times; exactly one instance can be printed")
    }
    return PrintModel(rendered.bytes, export.watertight, rendered.dependencies)
}

private fun noPart(message: String) = PrintJobException(PrintJobCodes.PART, message)

/** One `prepare` run; [abort] is for the shutdown hook, which may run while [prepare] is busy. */
internal class PrintJobPreparer(
    private val model: (File) -> PreviewOutcome = ::renderStl,
    private val slicer: SlicerRunner = SlicerRunner(),
) {
    @Volatile
    private var process: Process? = null

    @Volatile
    private var staging: Path? = null

    /** The exit code of the verdict (0, 3, 4), or 1 with no folder. */
    fun prepare(command: CliCommand.PrintJobPrepare): Int =
        try {
            run(command)
        } catch (e: PrintJobException) {
            failed(e.code, e.message.orEmpty())
        } catch (e: OutputFileException) {
            failed(PrintJobCodes.OUTPUT, e.message.orEmpty())
        } catch (e: IOException) {
            failed(PrintJobCodes.OUTPUT, "the job folder could not be written (${e::class.simpleName})")
        } catch (e: PreviewEncodingException) {
            failed(PrintJobCodes.PART, "the model could not be encoded")
        } catch (e: IllegalArgumentException) {
            // A refused mesh export (ADR-0049 D8).
            failed(PrintJobCodes.PART, e.message ?: "invalid mesh")
        } finally {
            cleanUp()
        }

    /** Ends the running slicer and removes the staging folder; safe to call at any time. */
    fun abort() {
        process?.let { ImportWorkerSupervisor.kill(it) }
        cleanUp()
    }

    private fun cleanUp() {
        staging?.let { deleteTreeQuietly(it) }
    }

    private fun failed(
        code: String,
        problem: String,
    ): Int {
        var text = problem
        staging?.let { text = text.replace(it.toString(), "<job>") }
        errLine(printableReport("kstep $PREPARE: $code: ${withoutPaths(text)}"))
        return 1
    }

    private fun run(command: CliCommand.PrintJobPrepare): Int {
        // Everything cheap comes before the script, which may run for long.
        val script = File(command.scriptPath)
        val scriptBytes = readScriptBytes(script, command.scriptPath)
        val program = slicerProgram(command.slicerPath)
        val programHash = sha256Of(program, MAX_PROGRAM_BYTES, PrintJobCodes.SLICER_PROGRAM)
        val profile = readSlicerProfile(command.profilePath)
        val target = OutputFile.target(command.outPath, "job folder")
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw PrintJobException(PrintJobCodes.OUTPUT, "the job folder already exists; it is never replaced")
        }
        val parent = target.parent
        if (parent == null || !Files.isDirectory(parent)) {
            throw PrintJobException(PrintJobCodes.OUTPUT, "the parent folder of the job folder does not exist")
        }

        val scriptHash = sha256Of(scriptBytes)
        val outcome = model(script)
        if (sha256Of(readScriptBytes(script, command.scriptPath)) != scriptHash) {
            throw noPart("the script file changed while it ran")
        }
        val part = printModelOf(outcome)
        val inputs = inputsOf(script, part.dependencies)
        val stl = stlBounds(part.stl)

        val folder = Files.createTempDirectory(parent, ".${target.fileName}.print-job-")
        staging = folder
        val work = Files.createDirectory(folder.resolve("work"))
        Files.write(work.resolve(JobFiles.MODEL), part.stl)
        Files.write(work.resolve(JobFiles.PROFILE), profile.bytes)

        val result = slicer.run(program, work) { process = it }
        process = null

        val gcodeInWork = work.resolve(JobFiles.GCODE)
        if (!Files.isRegularFile(gcodeInWork, LinkOption.NOFOLLOW_LINKS) || Files.size(gcodeInWork) == 0L) {
            throw PrintJobException(
                PrintJobCodes.SLICER_RUN,
                "the slicer ended without G-code (exit code ${result.exitCode} proves nothing)",
            )
        }
        val unchanged =
            unchanged(work.resolve(JobFiles.MODEL), part.stl) &&
                unchanged(work.resolve(JobFiles.PROFILE), profile.bytes)
        if (!unchanged) throw PrintJobException(PrintJobCodes.SLICER_RUN, "the slicer changed its input files")

        // Our copies are written from memory, after the run, and never over something the slicer may have left there.
        createNew(folder.resolve(JobFiles.SCRIPT), scriptBytes)
        createNew(folder.resolve(JobFiles.MODEL), part.stl)
        createNew(folder.resolve(JobFiles.PROFILE), profile.bytes)
        createNew(folder.resolve(JobFiles.LOG), result.log.toByteArray(Charsets.UTF_8))
        Files.move(gcodeInWork, folder.resolve(JobFiles.GCODE))
        deleteTreeQuietly(work)

        val gcode = scanGcode(folder.resolve(JobFiles.GCODE))
        val checks = listOf(meshCheck(part.watertight)) + fileChecks(stl, gcode, command.limits)
        val verdict = verdictOf(checks)
        val report =
            PrintJobReport(
                kstepVersion = cliVersion(),
                verdict = verdict,
                limits = command.limits,
                files =
                    linkedMapOf(
                        JobFiles.SCRIPT to scriptHash,
                        JobFiles.MODEL to sha256Of(part.stl),
                        JobFiles.PROFILE to profile.sha256,
                        JobFiles.GCODE to gcode.sha256,
                        JobFiles.LOG to sha256Of(result.log.toByteArray(Charsets.UTF_8)),
                    ),
                inputs = inputs,
                slicer =
                    SlicerInfo(program.fileName.toString(), programHash, SLICER_ARGUMENTS, result.exitCode),
                generator = gcode.generator,
                checks = checks,
            )
        createNew(folder.resolve(JobFiles.REPORT), printJobReportJson(report).toByteArray(Charsets.UTF_8))
        requireExactly(folder, JobFiles.PREPARED)
        // Never REPLACE_EXISTING: a folder that appeared meanwhile stays.
        Files.move(folder, target)
        staging = null

        outLine(
            "Print job prepared: ${printableReport(target.fileName.toString(), keepBreaks = false)} " +
                "(verdict ${verdict.id})",
        )
        for (check in checks) outLine(checkLine(check))
        outLine(PRINT_JOB_NOTICE)
        return verdict.exitCode
    }

    private fun createNew(
        file: Path,
        bytes: ByteArray,
    ) {
        AtomicFileWriter.write(file, bytes, replaceExisting = false, createParentDirectories = false)
    }

    private fun requireExactly(
        folder: Path,
        names: Set<String>,
    ) {
        val found = Files.list(folder).use { stream -> stream.map { it.fileName.toString() }.toList().toSet() }
        if (found != names) {
            throw PrintJobException(PrintJobCodes.OUTPUT, "unexpected files appeared in the job folder")
        }
    }

    private fun unchanged(
        file: Path,
        bytes: ByteArray,
    ): Boolean =
        Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) &&
            Files.size(file) == bytes.size.toLong() &&
            sha256Of(file, bytes.size.toLong(), PrintJobCodes.SLICER_RUN) == sha256Of(bytes)

    private fun readScriptBytes(
        script: File,
        shownPath: String,
    ): ByteArray {
        if (!script.isFile) throw noPart("'${shown(shownPath)}' is not a readable script file")
        val bytes = script.inputStream().use { it.readNBytes(MAX_SCRIPT_BYTES + 1) }
        if (bytes.size > MAX_SCRIPT_BYTES) throw noPart("the script is larger than $MAX_SCRIPT_BYTES bytes")
        return bytes
    }

    /** The files the script read, with their hashes; a values file is never hashed and never named (ADR-0205). */
    private fun inputsOf(
        script: File,
        dependencies: List<String>,
    ): List<Pair<String, String>> {
        if (dependencies.isEmpty()) return emptyList()
        val base =
            script
                .toPath()
                .toAbsolutePath()
                .parent
                .toRealPath()
        val resolved =
            dependencies.map { relative ->
                val path = (InputPathRules.resolve(base, relative) as? InputPathRules.Resolution.Ok)?.absolute
                val name = reportInputPath(relative)
                if (path == null || name == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw noPart("input file '${shown(relative)}' is missing or cannot be recorded")
                }
                name to path
            }
        if (resolved.any { isValuesFile(it.second, StandardValueFiles.NONE) }) {
            throw PrintJobException(PrintJobCodes.WITHHELD, "a values file must not be an input file of the script")
        }
        return resolved.map { (name, path) -> name to sha256Of(path, MAX_INPUT_BYTES, PrintJobCodes.PART) }
    }
}

private const val MAX_PROGRAM_BYTES = 1L shl 30
private const val MAX_INPUT_BYTES = 1L shl 30

/** [PrintJobPreparer.prepare], guarded against a script that ends the process and against Ctrl-C. */
internal fun runPrintJobPrepareGuarded(command: CliCommand.PrintJobPrepare): Int {
    val preparer = PrintJobPreparer()
    return guardAgainstScriptExit({
        // The slicer must end here: this hook halts and could overtake the supervisor's own hook.
        preparer.abort()
        errLine("kstep $PREPARE: the process was ended before the job was finished; no job folder was written")
    }) { preparer.prepare(command) }
}
