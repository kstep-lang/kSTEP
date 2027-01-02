package dev.kstep.cli

import dev.kstep.preview.RenderFormat
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.script.ScriptExportFormat
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Entry point of the export subprocess of kstep-desktop (ADR-0057). Not a user command: only the desktop's export
 * runner starts this class, as a separate JVM, through [ImportWorkerSupervisor]. A script is only ever evaluated in
 * that subprocess, never in the desktop's JVM.
 *
 * It accepts exactly these argument shapes and nothing else (strict whitelist, [parse]):
 * `<script> --format glb|stl|3mf|step|dxf|svg|drawing|drawing-pdf|drawing-dxf|drawing-png --out <path> --output json`, optionally followed by
 * `--section-view <spec>` (`step` only, [SectionViewArg], ADR-0156), then optionally `--measure` (`step` only, ADR-0188, sent by the MCP script runner), `--parameters-file <path>` and `--part-report` (both `step` only, ADR-0193, sent by the MCP script runner) and then by one final `--validate`
 * (the model check, ADR-0133; not allowed with `dxf`/`svg`, ADR-0137). `drawing`, `drawing-pdf`, `drawing-dxf` and `drawing-png` (ADR-0168, ADR-0169, ADR-0173, ADR-0181; not the sketch `dxf`) take instead only the
 * optional `--projection first|third`, `--views a,b` and `--isometric`. Any other flag, order or count ends with [USAGE_EXIT_CODE]. The mesh formats run `kstep render` (which already fails closed for STL/3MF, ADR-0049), STEP runs
 * `kstep export`.
 *
 * The orphan watchdog is armed with [EXPORT_TIMEOUT_MILLIS] plus the grace period and deliberately ignores
 * [ImportWatchdog.resolveTimeoutMillis]: that value can only be lowered from the 60 s default, so using it would let
 * the worker halt itself at 70 s in the middle of a legitimate 120 s export.
 */
object DesktopExportWorker {
    const val MAIN_CLASS: String = "dev.kstep.cli.DesktopExportWorker"

    /** Exit code for arguments that are not one of the whitelisted forms. */
    const val USAGE_EXIT_CODE: Int = 2

    /** The wall-clock limit of one export: the single source for the desktop's supervisor and this worker's watchdog. */
    const val EXPORT_TIMEOUT_MILLIS: Long = 120_000L

    /** The time after which an orphaned export worker halts itself. */
    const val ORPHAN_ARM_MILLIS: Long = EXPORT_TIMEOUT_MILLIS + ImportWorkerLaunch.ORPHAN_GRACE_MILLIS

    private const val BASE_ARG_COUNT = 7
    private const val VALIDATE_FLAG = "--validate"
    private const val MEASURE_FLAG = "--measure"
    private const val PART_REPORT_FLAG = "--part-report"

    @JvmStatic
    fun main(encodedArgs: Array<String>) {
        val args = WorkerArguments.decode(encodedArgs) ?: exitProcess(USAGE_EXIT_CODE)
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val command = parse(args.toList())
        if (command == null) {
            errLine("kstep desktop export worker: invalid arguments")
            exitProcess(USAGE_EXIT_CODE)
        }
        ImportWatchdog(ORPHAN_ARM_MILLIS) { Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE) }.start()
        when (command) {
            is CliCommand.Export -> runExport(withParameters(command))
            is CliCommand.Render -> runRender(command, includeParts = false)
            is CliCommand.ExportSketch -> runExportSketch(command)
            is CliCommand.ExportDrawing -> runExportDrawing(command)
            else -> exitProcess(USAGE_EXIT_CODE)
        }
    }

    /** Reads the file of `--parameters-file` (ADR-0193) into [CliCommand.Export.parameters]; ends the worker if unusable. */
    private fun withParameters(command: CliCommand.Export): CliCommand.Export {
        val file = command.parametersFile ?: return command
        val values = ParameterFile.read(Path.of(file))
        if (values == null) {
            errLine("kstep desktop export worker: unusable parameters file")
            exitProcess(USAGE_EXIT_CODE)
        }
        return command.copy(parameters = values)
    }

    /**
     * The whitelist: exactly `<script> --format <f> --out <path> --output json` with `<f>` one of `glb`, `stl`, `3mf`,
     * `step`, `dxf`, `svg` (the last two never with `--validate`); `null` for everything else. Pure, so it is tested without starting a process.
     */
    internal fun parse(args: List<String>): CliCommand? {
        // the only optional part: exactly one `--validate`, and only as the very last argument
        val validate = args.size > BASE_ARG_COUNT && args.last() == VALIDATE_FLAG
        val rest = args.drop(BASE_ARG_COUNT).dropLast(if (validate) 1 else 0)
        if (args.size < BASE_ARG_COUNT) return null
        if (args[2] == "drawing" ||
            args[2] == "drawing-pdf" ||
            args[2] == "drawing-dxf" ||
            args[2] == "drawing-png"
        ) {
            return parseDrawing(args)
        }
        // fixed order: [--section-view <spec>] [--measure] [--parameters-file <path>] [--part-report] (then the one
        // final --validate, taken off above)
        var position = 0
        var sectionView: SectionViewRequest? = null
        if (rest.getOrNull(position) == SectionViewArg.FLAG) {
            val spec = rest.getOrNull(position + 1) ?: return null
            sectionView = SectionViewArg.parse(spec) ?: return null
            position += 2
        }
        val measure = rest.getOrNull(position) == MEASURE_FLAG
        if (measure) position += 1
        var parametersFile: String? = null
        if (rest.getOrNull(position) == ParameterFile.FLAG) {
            val path = rest.getOrNull(position + 1) ?: return null
            if (path.isBlank() || path.startsWith("-") || path.any { it.isISOControl() }) return null
            parametersFile = path
            position += 2
        }
        val partReport = rest.getOrNull(position) == PART_REPORT_FLAG
        if (partReport) position += 1
        if (position != rest.size) return null
        val (script, formatFlag, format, outFlag, out, outputFlag, json) = args.take(BASE_ARG_COUNT)
        if (formatFlag != "--format" || outFlag != "--out" || outputFlag != "--output" || json != "json") return null
        if (script.isBlank() || script.startsWith("-") || out.isBlank() || out.startsWith("-")) return null
        if (script.any { it.isISOControl() } || out.any { it.isISOControl() }) return null
        val stepOnly = sectionView != null || measure || parametersFile != null || partReport
        if (stepOnly && format != "step") return null
        if (format == "dxf" || format == "svg") {
            if (validate) return null
            return CliCommand.ExportSketch(
                scriptPath = script,
                outPath = out,
                format = if (format == "dxf") ScriptExportFormat.DXF else ScriptExportFormat.SVG,
            )
        }
        if (format == "step") {
            return CliCommand.Export(
                scriptPath = script,
                outPath = out,
                jsonOutput = true,
                validate = validate,
                requireGeometry = false,
                sectionView = sectionView,
                measure = measure,
                parametersFile = parametersFile,
                partReport = partReport,
            )
        }
        val renderFormat =
            when (format) {
                "glb" -> RenderFormat.GLB
                "stl" -> RenderFormat.STL
                "3mf" -> RenderFormat.THREE_MF
                else -> return null
            }
        return CliCommand.Render(
            scriptPath = script,
            format = renderFormat,
            outPath = out,
            width = DEFAULT_WIDTH,
            height = DEFAULT_HEIGHT,
            withStep = false,
            requireGeometry = true,
            jsonOutput = true,
            toleranceMm = null,
            requireWatertight = false,
            validate = validate,
        )
    }

    /**
     * `drawing` (ADR-0168): the base arguments, then only the drawing flags of [parseDrawingOptions] (no `--validate`,
     * no `--section-view`; the desktop sends none, the MCP tool may send projection, views, isometric, sheet, orientation and scale (ADR-0170)).
     */
    private fun parseDrawing(args: List<String>): CliCommand? {
        val (script, formatFlag, formatId, outFlag, out, outputFlag, json) = args.take(BASE_ARG_COUNT)
        if (formatFlag != "--format" || outFlag != "--out" || outputFlag != "--output" || json != "json") return null
        if (script.isBlank() || script.startsWith("-") || out.isBlank() || out.startsWith("-")) return null
        if (script.any { it.isISOControl() } || out.any { it.isISOControl() }) return null
        val format =
            when (formatId) {
                "drawing-pdf" -> DrawingFormat.PDF
                "drawing-dxf" -> DrawingFormat.DXF
                "drawing-png" -> DrawingFormat.PNG
                else -> DrawingFormat.SVG
            }
        // `--png-width n` (ADR-0181) is cut out before the strict shared parser and is only valid with `drawing-png`.
        var tail = args.drop(BASE_ARG_COUNT)
        var pngWidth: Int? = null
        val widthAt = tail.indexOf(PNG_WIDTH_FLAG)
        if (widthAt >= 0) {
            if (format != DrawingFormat.PNG || tail.count { it == PNG_WIDTH_FLAG } > 1) return null
            pngWidth = parsePngWidth(tail.getOrNull(widthAt + 1)) ?: return null
            tail = tail.filterIndexed { idx, _ -> idx != widthAt && idx != widthAt + 1 }
        }
        val options = parseDrawingOptions(tail) ?: return null
        return CliCommand.ExportDrawing(
            script,
            out,
            options.projection,
            options.views,
            options.isometric,
            format,
            options.sheet,
            options.scale,
            options.titleBlock,
            options.dimensions,
            options.sections,
            options.centerlines,
            pngWidth,
            options.partsList,
        )
    }

    private const val DEFAULT_WIDTH = 1024
    private const val DEFAULT_HEIGHT = 768
}

private operator fun <T> List<T>.component6(): T = this[5]

private operator fun <T> List<T>.component7(): T = this[6]
