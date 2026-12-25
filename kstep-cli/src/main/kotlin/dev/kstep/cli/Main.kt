package dev.kstep.cli

import dev.kstep.asciidoc.OnErrorPolicy
import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.mcp.McpCapabilities
import dev.kstep.mcp.runStdioServerWith
import dev.kstep.preview.RenderFormat
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.ScriptExportFormat
import dev.kstep.script.SketchFailure
import dev.kstep.script.passedText
import dev.kstep.shape.SectionViewException
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.nio.file.Path
import kotlin.system.exitProcess

// Deliberately plain outLine/errLine (CliOutput.kt), not kotlin-logging (kSTEP M2 Welle 2 scope decision): this is a
// CLI's own stdout output -- the thing the user invoked the tool to see -- not diagnostic
// logging. That reasoning now also covers `kstep export`'s own result rendering (M2 Welle 6):
// both the human-readable text and the `--output json` document are the command's actual
// output, not a log line, and stay plain outLine for the same reason USAGE_TEXT does. See
// kstep-mcp for this project's actual kotlin-logging usage, and kstep-script's KStepScriptHost
// for the one place *this* wave does log diagnostically (an unexpected host-level failure).
const val USAGE_TEXT: String =
    """kSTEP CLI

Usage:
  kstep mcp [--allow-scripts] [--allow-pmi-read] [--allow-drawing] [--allow-measure] [--allow-render]
                                            Start the kSTEP MCP server over stdio; --allow-scripts adds the
                                            run_script tool (runs *.kstep.kts files from the working folder),
                                            --allow-pmi-read the read_pmi tool (reads the PMI of STEP files there),
                                            --allow-drawing the drawing tool (runs scripts as local code),
                                            --allow-measure the measure tool (reads a STEP file, runs no code),
                                            --allow-render the render tool (runs scripts as local code)
  kstep export <script.kstep.kts> [opts]   Export a *.kstep.kts script to a STEP Part 21 file
      --out <file.step>                    Output path (default: derived from the script name)
      --output json                        Emit the result as a JSON document instead of text
      --validate                           Run model-level validation (USEDIN/INVERSE/UNIQUE, acyclic
                                            assemblies); exit 1 on violations, nothing is written
      --measure                            Report volume, area, bounding box, centroid and validity of every
                                            shape(...) (mm, mm2, mm3; needs OCCT; not with --target)
      --require-geometry                   Fail (exit 1), writing nothing, unless the script's geometry
                                            is merged into the file
                                            (sketches, one or several, optionally with shape(...)/root(...), are
                                            written as wireframe products; sketch-only scripts need no OCCT)
      --target <step|glb|stl|3mf|dxf|svg|name> Write a target declared in the script's export { } block (the
                                            format or the exact declared file name; repeatable, at most 6;
                                            dxf/svg draw the registered sketches, millimetres)
      --all-targets                        Write every declared target (not with --target or --out)
      --out-dir <dir>                      Folder for declared targets, must exist (default: the script's folder)
      --force                              Replace existing target files (never a link or a non-regular file)
      --tolerance <mm>                     Declared stl/3mf targets only: absolute chordal deviation
                                            Declared targets are checked and produced first; then each file is
                                            written atomically. Exit 1 on any error.
  kstep render <script.kstep.kts> [opts]   Render a headless SVG/PNG/text/glTF preview, or export STL/3MF
      -f, --format <auto|svg|png|text|glb|stl|3mf>
                                            Container (default: auto); "gltf" is an alias for "glb"
                                            (binary glTF 2.0); stl = binary STL, 3mf = 3MF, both in mm
                                            and geometry-only (no geometry = exit 1, no file)
      -o, --out <file>                     Output path (default: derived from the script name)
      -w, --width <px>                     Image width, 16..4096 (default: 1024) -- ignored for glb/stl/3mf
          --height <px>                    Image height, 16..4096 (default: 768) -- ignored for glb/stl/3mf
          --with-step                      Include the Part-21 text in the preview (svg/png/text)
          --require-geometry               Fail (exit 1) instead of silently falling back to text
          --tolerance <mm>                 stl/3mf only: absolute chordal deviation (default: automatic;
                                            never finer than bounding-box diagonal / 2000)
          --require-watertight             stl/3mf only: fail (exit 1), writing nothing, if a part mesh is
                                            not closed and consistently oriented
          --validate                       Run model-level validation (USEDIN/INVERSE/UNIQUE, acyclic
                                            assemblies); exit 1 on violations, nothing is written
          --output json                    Emit the result as a JSON document instead of text
  kstep import <file.step> [opts]          Read a STEP file (kSTEP, OCCT, FreeCAD, ...) and report
                                            its product structure and per-part geometry
      --output json                        Emit the result as a JSON document instead of text
      --validate                           Also validate the AP242 V1 entities (exit 1 on findings
                                            or when no verdict is available)
      --render <out.svg|out.png|out.glb>   Additionally render the imported geometry (format from
                                            the extension; nothing is ever written implicitly)
      -w, --width <px> / --height <px>     Image size for --render (svg/png), 16..4096
  kstep asciidoc [opts]                    Pre-render kstep blocks/macros in AsciiDoc files
      --input <file.adoc>                  Single-file mode (requires --output)
      --output <file.adoc>                 Output path for --input
      --input-dir <dir>                    Directory mode (requires --output-dir); mirrors the
                                            tree, copying non-.adoc files unchanged
      --output-dir <dir>                   Output root for --input-dir
      -f, --format <svg|png>               Default image format (default: svg), per-block
                                            overridable via a block/macro attribute
      -w, --width <px>                     Default image width, 16..4096 (default: 1024)
          --height <px>                    Default image height, 16..4096 (default: 768)
          --require-geometry               Fail instead of embedding a geometry-unavailable card
          --on-error <fail|card>           Invalid script: abort (default) or embed an error card
          --validate                       Run model-level validation (USEDIN/INVERSE/UNIQUE, acyclic
                                            assemblies) on every kstep block before rendering; any
                                            violation aborts the run (exit 1), nothing is written
  kstep convert <file|dir> --to okf|kts [opts] Convert between a script and a Markdown note
      --to okf                             Wrap a *.kstep.kts script as a note (front matter title/tags,
                                            one ```kstep block)
      --to kts                             Extract every ```kstep block of a *.md note as *.kstep.kts files
      --out <dir>                          Target folder, must exist (default: the input file's folder)
      --force                              Replace existing target files (never a link or a non-regular file)
      --recursive                          Also convert sub-folders (depth 8, no links, hidden folders skipped)
      --output json                        Print one JSON document instead of text
      --title <text>                       Note title (--to okf only, not with a folder; a value starting
                                            with -- is taken as the value)
      --tag <tag>                          Extra note tag, repeatable (--to okf only; "kstep" is always set)
                                            A folder converts every matching file in it (one level unless --recursive, no links).
                                            Never runs a script. Exit 1 on any error; nothing is written then.
  kstep drawing <script.kstep.kts|file.step> --out <file.svg|file.pdf|file.dxf|file.png> [opts]
                                            Derive a 2D drawing (SVG, vector PDF, DXF R12 or greyscale PNG by the --out extension; millimetres,
                                            scale 1:1 by default, PDF page = drawing size, no text) from the script's
                                            shape or assembly, or from a STEP file (.step/.stp, read in a supervised
                                            worker): orthographic views with hidden lines (dashed), not the sketch
                                            drawing of export { svg(...) }; needs OpenCascade
      --projection <first|third|1|3>       ISO 5456-2 method (default: the script's drawing { } block, else first)
      --views <front,top,side,isometric>   Views, at most 4 (default: the script's block, else front,top,side)
      --isometric                          Add the isometric view to the views
      --sheet <A4|A3|A2|A1|A0>             Draw on an ISO sheet with a frame (default: the script's block, else no sheet);
                                            the largest standard scale that fits is chosen unless --scale is given
      --orientation <landscape|portrait>   Sheet orientation (default landscape; only with --sheet)
      --scale <auto|1:2|2:1|...>           ISO 5455 scale: 50:1 20:1 10:1 5:1 2:1 1:1 1:2 1:5 1:10 1:20 1:50 1:100
                                            1:200 1:500 1:1000 1:2000 1:5000 1:10000, or auto (default 1:1, auto with a
                                            sheet); a drawing that does not fit the sheet is an error, never clipped
      --title-block                        Draw a title block (lower right of the frame; needs --sheet, else ignored with
                                            a warning); scale, sheet number, unit and projection symbol are automatic
      --title <text>                       Title block fields (each at most once, 1 to 120 characters, implies
      --drawing-number <text>               --title-block): title, drawing number, legal owner, creator, approver,
      --owner <text> --creator <text>       date (free text; exactly "today" = the current date, YYYY-MM-DD), revision, document type. Non-ASCII text
      --approver <text> --date <text>       on Windows depends on the console code page. A title block given here
      --revision <text>                     replaces the script's titleBlock { } as a whole
      --document-type <text>
      --dimensions overall                 Add the overall width and height of every view as dimensions (extension
                                            lines, arrows, true model size in mm; default off, then the output is
                                            unchanged); the space is reserved, so the scale may shrink or the drawing
                                            may not fit. Only "overall" is available
      --png-width <px>                     Pixel width of a .png output, 800..8000 (default 3600); the height follows the
                                            drawing's aspect ratio. Only with a .png --out
      --centerlines                        Add centre lines (long-dash-dot, ADR-0180) along every hole, shaft, cone and
                                            sphere axis where it lies in the view plane, and a centre mark where it is
                                            seen end-on; default off, then the output is unchanged. Isometric views get
                                            none; quarter-turn fillets never do
      --section <A:y=12.5>                 One full section (ADR-0176); may be repeated, up to 4 sections (ADR-0178),
                                            each with its own name and plane, side by side below the other views.
                                            NAME:PLANE=OFFSET, NAME one capital letter,
                                            PLANE one of x|y|z|front|top|side (front is y, top is z, side is x), OFFSET
                                            in model mm. The material on the viewer's side is removed, the cut faces are
                                            hatched and the view is drawn below the others, labelled A-A; the cutting
                                            plane appears in a top/front/side view that must be among the views. Needs
                                            the plane to cut the part; at most 64 placed instances
      --output json                        Emit the result as a JSON document instead of text
                                            Exit 1 on any error; --out must be a new or regular .svg, .pdf, .dxf or .png file.
  kstep desktop [<script.kstep.kts|note.md|folder>]
                                            Start the packaged kSTEP Desktop app (macOS) and open the path;
                                            exit 1 if the app is not found
  kstep --version                          Print the kSTEP version
  kstep help                                Show this message
"""

sealed interface CliCommand {
    data class StartMcpServer(
        /** `kstep mcp --allow-scripts`: offer the `run_script` tool (ADR-0133). */
        val allowScripts: Boolean = false,
        /** `kstep mcp --allow-pmi-read`: offer the `read_pmi` tool (ADR-0164 wave 6h). */
        val allowPmiRead: Boolean = false,
        /** `kstep mcp --allow-drawing`: offer the `drawing` tool (ADR-0168), which runs scripts as local code. */
        val allowDrawing: Boolean = false,
        /** `kstep mcp --allow-measure`: offer the `measure` tool, which reads a STEP file and runs no script (ADR-0188). */
        val allowMeasure: Boolean = false,
        /** `kstep mcp --allow-render`: offer the `render` tool, which runs scripts as local code (ADR-0188). */
        val allowRender: Boolean = false,
    ) : CliCommand

    data class Export(
        val scriptPath: String,
        val outPath: String?,
        val jsonOutput: Boolean,
        val validate: Boolean = false,
        val requireGeometry: Boolean = false,
        /** Added as a saved view to the written file (ADR-0156). Only the desktop export worker sets it. */
        val sectionView: SectionViewRequest? = null,
        /** `kstep export --measure`: report volume, area, bounding box, centroid and validity of every shape (ADR-0188). */
        val measure: Boolean = false,
    ) : CliCommand

    /**
     * DXF/SVG of the registered sketches into one file (ADR-0137). Only the desktop export worker produces it; the
     * public CLI never does (it uses `export --target`, ADR-0136).
     */
    data class ExportSketch(
        val scriptPath: String,
        val outPath: String,
        val format: ScriptExportFormat,
    ) : CliCommand

    /**
     * The 2D drawing views of a script as one SVG (ADR-0168). Only the desktop export worker produces it (the public
     * CLI uses [Drawing]); the report has the export form (`errorKind`, `command: export`).
     */
    data class ExportDrawing(
        val scriptPath: String,
        val outPath: String,
        val projection: dev.kstep.geometry.drawing.ProjectionMethod?,
        val views: List<dev.kstep.geometry.drawing.DrawingView>?,
        val addIsometric: Boolean,
        /** `drawing` is SVG, `drawing-pdf` is PDF (ADR-0169), `drawing-dxf` is DXF (ADR-0173), `drawing-png` is PNG (ADR-0181). */
        val format: dev.kstep.render.drawing.DrawingFormat = dev.kstep.render.drawing.DrawingFormat.SVG,
        /** Sheet format (ADR-0170); `null` = the script's block, then no sheet. */
        val sheet: dev.kstep.geometry.drawing.DrawingSheet? = null,
        /** Scale request (ADR-0170); `null` = the script's block, then 1:1 (auto with a sheet). */
        val scale: dev.kstep.geometry.drawing.ScaleChoice? = null,
        /** Title block (ADR-0171); `null` = the script's block, then none. Needs a sheet. */
        val titleBlock: dev.kstep.geometry.drawing.TitleBlock? = null,
        /** Automatic dimensions (ADR-0172); `null` = the script's block, then none. */
        val dimensions: dev.kstep.geometry.drawing.DrawingDimensions? = null,
        /** The full sections (ADR-0176, up to four since ADR-0178); empty = the script's block, then none. */
        val sections: List<dev.kstep.geometry.drawing.DrawingSection> = emptyList(),
        /** `--centerlines` (ADR-0180); `false` = the script's block, then none. */
        val centerlines: Boolean = false,
        /** `--png-width` (ADR-0181); only with PNG, `null` = 3600. */
        val pngWidth: Int? = null,
    ) : CliCommand

    /** `kstep export --target/--all-targets` (ADR-0065): writes the targets a script declares in `export { }`. */
    data class ExportTargets(
        val scriptPath: String,
        val selection: ExportTargetSelection,
        val outDir: String?,
        val force: Boolean,
        val jsonOutput: Boolean,
        val validate: Boolean = false,
        val requireGeometry: Boolean = false,
        val toleranceMm: Double? = null,
    ) : CliCommand

    data class Render(
        val scriptPath: String,
        val format: RenderFormat,
        val outPath: String?,
        val width: Int,
        val height: Int,
        val withStep: Boolean,
        val requireGeometry: Boolean,
        val jsonOutput: Boolean,
        val toleranceMm: Double? = null,
        val requireWatertight: Boolean = false,
        val validate: Boolean = false,
    ) : CliCommand

    /**
     * `kstep drawing <script|file.step> --out <file.svg|file.pdf|file.dxf>` (ADR-0166, ADR-0167): 2D views with hidden lines from the
     * script's shape or assembly, or from the placed geometry of a STEP file ([stepInput], by the `.step`/`.stp` ending).
     */
    data class Drawing(
        val inputPath: String,
        val outPath: String,
        /** `null` = the script's `drawing { }` block, then first angle. */
        val projection: dev.kstep.geometry.drawing.ProjectionMethod?,
        /** `null` = the script's `drawing { }` block, then front/top/side. */
        val views: List<dev.kstep.geometry.drawing.DrawingView>?,
        /** `--isometric`: add the isometric view to whatever views result from flag, block or default. */
        val addIsometric: Boolean,
        val jsonOutput: Boolean,
        /** The input is a STEP file (ending `.step` or `.stp`, any case), read in the supervised drawing worker. */
        val stepInput: Boolean = false,
        /** Decided by the `--out` extension (`.svg`, `.pdf`, `.dxf` or `.png`, ADR-0169, ADR-0173, ADR-0181). */
        val format: dev.kstep.render.drawing.DrawingFormat = dev.kstep.render.drawing.DrawingFormat.SVG,
        /** `--sheet`/`--orientation` (ADR-0170); `null` = the script's block, then no sheet. */
        val sheet: dev.kstep.geometry.drawing.DrawingSheet? = null,
        /** `--scale` (ADR-0170); `null` = the script's block, then 1:1 (auto with a sheet). */
        val scale: dev.kstep.geometry.drawing.ScaleChoice? = null,
        /** `--title` etc. (ADR-0171); `null` = the script's block, then none. Needs a sheet. */
        val titleBlock: dev.kstep.geometry.drawing.TitleBlock? = null,
        /** `--dimensions overall` (ADR-0172); `null` = the script's block, then none. */
        val dimensions: dev.kstep.geometry.drawing.DrawingDimensions? = null,
        /** `--section A:y=12.5`, repeatable up to four times (ADR-0176, ADR-0178); empty = the script's block, then none. */
        val sections: List<dev.kstep.geometry.drawing.DrawingSection> = emptyList(),
        /** `--centerlines` (ADR-0180); `false` = the script's block, then none. */
        val centerlines: Boolean = false,
        /** `--png-width` (ADR-0181); only with a `.png` output, `null` = 3600. */
        val pngWidth: Int? = null,
    ) : CliCommand

    data class Import(
        val path: String,
        val jsonOutput: Boolean,
        val validate: Boolean = false,
        val renderOut: String? = null,
        val width: Int = 1024,
        val height: Int = 768,
    ) : CliCommand

    data class Asciidoc(
        val mode: AsciidocMode,
        val format: RenderFormat,
        val width: Int,
        val height: Int,
        val requireGeometry: Boolean,
        val onError: OnErrorPolicy,
        val validate: Boolean = false,
    ) : CliCommand

    data class Convert(
        val inputPath: String,
        val target: ConvertTarget,
        val outDir: String?,
        val force: Boolean,
        val jsonOutput: Boolean = false,
        val title: String? = null,
        val tags: List<String> = emptyList(),
        val recursive: Boolean = false,
    ) : CliCommand

    /** `kstep desktop [path]` (ADR-0083): starts the packaged macOS app. */
    data class Desktop(
        val path: String?,
    ) : CliCommand

    data class ShowUsage(
        val exitCode: Int,
    ) : CliCommand

    data object ShowVersion : CliCommand
}

/** Which declared export targets `kstep export` writes (ADR-0065). */
sealed interface ExportTargetSelection {
    data object All : ExportTargetSelection

    /** One to six selectors, each a format id (`step`, `glb`, `stl`, `3mf`, `dxf`, `svg`) or an exact declared file name. */
    data class Named(
        val selectors: List<String>,
    ) : ExportTargetSelection
}

/** Direction of `kstep convert` (ADR-0060). */
enum class ConvertTarget { OKF, KTS }

/** Exactly one of two modes -- a sealed type makes "single-file XOR tree, never both, never
 *  neither" structurally impossible to get wrong, unlike four nullable Strings would. */
sealed interface AsciidocMode {
    data class SingleFile(
        val inputPath: String,
        val outputPath: String,
    ) : AsciidocMode

    data class Tree(
        val inputDir: String,
        val outputDir: String,
    ) : AsciidocMode
}

// Pure Array<String> -> CliCommand mapping, deliberately free of I/O/coroutines/exitProcess side
// effects, so it's directly testable from kstep-tests without forking a subprocess (see
// CliMainTest -- calling main() itself in-process is unsafe because its error path calls
// exitProcess, which would kill the whole test JVM).
fun resolveCommand(
    args: Array<String>,
    clock: java.time.Clock = java.time.Clock.systemDefaultZone(),
): CliCommand =
    when {
        args.isEmpty() -> CliCommand.ShowUsage(exitCode = 0)
        args[0] == "mcp" -> resolveMcpCommand(args.drop(1))
        args.size == 1 && (args[0] == "--version" || args[0] == "version") -> CliCommand.ShowVersion
        args.size == 1 && (args[0] == "help" || args[0] == "--help") -> CliCommand.ShowUsage(exitCode = 0)
        args[0] == "export" -> resolveExportCommand(args.drop(1))
        args[0] == "render" -> resolveRenderCommand(args.drop(1))
        args[0] == "drawing" -> resolveDrawingCommand(args.drop(1), clock)
        args[0] == "asciidoc" -> resolveAsciidocCommand(args.drop(1))
        args[0] == "import" -> resolveImportCommand(args.drop(1))
        args[0] == "convert" -> resolveConvertCommand(args.drop(1))
        args[0] == "desktop" -> resolveDesktopCommand(args.drop(1))
        else -> CliCommand.ShowUsage(exitCode = 1)
    }

// `kstep mcp` flags (ADR-0186 D2): each tool family has its own opt-in, order is free; a duplicate
// or unknown flag is a usage error (exit 1, the CLI convention).
private fun resolveMcpCommand(rest: List<String>): CliCommand {
    val known = setOf("--allow-scripts", "--allow-pmi-read", "--allow-drawing", "--allow-measure", "--allow-render")
    if (rest.any { it !in known } || rest.toSet().size != rest.size) return CliCommand.ShowUsage(exitCode = 1)
    return CliCommand.StartMcpServer(
        allowScripts = "--allow-scripts" in rest,
        allowPmiRead = "--allow-pmi-read" in rest,
        allowDrawing = "--allow-drawing" in rest,
        allowMeasure = "--allow-measure" in rest,
        allowRender = "--allow-render" in rest,
    )
}

// Small hand-rolled flag loop -- deliberately no argument-parsing library, matching this
// module's existing "a plain `when` is enough at this scope" stance (see resolveCommand
// above). Any malformed flag combination (no script path, `--out`/`--output` with no value, an
// unknown flag, an `--output` value other than "json", or more than one positional argument)
// resolves to ShowUsage(1), never a partially-filled CliCommand.Export.
private fun resolveExportCommand(rest: List<String>): CliCommand {
    var scriptPath: String? = null
    var outPath: String? = null
    var jsonOutput = false
    var validate = false
    var requireGeometry = false
    var measure = false
    val selectors = ArrayList<String>()
    var allTargets = false
    var outDir: String? = null
    var force = false
    var toleranceMm: Double? = null
    var toleranceSeen = false
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--require-geometry" -> {
                requireGeometry = true
                i += 1
            }
            "--out" -> {
                outPath = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--output" -> {
                val value = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                if (value != "json") return CliCommand.ShowUsage(1)
                jsonOutput = true
                i += 2
            }
            "--validate" -> {
                validate = true
                i += 1
            }
            "--measure" -> {
                measure = true
                i += 1
            }
            // The value of --target/--out-dir is taken verbatim, also when it starts with "--".
            "--target" -> {
                selectors += rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--all-targets" -> {
                allTargets = true
                i += 1
            }
            "--out-dir" -> {
                if (outDir != null) return CliCommand.ShowUsage(1)
                outDir = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--force" -> {
                force = true
                i += 1
            }
            "--tolerance" -> {
                toleranceMm = rest.getOrNull(i + 1)?.toDoubleOrNull() ?: return CliCommand.ShowUsage(1)
                toleranceSeen = true
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("--") || scriptPath != null) return CliCommand.ShowUsage(1)
                scriptPath = arg
                i += 1
            }
        }
    }
    val resolvedScriptPath = scriptPath ?: return CliCommand.ShowUsage(1)
    val targetsChosen = selectors.isNotEmpty() || allTargets
    if (!targetsChosen) {
        // The new flags only exist together with a target choice; alone they stay what they always were: unknown.
        if (outDir != null || force || toleranceSeen) return CliCommand.ShowUsage(1)
        return CliCommand.Export(
            scriptPath = resolvedScriptPath,
            outPath = outPath,
            jsonOutput = jsonOutput,
            validate = validate,
            requireGeometry = requireGeometry,
            measure = measure,
        )
    }
    if (measure) return CliCommand.ShowUsage(1)
    if (outPath != null || (allTargets && selectors.isNotEmpty())) return CliCommand.ShowUsage(1)
    if (selectors.size > MAX_EXPORT_TARGET_SELECTORS || selectors.toSet().size != selectors.size) {
        return CliCommand.ShowUsage(1)
    }
    return CliCommand.ExportTargets(
        scriptPath = resolvedScriptPath,
        selection = if (allTargets) ExportTargetSelection.All else ExportTargetSelection.Named(selectors.toList()),
        outDir = outDir,
        force = force,
        jsonOutput = jsonOutput,
        validate = validate,
        requireGeometry = requireGeometry,
        toleranceMm = toleranceMm,
    )
}

private const val MAX_EXPORT_TARGET_SELECTORS = 6

// `convert <file|dir> --to okf|kts [--out <dir>] [--force] [--recursive] [--output json] [--title <t>] [--tag <t>]...`; any malformed combination -> ShowUsage(1).
private fun resolveConvertCommand(rest: List<String>): CliCommand {
    var input: String? = null
    var target: ConvertTarget? = null
    var outDir: String? = null
    var force = false
    var jsonOutput = false
    var outputSeen = false
    var title: String? = null
    var recursive = false
    val tags = ArrayList<String>()
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--recursive" -> {
                if (recursive) return CliCommand.ShowUsage(1)
                recursive = true
                i += 1
            }
            "--output" -> {
                if (outputSeen || rest.getOrNull(i + 1) != "json") return CliCommand.ShowUsage(1)
                outputSeen = true
                jsonOutput = true
                i += 2
            }
            // The value of --title/--tag is taken verbatim, also when it starts with "--".
            "--title" -> {
                if (title != null) return CliCommand.ShowUsage(1)
                title = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--tag" -> {
                tags += rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--to" -> {
                if (target != null) return CliCommand.ShowUsage(1)
                target =
                    when (rest.getOrNull(i + 1)) {
                        "okf" -> ConvertTarget.OKF
                        "kts" -> ConvertTarget.KTS
                        else -> return CliCommand.ShowUsage(1)
                    }
                i += 2
            }
            "--out" -> {
                if (outDir != null) return CliCommand.ShowUsage(1)
                outDir = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--force" -> {
                force = true
                i += 1
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("--") || input != null) return CliCommand.ShowUsage(1)
                input = arg
                i += 1
            }
        }
    }
    val resolvedTarget = target ?: return CliCommand.ShowUsage(1)
    // Checked after the loop so that the order of the flags does not matter.
    if (resolvedTarget == ConvertTarget.KTS && (title != null || tags.isNotEmpty())) return CliCommand.ShowUsage(1)
    return CliCommand.Convert(
        inputPath = input ?: return CliCommand.ShowUsage(1),
        target = resolvedTarget,
        outDir = outDir,
        force = force,
        jsonOutput = jsonOutput,
        title = title,
        tags = tags,
        recursive = recursive,
    )
}

// `desktop [path]`: no options are guessed; a file whose name starts with "-" is passed as "./-x.md".
private fun resolveDesktopCommand(rest: List<String>): CliCommand =
    when {
        rest.isEmpty() -> CliCommand.Desktop(null)
        rest.size == 1 && !rest[0].startsWith("-") -> CliCommand.Desktop(rest[0])
        else -> CliCommand.ShowUsage(1)
    }

// `drawing <script> --out <file.svg|file.pdf|file.dxf|file.png> [--png-width 800..8000] [--projection first|third|1|3] [--views a,b,c] [--isometric]
// [--sheet A4..A0 [--orientation landscape|portrait]] [--scale auto|1:2|...] [--title-block] [--title T]
// [--drawing-number N] [--owner O] [--creator C] [--approver A] [--date D] [--revision R] [--document-type T]
// [--output json]`;
// each value flag at most once; any malformed combination -> ShowUsage(1).
private fun resolveDrawingCommand(
    rest: List<String>,
    clock: java.time.Clock,
): CliCommand {
    var scriptPath: String? = null
    var outPath: String? = null
    var projection: dev.kstep.geometry.drawing.ProjectionMethod? = null
    var views: List<dev.kstep.geometry.drawing.DrawingView>? = null
    var isometric = false
    var jsonOutput = false
    var sheetSize: dev.kstep.geometry.drawing.SheetSize? = null
    var orientation: dev.kstep.geometry.drawing.SheetOrientation? = null
    var scale: dev.kstep.geometry.drawing.ScaleChoice? = null
    val titleBlock = TitleBlockAccumulator(clock)
    var dimensions: dev.kstep.geometry.drawing.DrawingDimensions? = null
    val sections = ArrayList<dev.kstep.geometry.drawing.DrawingSection>()
    var centerlines = false
    var pngWidth: Int? = null
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--png-width" -> {
                if (pngWidth != null) return CliCommand.ShowUsage(1)
                pngWidth = parsePngWidth(rest.getOrNull(i + 1)) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--centerlines" -> {
                if (centerlines) return CliCommand.ShowUsage(1)
                centerlines = true
                i += 1
            }
            "--section" -> {
                sections +=
                    dev.kstep.geometry.drawing.DrawingSection
                        .parse(rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1))
                        ?: return CliCommand.ShowUsage(1)
                if (dev.kstep.geometry.drawing.DrawingSections
                        .validate(sections) != null
                ) {
                    return CliCommand.ShowUsage(1)
                }
                i += 2
            }
            in TitleBlockAccumulator.FLAG_TO_FIELD.keys -> {
                if (!titleBlock.accept(rest[i], rest.getOrNull(i + 1))) return CliCommand.ShowUsage(1)
                i += 2
            }
            TitleBlockAccumulator.BARE_FLAG -> {
                titleBlock.accept(TitleBlockAccumulator.BARE_FLAG, null)
                i += 1
            }
            "--dimensions" -> {
                if (dimensions != null) return CliCommand.ShowUsage(1)
                dimensions =
                    dev.kstep.geometry.drawing.DrawingDimensions
                        .parse(rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1))
                        ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--sheet" -> {
                if (sheetSize != null) return CliCommand.ShowUsage(1)
                sheetSize =
                    dev.kstep.geometry.drawing.SheetSize
                        .parse(rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1))
                        ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--orientation" -> {
                if (orientation != null) return CliCommand.ShowUsage(1)
                orientation =
                    dev.kstep.geometry.drawing.SheetOrientation
                        .parse(rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1))
                        ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--scale" -> {
                if (scale != null) return CliCommand.ShowUsage(1)
                scale =
                    dev.kstep.geometry.drawing.ScaleChoice
                        .parse(rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1))
                        ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "-o", "--out" -> {
                if (outPath != null) return CliCommand.ShowUsage(1)
                outPath = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--projection" -> {
                if (projection != null) return CliCommand.ShowUsage(1)
                projection =
                    when (rest.getOrNull(i + 1)?.lowercase()) {
                        "first", "1" -> dev.kstep.geometry.drawing.ProjectionMethod.FIRST_ANGLE
                        "third", "3" -> dev.kstep.geometry.drawing.ProjectionMethod.THIRD_ANGLE
                        else -> return CliCommand.ShowUsage(1)
                    }
                i += 2
            }
            "--views" -> {
                if (views != null) return CliCommand.ShowUsage(1)
                val value = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                val parsed =
                    value.split(',').map {
                        dev.kstep.geometry.drawing.DrawingView
                            .parse(it)
                            ?: return CliCommand.ShowUsage(1)
                    }
                if (parsed.isEmpty() ||
                    parsed.toSet().size != parsed.size ||
                    parsed.size > 4
                ) {
                    return CliCommand.ShowUsage(1)
                }
                views = parsed
                i += 2
            }
            "--isometric" -> {
                isometric = true
                i += 1
            }
            "--output" -> {
                if (rest.getOrNull(i + 1) != "json") return CliCommand.ShowUsage(1)
                jsonOutput = true
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("-") || scriptPath != null) return CliCommand.ShowUsage(1)
                scriptPath = arg
                i += 1
            }
        }
    }
    val script = scriptPath ?: return CliCommand.ShowUsage(1)
    val out = outPath ?: return CliCommand.ShowUsage(1)
    val format =
        dev.kstep.render.drawing.DrawingFormat
            .fromFileName(out) ?: return CliCommand.ShowUsage(1)
    if (pngWidth != null && format != dev.kstep.render.drawing.DrawingFormat.PNG) return CliCommand.ShowUsage(1)
    val stepInput = script.endsWith(".step", ignoreCase = true) || script.endsWith(".stp", ignoreCase = true)
    if (orientation != null && sheetSize == null) return CliCommand.ShowUsage(1)
    val sheet =
        sheetSize?.let {
            dev.kstep.geometry.drawing.DrawingSheet(
                it,
                orientation ?: dev.kstep.geometry.drawing.SheetOrientation.LANDSCAPE,
            )
        }
    val block =
        try {
            titleBlock.build()
        } catch (_: IllegalArgumentException) {
            return CliCommand.ShowUsage(1)
        }
    return CliCommand.Drawing(
        script,
        out,
        projection,
        views,
        isometric,
        jsonOutput,
        stepInput,
        format,
        sheet,
        scale,
        block,
        dimensions,
        sections,
        centerlines,
        pngWidth,
    )
}

/** `--png-width` value (ADR-0181): one to five digits and within the writer's range, else `null`. */
internal fun parsePngWidth(value: String?): Int? {
    if (value == null || !PNG_WIDTH_PATTERN.matches(value)) return null
    val n = value.toIntOrNull() ?: return null
    return n.takeIf {
        it in
            dev.kstep.render.RenderLimits.DRAWING_PNG_MIN_WIDTH..dev.kstep.render.RenderLimits.DRAWING_PNG_MAX_WIDTH
    }
}

private val PNG_WIDTH_PATTERN = Regex("[0-9]{1,5}")

private const val DEFAULT_RENDER_WIDTH = 1024
private const val DEFAULT_RENDER_HEIGHT = 768

// Same "any malformed combination -> ShowUsage(1), never a partially-filled command" discipline
// as resolveExportCommand above -- deliberately no argument-parsing library (see that function's
// KDoc). Numeric --width/--height values that fail to parse as Int also resolve to ShowUsage(1)
// here (range validation against RenderLimits happens later, in RenderCommand.kt, once a
// concrete Int is in hand) rather than throwing a NumberFormatException out of command
// resolution.
private fun resolveRenderCommand(rest: List<String>): CliCommand {
    var scriptPath: String? = null
    var format: RenderFormat = RenderFormat.AUTO
    var outPath: String? = null
    var width = DEFAULT_RENDER_WIDTH
    var height = DEFAULT_RENDER_HEIGHT
    var withStep = false
    var requireGeometry = false
    var jsonOutput = false
    var toleranceMm: Double? = null
    var requireWatertight = false
    var validate = false
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--validate" -> {
                validate = true
                i += 1
            }
            "--tolerance" -> {
                toleranceMm = rest.getOrNull(i + 1)?.toDoubleOrNull() ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--require-watertight" -> {
                requireWatertight = true
                i += 1
            }
            "-f", "--format" -> {
                val value = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                format = RenderFormat.parse(value) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "-o", "--out" -> {
                outPath = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "-w", "--width" -> {
                width = rest.getOrNull(i + 1)?.toIntOrNull() ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--height" -> {
                height = rest.getOrNull(i + 1)?.toIntOrNull() ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--with-step" -> {
                withStep = true
                i += 1
            }
            "--require-geometry" -> {
                requireGeometry = true
                i += 1
            }
            "--output" -> {
                val value = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                if (value != "json") return CliCommand.ShowUsage(1)
                jsonOutput = true
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("--") || scriptPath != null) return CliCommand.ShowUsage(1)
                scriptPath = arg
                i += 1
            }
        }
    }
    val resolvedScriptPath = scriptPath ?: return CliCommand.ShowUsage(1)
    return CliCommand.Render(
        scriptPath = resolvedScriptPath,
        format = format,
        outPath = outPath,
        width = width,
        height = height,
        withStep = withStep,
        requireGeometry = requireGeometry,
        jsonOutput = jsonOutput,
        toleranceMm = toleranceMm,
        requireWatertight = requireWatertight,
        validate = validate,
    )
}

// Same "any malformed combination -> ShowUsage(1), never a partially-filled command" discipline
// as resolveExportCommand/resolveRenderCommand above. Two mutually exclusive modes (single-file
// via --input/--output, or a whole tree via --input-dir/--output-dir) -- mixing them, giving
// neither, or giving one half of a pair without the other, all resolve to ShowUsage(1). This
// subcommand takes no positional argument at all (unlike export/render, whose script path IS
// positional) -- ANY bare argument is rejected, not silently accepted as a script path.
// --format is deliberately restricted to svg/png here (auto/text/glb/gltf are rejected, even
// though RenderFormat.parse itself recognizes them) -- see
// docs/adr/ADR-0019-kstep-asciidoc.adoc's Decision 3 on why an embeddable image format is the
// only sensible default container for this subcommand.
private fun resolveAsciidocCommand(rest: List<String>): CliCommand {
    var inputPath: String? = null
    var outputPath: String? = null
    var inputDir: String? = null
    var outputDir: String? = null
    var format: RenderFormat = RenderFormat.SVG
    var width = DEFAULT_RENDER_WIDTH
    var height = DEFAULT_RENDER_HEIGHT
    var requireGeometry = false
    var onError = OnErrorPolicy.FAIL
    var validate = false
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--validate" -> {
                validate = true
                i += 1
            }
            "--input" -> {
                inputPath = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--output" -> {
                outputPath = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--input-dir" -> {
                inputDir = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--output-dir" -> {
                outputDir = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "-f", "--format" -> {
                val value = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                format =
                    when (value.lowercase()) {
                        "svg" -> RenderFormat.SVG
                        "png" -> RenderFormat.PNG
                        else -> return CliCommand.ShowUsage(1)
                    }
                i += 2
            }
            "-w", "--width" -> {
                width = rest.getOrNull(i + 1)?.toIntOrNull() ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--height" -> {
                height = rest.getOrNull(i + 1)?.toIntOrNull() ?: return CliCommand.ShowUsage(1)
                i += 2
            }
            "--require-geometry" -> {
                requireGeometry = true
                i += 1
            }
            "--on-error" -> {
                val value = rest.getOrNull(i + 1) ?: return CliCommand.ShowUsage(1)
                onError =
                    when (value.lowercase()) {
                        "fail" -> OnErrorPolicy.FAIL
                        "card" -> OnErrorPolicy.CARD
                        else -> return CliCommand.ShowUsage(1)
                    }
                i += 2
            }
            else -> return CliCommand.ShowUsage(1)
        }
    }

    val mode =
        when {
            inputPath != null && inputDir != null -> return CliCommand.ShowUsage(1)
            inputPath != null -> {
                // --input pairs only with --output -- a stray --output-dir alongside it must be
                // rejected, not silently discarded (see this function's own KDoc: "mixing them,
                // giving neither, or giving one half of a pair without the other, all resolve to
                // ShowUsage(1)" already promised this for the FULL half-mix case, not just the
                // pure inputPath/inputDir mix checked above).
                if (outputDir != null) return CliCommand.ShowUsage(1)
                val resolvedOutput = outputPath ?: return CliCommand.ShowUsage(1)
                AsciidocMode.SingleFile(inputPath, resolvedOutput)
            }
            inputDir != null -> {
                // Symmetric guard: --input-dir pairs only with --output-dir.
                if (outputPath != null) return CliCommand.ShowUsage(1)
                val resolvedOutputDir = outputDir ?: return CliCommand.ShowUsage(1)
                AsciidocMode.Tree(inputDir, resolvedOutputDir)
            }
            else -> return CliCommand.ShowUsage(1)
        }

    return CliCommand.Asciidoc(
        mode = mode,
        format = format,
        width = width,
        height = height,
        requireGeometry = requireGeometry,
        onError = onError,
        validate = validate,
    )
}

fun main(args: Array<String>) {
    // kotlin-logging prints a one-line "kotlin-logging: initializing... active logger factory:
    // ..." banner to STDOUT (not stderr) the very first time ANY KotlinLogging.logger{} call
    // anywhere in the process actually resolves a logger (a static-initializer side effect --
    // see KotlinLoggingConfiguration.logStartupMessage in the kotlin-logging-jvm library, default
    // true). `kstep export`'s happy path never triggered this (KStepScriptHost only logs on an
    // unexpected host failure), but `kstep render` does on every successful geometry render
    // (OcctNativeLibrary.load logs at INFO on every native-bridge load) -- and this CLI's stdout
    // contract (`Wrote <path>` / a single `--output json` document, nothing else) must stay
    // exactly that, not a library banner plus the real output. MUST run before any other code in
    // this process touches KotlinLogging.logger{} (i.e. first thing in main()), or the banner has
    // already printed by the time this assignment runs.
    KotlinLoggingConfiguration.logStartupMessage = false
    val command = resolveCommand(args)
    if (NativeDist.isActive() &&
        (
            command is CliCommand.Export ||
                command is CliCommand.ExportTargets ||
                command is CliCommand.Render ||
                command is CliCommand.Drawing ||
                command is CliCommand.Import
        )
    ) {
        NativeDist.occtHintOrNull()?.let { errLine(it) }
    }
    when (command) {
        is CliCommand.StartMcpServer ->
            runBlocking {
                if (command.allowScripts || command.allowDrawing || command.allowRender) {
                    errLine("run_script/drawing/render run scripts in a supervised subprocess without OS sandbox.")
                }
                runStdioServerWith(
                    McpCapabilities(
                        scriptRunner = if (command.allowScripts) McpScriptRunner() else null,
                        pmiReader = if (command.allowPmiRead) McpPmiReader() else null,
                        drawingRunner = if (command.allowDrawing) McpDrawingRunner() else null,
                        measureReader = if (command.allowMeasure) McpMeasureReader() else null,
                        renderRunner = if (command.allowRender) McpRenderRunner() else null,
                    ),
                )
            }
        is CliCommand.Export -> runExport(command)
        is CliCommand.ExportTargets -> runExportTargets(command)
        is CliCommand.ExportSketch -> exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        is CliCommand.ExportDrawing -> exitProcess(DesktopExportWorker.USAGE_EXIT_CODE)
        is CliCommand.Render -> runRender(command)
        is CliCommand.Drawing -> runDrawing(command)
        is CliCommand.Asciidoc -> runAsciidoc(command)
        is CliCommand.Import -> runImport(command)
        is CliCommand.Convert -> {
            val code = runConvert(command)
            if (code != 0) exitProcess(code)
        }
        is CliCommand.Desktop -> {
            val code = runDesktop(command)
            if (code != 0) exitProcess(code)
        }
        CliCommand.ShowVersion -> printVersion()
        is CliCommand.ShowUsage -> {
            outLine(USAGE_TEXT)
            if (command.exitCode != 0) exitProcess(command.exitCode)
        }
    }
}

private const val SCRIPT_EXTENSION = ".kstep.kts"

// "bracket.kstep.kts" -> "bracket.step". A script path not ending in the conventional
// extension (unusual, but not rejected -- resolveCommand doesn't enforce it either) just gets
// ".step" appended to its full path instead, rather than guessing at a different split point.
private fun deriveOutputPath(scriptPath: String): String =
    if (scriptPath.endsWith(SCRIPT_EXTENSION)) {
        scriptPath.removeSuffix(SCRIPT_EXTENSION) + ".step"
    } else {
        "$scriptPath.step"
    }

internal fun runExport(command: CliCommand.Export) {
    when (val outcome = KStepScriptHost.eval(File(command.scriptPath))) {
        is KStepScriptOutcome.Success -> writeExport(command, outcome)
        is KStepScriptOutcome.CompilationError -> printError(command.jsonOutput, outcome)
        is KStepScriptOutcome.NoModelProduced -> printError(command.jsonOutput, outcome)
        is KStepScriptOutcome.ValidationErrors -> printError(command.jsonOutput, outcome)
        is KStepScriptOutcome.RuntimeError -> printError(command.jsonOutput, outcome)
    }
}

// Part21Writer.write can still throw even for a script-level "valid" KStepModel -- e.g. a root
// that isn't one of the six supported entity types (Part21WriteException), a string field with
// a non-ASCII/control character (Part21EncodingException), or a pathologically deep reference
// graph (Part21LimitExceededException). All three are re-routed through the same RuntimeError
// rendering path used for a script-runtime exception (KSTEP-S-003) -- from the CLI caller's
// perspective, "the export step failed" is the same kind of outcome either way.
private fun writeExport(
    command: CliCommand.Export,
    outcome: KStepScriptOutcome.Success,
) {
    val model = outcome.model
    // Native shape handles are released on every path -- exitProcess skips `finally`, so every
    // failure below closes explicitly BEFORE reporting (ADR-0027).
    try {
        exportModel(command, model)
    } finally {
        closeShapes(model)
    }
}

private fun exportModel(
    command: CliCommand.Export,
    model: dev.kstep.script.KStepModel,
) {
    // Opt-in population-level validation (ADR-0024): runs BEFORE the writer and before any file
    // access, and exits 1 (never returning) on findings or when no verdict is available, so no
    // output file is written and a stale one is never mistaken for fresh output. It evaluates
    // model.roots only; geometry is a separate channel and does not affect it.
    val validation =
        if (command.validate) validateForExport(model, command.jsonOutput) { closeShapes(model) } else null

    val shapeCount = model.shapes.size
    // The pure producer (shared with `export --target`, ADR-0065); the order of effects stays the
    // one of this command since ADR-0027: failure report after closing the shapes, stderr notes
    // before the file is written, result report last.
    val produced =
        when (val step = produceStepText(model, command.requireGeometry)) {
            is StepProduction.Ok -> step
            is StepProduction.Failed -> {
                closeShapes(model)
                val runtime = step.runtime
                if (runtime != null) {
                    printError(command.jsonOutput, runtime)
                } else {
                    printGeometryExportError(command.jsonOutput, step.errorKind, step.code.orEmpty(), step.message)
                }
            }
        }
    val geometry = produced.geometry
    produced.stderrNotes.forEach { errLine(it) }
    // Without merged geometry the caller reports the missing native bridge and discards the file.
    val view = command.sectionView?.takeIf { shapeCount == 0 || geometry?.merged == true }
    val text =
        if (view == null) {
            produced.text
        } else {
            try {
                appendSectionView(produced.text, view)
            } catch (e: SectionViewException) {
                closeShapes(model)
                printGeometryExportError(
                    command.jsonOutput,
                    SECTION_VIEW_FAILED,
                    SECTION_VIEW_FAILED_CODE,
                    e.message.orEmpty(),
                )
            }
        }
    val outPath = command.outPath ?: deriveOutputPath(command.scriptPath)
    // ADR-0188: measured before any closeShapes (the caller closes in `finally`), after the text exists.
    val measurements = if (command.measure) measureModel(model) else null
    // The complete text exists before the file is opened, so a failure above never leaves a
    // partial or truncated output file behind.
    AtomicFileWriter.writeString(Path.of(outPath), text, createParentDirectories = false)
    if (command.jsonOutput) {
        outLine(
            buildJsonObject {
                put("status", "success")
                put("outPath", outPath)
                put("rootCount", model.roots.size)
                put("shapeCount", shapeCount)
                if (validation != null) put("validation", validationSummaryJson(validation))
                if (geometry != null) put("geometry", geometryJson(geometry))
                putSketchReport(geometry)
                if (measurements != null) put("measurements", measurementJson(measurements))
                if (model.expectationsChecked > 0) {
                    put(
                        "expectations",
                        buildJsonObject {
                            put("checked", model.expectationsChecked)
                            put("failed", 0)
                        },
                    )
                }
            }.toString(),
        )
    } else {
        outLine(stepSuccessText(model.roots.size, shapeCount, geometry, outPath))
        if (validation != null) outLine(validation.passedText())
        if (measurements != null) measurementText(measurements).forEach { outLine(it) }
    }
}

internal fun Exception.toRuntimeError(): KStepScriptOutcome.RuntimeError =
    KStepScriptOutcome.RuntimeError(
        message = message ?: "export failed",
        exceptionClass = this::class.qualifiedName ?: "unknown",
    )

private fun printError(
    jsonOutput: Boolean,
    outcome: KStepScriptOutcome,
): Nothing = printExportError(jsonOutput, outcome, command = "export")

/**
 * Shared script-outcome error reporting for both `export` and `render` -- see
 * `RenderCommand.kt`'s own `printError` delegate. [command] is added to the `--output json`
 * document (`"command":"export"`/`"command":"render"`) so a consumer parsing the JSON can tell
 * which subcommand produced a given error document without also having to remember which CLI
 * invocation it came from.
 */
internal fun printExportError(
    jsonOutput: Boolean,
    outcome: KStepScriptOutcome,
    command: String,
    extra: (JsonObjectBuilder.() -> Unit)? = null,
): Nothing {
    if (jsonOutput) {
        val base = errorJson(outcome)
        outLine(
            buildJsonObject {
                base.forEach { (key, value) -> put(key, value) }
                put("command", command)
                extra?.invoke(this)
            }.toString(),
        )
    } else {
        outLine(errorText(outcome))
    }
    RenderExit.exit(1)
}

private fun errorText(outcome: KStepScriptOutcome): String =
    when (outcome) {
        is KStepScriptOutcome.CompilationError ->
            "Script failed to compile:\n" +
                outcome.diagnostics.joinToString("\n") { d ->
                    val location = if (d.line != null) " (line ${d.line}, column ${d.column ?: "?"})" else ""
                    "  [${d.severity}]$location ${d.message}"
                }
        is KStepScriptOutcome.NoModelProduced -> "Script produced no exportable model: ${outcome.message}"
        is KStepScriptOutcome.ValidationErrors ->
            "Validation failed:\n" +
                outcome.violations.joinToString("\n") { "  [${it.code}] ${it.entityName}: ${it.message}" }
        is KStepScriptOutcome.RuntimeError -> "Script export failed (${outcome.exceptionClass}): ${outcome.message}"
        is KStepScriptOutcome.Success ->
            error("errorText must never be called with a Success outcome")
    }

private fun errorJson(outcome: KStepScriptOutcome): JsonObject =
    when (outcome) {
        is KStepScriptOutcome.CompilationError ->
            buildJsonObject {
                put("status", "error")
                put("errorKind", "compilation_error")
                put("code", KStepScriptOutcomeCodes.COMPILATION_ERROR)
                putJsonArray("diagnostics") {
                    outcome.diagnostics.forEach { d ->
                        add(
                            buildJsonObject {
                                put("severity", d.severity)
                                put("message", d.message)
                                put("line", d.line)
                                put("column", d.column)
                            },
                        )
                    }
                }
            }
        is KStepScriptOutcome.NoModelProduced ->
            buildJsonObject {
                put("status", "error")
                put("errorKind", "no_model_produced")
                put("code", KStepScriptOutcomeCodes.NO_MODEL_PRODUCED)
                put("message", outcome.message)
            }
        is KStepScriptOutcome.ValidationErrors ->
            buildJsonObject {
                put("status", "error")
                put("errorKind", "validation_failed")
                putJsonArray("violations") {
                    outcome.violations.forEach { v ->
                        add(
                            buildJsonObject {
                                put("code", v.code)
                                put("entityName", v.entityName)
                                put("ruleLabel", v.ruleLabel)
                                put("expressionText", v.expressionText)
                                put("message", v.message)
                            },
                        )
                    }
                }
            }
        is KStepScriptOutcome.RuntimeError ->
            buildJsonObject {
                put("status", "error")
                val sketch = outcome.sketch
                put(
                    "errorKind",
                    when {
                        sketch == null -> "runtime_error"
                        sketch.solverUnavailable -> "sketch_solver_unavailable"
                        else -> "sketch_failed"
                    },
                )
                put("code", outcome.code)
                put("message", outcome.message)
                put("exceptionClass", outcome.exceptionClass)
                if (sketch != null) put("sketch", sketchFailureJson(sketch))
                val expectations = outcome.expectations
                if (expectations != null) put("expectations", expectationsJson(expectations))
            }
        is KStepScriptOutcome.Success ->
            error("errorJson must never be called with a Success outcome")
    }

private const val MAX_SKETCH_DETAILS = 20
private const val MAX_SKETCH_DETAIL_CHARS = 200

/** The `sketch` block of a `sketch_failed` error document (ADR-0133): at most 20 details of at most 200 characters each. */
internal fun sketchFailureJson(sketch: SketchFailure): JsonObject =
    buildJsonObject {
        put("status", sketch.status.id)
        put("kind", sketch.kind)
        put("degreesOfFreedom", sketch.degreesOfFreedom)
        putJsonArray("details") {
            sketch.details.take(MAX_SKETCH_DETAILS).forEach { add(JsonPrimitive(sanitizeSketchDetail(it))) }
        }
        put(
            "detailsTruncated",
            sketch.details.size > MAX_SKETCH_DETAILS || sketch.details.any { it.length > MAX_SKETCH_DETAIL_CHARS },
        )
    }

private fun sanitizeSketchDetail(text: String): String =
    text.map { if (it.isISOControl()) ' ' else it }.joinToString("").take(MAX_SKETCH_DETAIL_CHARS)
