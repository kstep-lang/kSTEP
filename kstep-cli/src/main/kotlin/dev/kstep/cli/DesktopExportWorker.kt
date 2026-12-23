package dev.kstep.cli

import dev.kstep.preview.RenderFormat
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.script.ScriptExportFormat
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlin.system.exitProcess

/**
 * Entry point of the export subprocess of kstep-desktop (ADR-0057). Not a user command: only the desktop's export
 * runner starts this class, as a separate JVM, through [ImportWorkerSupervisor]. A script is only ever evaluated in
 * that subprocess, never in the desktop's JVM.
 *
 * It accepts exactly these argument shapes and nothing else (strict whitelist, [parse]):
 * `<script> --format glb|stl|3mf|step|dxf|svg|drawing|drawing-pdf|drawing-dxf --out <path> --output json`, optionally followed by
 * `--section-view <spec>` (`step` only, [SectionViewArg], ADR-0156) and then by one final `--validate`
 * (the model check, ADR-0133; not allowed with `dxf`/`svg`, ADR-0137). `drawing`, `drawing-pdf` and `drawing-dxf` (ADR-0168, ADR-0169, ADR-0173; not the sketch `dxf`) take instead only the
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

    @JvmStatic
    fun main(args: Array<String>) {
        // Same reason as in MainKt.main: kotlin-logging's start-up banner would go to stdout.
        KotlinLoggingConfiguration.logStartupMessage = false
        val command = parse(args.toList())
        if (command == null) {
            errLine("kstep desktop export worker: invalid arguments")
            exitProcess(USAGE_EXIT_CODE)
        }
        ImportWatchdog(ORPHAN_ARM_MILLIS) { Runtime.getRuntime().halt(ImportWorkerLaunch.ORPHAN_EXIT_CODE) }.start()
        when (command) {
            is CliCommand.Export -> runExport(command)
            is CliCommand.Render -> runRender(command, includeParts = false)
            is CliCommand.ExportSketch -> runExportSketch(command)
            is CliCommand.ExportDrawing -> runExportDrawing(command)
            else -> exitProcess(USAGE_EXIT_CODE)
        }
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
        if (args[2] == "drawing" || args[2] == "drawing-pdf" || args[2] == "drawing-dxf") return parseDrawing(args)
        val sectionView =
            when {
                rest.isEmpty() -> null
                rest.size == 2 && rest[0] == SectionViewArg.FLAG -> SectionViewArg.parse(rest[1]) ?: return null
                else -> return null
            }
        val (script, formatFlag, format, outFlag, out, outputFlag, json) = args.take(BASE_ARG_COUNT)
        if (formatFlag != "--format" || outFlag != "--out" || outputFlag != "--output" || json != "json") return null
        if (script.isBlank() || script.startsWith("-") || out.isBlank() || out.startsWith("-")) return null
        if (script.any { it.isISOControl() } || out.any { it.isISOControl() }) return null
        if (sectionView != null && format != "step") return null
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
                else -> DrawingFormat.SVG
            }
        val options = parseDrawingOptions(args.drop(BASE_ARG_COUNT)) ?: return null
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
        )
    }

    private const val DEFAULT_WIDTH = 1024
    private const val DEFAULT_HEIGHT = 768
}

private operator fun <T> List<T>.component6(): T = this[5]

private operator fun <T> List<T>.component7(): T = this[6]
