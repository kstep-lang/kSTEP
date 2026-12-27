package dev.kstep.cli

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.kinematics.KStepMachineCodes
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.ScrewDriveAxis
import dev.kstep.shape.kinematics.ScrewDriveException
import dev.kstep.shape.kinematics.ScrewDrives
import dev.kstep.shape.kinematics.TravelException
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

// `kstep klipper-config <script.kstep.kts> --out <file.cfg>` (ADR-0220, experimental): a configuration template for
// the driven screw axes of the script's mechanisms. It writes a file and talks to no device.

private const val COMMAND = "klipper-config"
private const val OUT = "--out"
private const val EXTENSION = ".cfg"
private const val WHAT = "Klipper template"
private const val EXISTS = "the $WHAT file already exists; it is never replaced"
private const val FAILED = 1

// `klipper-config <script> --out <file.cfg>`
internal fun resolveKlipperConfigCommand(rest: List<String>): CliCommand {
    var scriptPath: String? = null
    var outPath: String? = null
    var i = 0
    while (i < rest.size) {
        when (val arg = rest[i]) {
            OUT -> {
                if (outPath != null) return givenTwice(COMMAND, OUT)
                val text = rest.getOrNull(i + 1) ?: return missingValue(COMMAND, OUT)
                if (!text.endsWith(EXTENSION, ignoreCase = true)) return invalidValue(COMMAND, OUT, text)
                outPath = text
                i += 2
            }
            else -> {
                if (arg.startsWith("-")) return unknownOption(COMMAND, arg)
                if (scriptPath != null) return unexpectedArgument(COMMAND, arg)
                scriptPath = arg
                i += 1
            }
        }
    }
    val script = scriptPath ?: return missingArg(COMMAND, "<script.kstep.kts>")
    val out = outPath ?: return missingArg(COMMAND, "$OUT <file.cfg>")
    return CliCommand.KlipperConfig(script, out)
}

/** [runKlipperConfig], guarded against a script that ends the process itself, see [guardAgainstScriptExit]. */
internal fun runKlipperConfigGuarded(command: CliCommand.KlipperConfig): Int =
    guardAgainstScriptExit({
        errLine("kstep $COMMAND: the process was ended before the template was finished; no file was written")
    }) { runKlipperConfig(command) }

/** 0 template written, 1 error with nothing written. */
internal fun runKlipperConfig(command: CliCommand.KlipperConfig): Int =
    try {
        writeTemplate(command)
    } catch (e: OutputFileException) {
        failed("${KStepMachineCodes.OUTPUT}: ${e.message.orEmpty()}")
    }

/** The axes of [model]; refused for a run with withheld values, before anything is derived from it. */
internal fun klipperAxes(model: KStepModel): List<ScrewDriveAxis> {
    if (model.display.withholds) {
        throw ScrewDriveException(
            KStepMachineCodes.WITHHELD,
            "the script read withheld values; no template is written with them",
        )
    }
    return ScrewDrives.of(model.mechanisms)
}

private fun failed(problem: String): Int {
    errLine(printableReport("kstep $COMMAND: ${withoutPaths(problem)}"))
    return FAILED
}

private fun writeTemplate(command: CliCommand.KlipperConfig): Int {
    val script = File(command.scriptPath)
    if (!script.isFile) return failed("'${shown(command.scriptPath)}' is not a readable script file")
    val scriptPath = script.toPath().toAbsolutePath().normalize()
    val target = OutputFile.target(command.outPath, WHAT)
    // Before anything runs: an input or an existing file is refused at once.
    OutputFile.check(target, listOf(scriptPath), WHAT)
    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw OutputFileException(EXISTS)

    val recorded = KStepScriptHost.evalRecording(script)
    val outcome = recorded.outcome
    if (outcome !is KStepScriptOutcome.Success) return failed(bomScriptFailure(outcome).cliText)
    val model = outcome.model
    val template =
        try {
            klipperTemplate(klipperAxes(model))
        } catch (e: ScrewDriveException) {
            return failed("${e.code}: ${model.display.clean(e.message.orEmpty())}")
        } catch (e: TravelException) {
            return failed("${e.code}: ${model.display.clean(e.message.orEmpty())}")
        } catch (e: KinematicsException) {
            return failed("${e.code}: ${model.display.clean(e.message.orEmpty())}")
        } finally {
            closeShapes(model)
        }
    val folder = scriptPath.parent
    write(target, template.text, listOf(scriptPath) + recorded.dependencies.map { folder.resolve(it) })
    outLine(
        "Klipper template written: ${printableReport(target.fileName.toString(), keepBreaks = false)} " +
            "(${template.openEntries} open entries). Not tested on a machine; a person must check it before use.",
    )
    return 0
}

/** Atomic and never over an existing file, also over one the script has created in the meantime. */
private fun write(
    target: Path,
    text: String,
    protected: List<Path>,
) {
    OutputFile.check(target, protected, WHAT)
    try {
        AtomicFileWriter.writeString(target, text, replaceExisting = false, createParentDirectories = false)
    } catch (_: FileAlreadyExistsException) {
        throw OutputFileException(EXISTS)
    } catch (e: IOException) {
        throw OutputFileException("the $WHAT file was not written (${e::class.simpleName})")
    }
}
