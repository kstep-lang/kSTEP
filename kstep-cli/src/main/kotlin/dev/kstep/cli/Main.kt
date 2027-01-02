package dev.kstep.cli

import dev.kstep.asciidoc.OnErrorPolicy
import dev.kstep.geometry.StepContainer
import dev.kstep.mcp.McpCapabilities
import dev.kstep.mcp.runStdioServerWith
import dev.kstep.preview.PictureAnimation
import dev.kstep.preview.RenderFormat
import dev.kstep.preview.SectionAxis
import dev.kstep.rules.pack.CsvDecimal
import dev.kstep.rules.pack.CsvSeparator
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.ScriptExportFormat
import dev.kstep.script.SketchFailure
import dev.kstep.script.StandardsException
import dev.kstep.script.passedText
import dev.kstep.shape.SectionViewException
import dev.kstep.shape.StepFileWriter
import dev.kstep.shape.kinematics.JointPosition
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

/** Exit code of a malformed command line (ADR-0189); 1 is for model and run-time errors. */
const val USAGE_EXIT_CODE: Int = 2

const val USAGE_HEADER: String = "kSTEP CLI\n\nUsage:\n"

/** Help block of each command, in usage order; `kstep <command> --help` prints one (ADR-0189). */
val COMMAND_HELP: Map<String, String> =
    linkedMapOf(
        "mcp" to
            """  kstep mcp [--allow-scripts] [--allow-pmi-read] [--allow-drawing] [--allow-measure] [--allow-render]
            [--allow-standards-list]
                                            Start the kSTEP MCP server over stdio; --allow-scripts adds the
                                            run_script tool (runs *.kstep.kts files from the working folder),
                                            --allow-pmi-read the read_pmi tool (reads the PMI of STEP files there),
                                            --allow-drawing the drawing tool (runs scripts as local code),
                                            --allow-measure the measure tool (reads a STEP file, runs no code),
                                            --allow-render the render tool (runs scripts as local code)
                                            (experimental: --allow-scripts also adds list_parameters, set_parameters, verify, bill_of_materials, interference, motion, list_joints)
                                            (experimental: --allow-standards-list adds standards_list, which lists rule
                                            packages and skeletons of the folder, without any value)
                                            (experimental: --allow-motion-video [--ffmpeg <program>] adds motion_video, which
                                            runs scripts as local code and writes a new folder of pictures; with --ffmpeg
                                            also motion.mp4)
                                            (experimental: --allow-configuration-read adds read_configuration, which reads
                                            revisions, approvals (personal data) and changes of a STEP file, runs no code)
""",
        "export" to
            """  kstep export <script.kstep.kts> [opts]   Export a *.kstep.kts script to a STEP Part 21 file
      --out <file.step>                    Output path (default: derived from the script name); a name
                                            ending in .stpZ is written as a ZIP-compressed STEP file
      --output json                        Emit the result as a JSON document instead of text
      --set <part>.<name>=<number>         Override a part parameter (by param) of the script; repeatable,
                                            also with --target/--all-targets
      --validate                           Run model-level validation (USEDIN/INVERSE/UNIQUE, acyclic
                                            assemblies); exit 1 on violations, nothing is written
      --measure                            Report volume, area, bounding box, centroid and validity of every
                                            shape(...) (mm, mm2, mm3; needs OCCT; not with --target)
      --require-geometry                   Fail (exit 1), writing nothing, unless the script's geometry
                                            is merged into the file
                                            (sketches, one or several, optionally with shape(...)/root(...), are
                                            written as wireframe products; sketch-only scripts need no OCCT)
      --kinematics                         Also write the mechanisms into the STEP file (experimental; needs
                                            geometry for every component; drive(...) is not written)
      --validation-properties              Also write volume, area and centroid of every part into the STEP
                                            file (experimental; needs geometry)
      --target <step|glb|stl|3mf|dxf|svg|name> Write a target declared in the script's export { } block (the
                                            format or the exact declared file name; repeatable, at most 6;
                                            dxf/svg draw the registered sketches, millimetres)
      --all-targets                        Write every declared target (not with --target or --out)
      --out-dir <dir>                      Folder for declared targets, must exist (default: the script's folder)
      --force                              Replace existing target files (never a link or a non-regular file)
      --tolerance <mm>                     Declared stl/3mf targets only: absolute chordal deviation
      --standard-values <file.json>        rule-values/0 file for a rule skeleton of standards { }; repeatable,
                                            at most 16; read once, never searched for (experimental)
                                            Declared targets are checked and produced first; then each file is
                                            written atomically. Exit 1 on any error.
""",
        "render" to
            """  kstep render <script.kstep.kts> [opts]   Render a headless SVG/PNG/text/glTF preview, or export STL/3MF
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
          --at <joint>=<value>             Show one position of a mechanism { } (experimental): mm for a
                                            prismatic joint, else degrees, the other independent joints at 0;
                                            needs rendered geometry; not with --with-step or -f text
          --validate                       Run model-level validation (USEDIN/INVERSE/UNIQUE, acyclic
                                            assemblies); exit 1 on violations, nothing is written
          --output json                    Emit the result as a JSON document instead of text
      --standard-values <file.json>        rule-values/0 file for a rule skeleton of standards { }; repeatable,
                                            at most 16; read once, never searched for (experimental)
""",
        "import" to
            """  kstep import <file.step> [opts]          Read a STEP file (kSTEP, OCCT, FreeCAD, ...) and report
                                            its product structure and per-part geometry
                                            (a .stpZ file, ZIP or gzip, is decompressed in memory)
      --output json                        Emit the result as a JSON document instead of text
      --validate                           Also validate the AP242 V1 entities (exit 1 on findings
                                            or when no verdict is available)
      --render <out.svg|out.png|out.glb>   Additionally render the imported geometry (format from
                                            the extension; nothing is ever written implicitly)
      -w, --width <px> / --height <px>     Image size for --render (svg/png), 16..4096
""",
        "asciidoc" to
            """  kstep asciidoc [opts]                    Pre-render kstep blocks/macros in AsciiDoc files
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
""",
        "convert" to
            """  kstep convert <file|dir> --to okf|kts [opts] Convert between a script and a Markdown note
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
""",
        "drawing" to
            """  kstep drawing <script.kstep.kts|file.step> --out <file.svg|file.pdf|file.dxf|file.png> [opts]
                                            Derive a 2D drawing (SVG, vector PDF, DXF R12 or greyscale PNG by the --out extension; millimetres,
                                            scale 1:1 by default, PDF page = drawing size, no text) from the script's
                                            shape or assembly, or from a STEP file (.step/.stp/.stpZ, read in a supervised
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
      --owner <text> --creator <text>       date (free text; exactly "today" = the current date, YYYY-MM-DD), revision, document type. PDF holds WinAnsi
      --approver <text> --date <text>       and DXF ASCII, other characters become "?". A title block given here
      --revision <text>                     replaces the script's titleBlock { } as a whole
                                            Without --revision, REV. shows the revision the script declares for the
                                            one thing drawn (experimental)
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
      --parts-list                         Draw a parts list above the title block (assembly scripts only; needs --sheet
                                            or sheet(...)).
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
""",
        "desktop" to
            """  kstep desktop [<script.kstep.kts|note.md|folder>]
                                            Start the packaged kSTEP Desktop app (macOS) and open the path;
                                            exit 1 if the app is not found
""",
        "verify" to
            """  kstep verify <script.kstep.kts> [opts]   Evaluate the requirement(...) and expectShape checks of a script
      --as-of <YYYY-MM-DD>                 Day the report is judged on (default: today, local time)
      --out <report.json>                  Also write the report as verify-report/1 JSON
      --standard-values <file.json>        rule-values/0 file for a rule skeleton of standards { }; repeatable,
                                            at most 16; read once, never searched for (experimental)
                                            Exit 0 passed, 1 error (no report), 2 usage, 3 violated, 4 incomplete.
                                            Waivers (waive) and attestations (attest) in the script are
                                            always listed. Runs the script as local code. Experimental.
                                            Rule packages of standards { } are loaded and listed, but no rule of
                                            a package is evaluated yet.
""",
        "standards" to
            """  kstep standards new|export-template|import|verify-entry|check
                                            Capture the numbers of a rule skeleton in a rule-values/0 file of your
                                            own and check them (experimental). Only the named files are read and
                                            written
      new --skeleton <file.json> --out <file.kstep-values.json> --document <text>
          [--licensee <text>] [--acquired <YYYY-MM-DD>]
                                            Write the empty values file (never over an existing file)
      export-template --skeleton <file.json> --table <id> --separator <comma|semicolon>
          --out <file.kstep-values.csv>     Write the CSV template of one table
      import <file.csv> --skeleton <file.json> --values <file.json> --table <id>
          --separator <comma|semicolon> --decimal <point|comma> --place <text> --by <text> [--replace]
                                            Take the filled template over into the values file, all or nothing;
                                            cells become 'entered', never 'verified'. --replace overwrites draft
                                            and entered cells, never verified ones
                                            new, export-template and import: exit 0 done, 1 error (nothing written),
                                            2 usage.
      verify-entry <second.csv> --skeleton <file.json> --values <file.json> --table <id>
          --separator <comma|semicolon> --decimal <point|comma> --by <text>
                                            Compare a second filled template with the 'entered' cells; a cell with
                                            the same number becomes 'verified' (by the same person: results stay
                                            not_checked). Matching cells are written even if others differ.
                                            Exit 0 all compared and equal, 1 error (nothing written), 2 usage,
                                            3 a difference, 4 no difference but incomplete.
      check --skeleton <file.json> --values <file.json>
                                            Run the checks the skeleton declares on the captured values. Reads only,
                                            verifies nothing. Exit 0 no finding and everything checked, 1 error,
                                            2 usage, 3 finding, 4 no finding but incomplete.
""",
        "bom" to
            """  kstep bom <script.kstep.kts> [opts]      Write the parts list (bill of materials) of the assemblies
      --format <csv|json>                  Default: by the --out extension, else csv
      --out <file.csv|file.json>           Write a file instead of stdout
      --totals                             csv only: one line per single part of every top assembly
      --standard-values <file.json>        rule-values/0 file for a rule skeleton of standards { }; repeatable,
                                            at most 16; read once, never searched for (experimental)
                                            Exit 0 written (also with incomplete mass), 1 error (nothing written),
                                            2 usage. Runs the script as local code. Experimental.
""",
        "interference" to
            """  kstep interference <script.kstep.kts>    Check the placed bodies of an assembly for penetration and clearance
      --clearance <mm>                     Also report pairs closer than this, contacts included; default 0
      --format <text|json>                 Default: text; the report goes to stdout
      --at <joint>=<value>                 Check one position of a mechanism { } (experimental): mm for a
                                            prismatic joint, else degrees, the other independent joints at 0
                                            Exit 0 no interference found, 1 error (no report), 2 usage, 3 finding,
                                            4 no finding, but incomplete. Runs the script as local code. Experimental.
""",
        "motion" to
            """  kstep motion <script.kstep.kts>          Check the whole travel of a mechanism { } for collisions (experimental)
      --joint <id>                         The freedom to travel; needed with more than one, the others stay at 0
                                            and the result is then never a pass (exit 5 at best)
      --format <text|json>                 Default: text; the report goes to stdout
                                            Exit 0 no collision over the whole travel, 1 error (no report), 2 usage,
                                            3 finding, 4 incomplete, 5 not proven for the whole travel.
                                            Touching parts are a finding unless declared with contact(a, b).
                                            Runs the script as local code. Experimental.
""",
        "klipper-config" to
            """  kstep klipper-config <script.kstep.kts>  Write a Klipper configuration template from a mechanism { } (experimental)
      --out <file.cfg>                     Required; an existing file is never replaced
                                            The template is not a finished configuration: everything the model
                                            does not know is left open, and it is never tried on a machine.
                                            kSTEP controls no device. Every freedom needs a screw coupling with a
                                            driven spindle: drive(...) on the revolute joint.
                                            Exit 0 template written, 1 error (no file), 2 usage.
                                            Runs the script as local code. Experimental.
""",
        "print-job" to
            """  kstep print-job prepare <script.kstep.kts>  Slice one part with PrusaSlicer into a new job folder (experimental)
      --slicer <program>                   Required; the PrusaSlicer program (a path, not searched in PATH)
      --profile <file.ini>                 Required; a flat PrusaSlicer configuration
      --volume <x0:x1,y0:y1,z0:z1>         Required; the build volume in mm
      --max-nozzle <C>                     Required; highest allowed nozzle temperature
      --max-bed <C>                        Required; highest allowed bed temperature
      --out <new folder>                   Required; an existing folder is never replaced
  kstep print-job approve <folder>         A person approves the job in a terminal
  kstep print-job check <folder>           Check that the approval still matches all files
                                            Only the listed checks are made; this does not say that a job is safe.
                                            kSTEP controls no printer. The script and the slicer run as local code.
                                            prepare: exit 0 all checks passed, 1 error (no folder), 2 usage,
                                            3 a check failed, 4 something was not checked.
                                            approve: 0 approved, 1 error or refused, 3 failed or changed, 4 open.
                                            check: 0 approved, 1 folder not readable, 3 invalid, 4 no approval.
                                            Experimental.
""",
        "motion-video" to
            """  kstep motion-video <script.kstep.kts>    Pictures of a motion, explosion, turntable or section, optionally MP4 (experimental)
      --out <new folder>                   Required; an existing path is never replaced
      --animation <motion|explosion|turntable|section>
                                            What to show, default motion: one joint's travel, an assembly moving apart
                                            to 100 %, one turn of the camera around the model, or a section plane that
                                            moves through the model from the positive side to the negative one
      --axis <x|y|z>                       The axis the section plane is perpendicular to, default z;
                                            only with --animation section
      --joint <id>                         The freedom to show; needed with more than one, the others stay at 0;
                                            only with --animation motion
      --frames <n>                         Pictures of the whole animation, 2..600; default 150
      --width <px>                         Default 1024
      --height <px>                        Default 768
      --ffmpeg <program>                   Also write motion.mp4 with your ffmpeg (a path, not searched in PATH; needs
                                            an ffmpeg with libx264; --width and --height must be even)
      --fps <n>                            1..60, default 30; only with --ffmpeg
                                            Collisions are not checked. Exit 0 written, 1 error (no folder), 2 usage.
                                            The script and ffmpeg run as local code. Experimental.
""",
    )

const val USAGE_FOOTER: String =
    """  kstep --version                          Print the kSTEP version
  kstep help                                Show this message
  kstep <command> --help                   Show the options of one command

Exit codes: 0 success, 1 error while running, 2 usage error (message on stderr).
kstep verify and kstep interference also use 3 (finding) and 4 (incomplete).
kstep motion also uses 3 (finding), 4 (incomplete) and 5 (not proven for the whole travel).
kstep print-job also uses 3 (failed or invalid) and 4 (incomplete or not approved).
"""

val USAGE_TEXT: String = USAGE_HEADER + COMMAND_HELP.values.joinToString("") + USAGE_FOOTER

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
        /** `kstep mcp --allow-standards-list`: offer the `standards_list` tool, which runs no script (ADR-0211). */
        val allowStandardsList: Boolean = false,
        /** `kstep mcp --allow-motion-video`: offer the `motion_video` tool, which runs scripts and writes (ADR-0231). */
        val allowMotionVideo: Boolean = false,
        /** `kstep mcp --ffmpeg <program>`: with [allowMotionVideo], every run also makes a video. */
        val ffmpegPath: String? = null,
        /** `kstep mcp --allow-configuration-read`: offer `read_configuration`, which runs no script (ADR-0240). */
        val allowConfigurationRead: Boolean = false,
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
        /** `kstep export --set`: part parameter overrides keyed `<partId>.<name>` (ADR-0192). */
        val parameters: Map<String, Double> = emptyMap(),
        /** The overrides of the MCP tool `set_parameters` in a file (ADR-0193). Only the desktop export worker sets it. */
        val parametersFile: String? = null,
        /** Add the `partReport` object to the JSON result (ADR-0193). Only the desktop export worker sets it. */
        val partReport: Boolean = false,
        /** `--standard-values`: values files of rule skeletons (ADR-0205). */
        val standardValuePaths: List<String> = emptyList(),
        /** `--kinematics`: write the mechanisms into the STEP file (ADR-0221). */
        val kinematics: Boolean = false,
        /** `--validation-properties`: write volume, area and centroid of every part (ADR-0223). */
        val validationProperties: Boolean = false,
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
        /** `--parts-list` (ADR-0215); `false` = the script's block decides. */
        val partsList: Boolean = false,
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
        /** `--set` overrides, see [Export.parameters]. */
        val parameters: Map<String, Double> = emptyMap(),
        /** See [Export.standardValuePaths]. */
        val standardValuePaths: List<String> = emptyList(),
        /** See [Export.kinematics]; needs a step target. */
        val kinematics: Boolean = false,
        /** See [Export.validationProperties]; needs a step target. */
        val validationProperties: Boolean = false,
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
        /** See [Export.standardValuePaths]. */
        val standardValuePaths: List<String> = emptyList(),
        /** `--at <joint>=<value>`: one position of a mechanism of the script (ADR-0218). */
        val at: JointPosition? = null,
    ) : CliCommand

    /**
     * `kstep drawing <script|file.step> --out <file.svg|file.pdf|file.dxf>` (ADR-0166, ADR-0167): 2D views with hidden lines from the
     * script's shape or assembly, or from the placed geometry of a STEP file ([stepInput], by the `.step`/`.stp`/`.stpZ` ending).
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
        /** The input is a STEP file (ending `.step`, `.stp` or `.stpZ`, any case), read in the supervised drawing worker. */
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
        /** `--parts-list` (ADR-0215): a parts list on the sheet; scripts only. */
        val partsList: Boolean = false,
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

    /** `kstep verify <script>` (ADR-0198): evaluates the requirements of a script and judges them on [asOf]. */
    data class Verify(
        val scriptPath: String,
        val asOf: java.time.LocalDate,
        val reportPath: String?,
        /** See [Export.standardValuePaths]. */
        val standardValuePaths: List<String> = emptyList(),
    ) : CliCommand

    /** `kstep interference <script>` (ADR-0216): interference and clearance check of an assembly. */
    data class Interference(
        val scriptPath: String,
        val clearanceMm: Double,
        val json: Boolean,
        /** `--at <joint>=<value>`: the position to check (ADR-0218). */
        val at: JointPosition? = null,
    ) : CliCommand

    /** `kstep motion <script>` (ADR-0219): the travel of one freedom of a mechanism. */
    data class Motion(
        val scriptPath: String,
        /** `--joint <id>`; `null` = the only freedom. */
        val joint: String?,
        val json: Boolean,
    ) : CliCommand

    /** `kstep klipper-config <script> --out <file.cfg>` (ADR-0220): a Klipper configuration template. */
    data class KlipperConfig(
        val scriptPath: String,
        val outPath: String,
    ) : CliCommand

    /** `kstep print-job prepare <script> ...` (ADR-0222): slices one part into a new job folder. */
    data class PrintJobPrepare(
        val scriptPath: String,
        val slicerPath: String,
        val profilePath: String,
        val limits: PrintLimits,
        val outPath: String,
    ) : CliCommand

    /**
     * `kstep motion-video <script> --out <new folder>` (ADR-0228, ADR-0229, ADR-0230): pictures of one joint's travel,
     * of an explosion, of a turntable or of a moving section plane, optionally an MP4.
     */
    data class MotionVideo(
        val scriptPath: String,
        val outPath: String,
        val joint: String?,
        val frames: Int,
        val width: Int,
        val height: Int,
        val ffmpegPath: String?,
        val fps: Int,
        val animation: PictureAnimation = PictureAnimation.MOTION,
        val sectionAxis: SectionAxis = SectionAxis.Z,
    ) : CliCommand

    /** `kstep print-job approve <folder>` (ADR-0222). */
    data class PrintJobApprove(
        val folder: String,
    ) : CliCommand

    /** `kstep print-job check <folder>` (ADR-0222). */
    data class PrintJobCheck(
        val folder: String,
    ) : CliCommand

    /** `kstep bom <script>` (ADR-0212): the parts list of the script's assemblies. */
    data class Bom(
        val scriptPath: String,
        val format: BomFormat,
        val outPath: String?,
        val totals: Boolean,
        /** See [Export.standardValuePaths]. */
        val standardValuePaths: List<String> = emptyList(),
    ) : CliCommand

    /** `kstep standards ...` (ADR-0207): captures the values of a rule skeleton. */
    sealed interface Standards : CliCommand

    data class StandardsNew(
        val skeletonPath: String,
        val outPath: String,
        val document: String,
        val licensee: String? = null,
        val acquired: java.time.LocalDate? = null,
    ) : Standards

    data class StandardsTemplate(
        val skeletonPath: String,
        val tableId: String,
        val separator: CsvSeparator,
        val outPath: String,
    ) : Standards

    data class StandardsImport(
        val csvPath: String,
        val skeletonPath: String,
        val valuesPath: String,
        val tableId: String,
        val separator: CsvSeparator,
        val decimal: CsvDecimal,
        val place: String,
        val by: String,
        val replace: Boolean,
        /** The day of the import, the `origin.on` of every captured cell. */
        val on: java.time.LocalDate,
    ) : Standards

    /** `kstep standards verify-entry` (ADR-0209): compares a second entry with the captured values. */
    data class StandardsVerifyEntry(
        val csvPath: String,
        val skeletonPath: String,
        val valuesPath: String,
        val tableId: String,
        val separator: CsvSeparator,
        val decimal: CsvDecimal,
        val by: String,
        /** The day of the second entry, the `verification.on` of every verified cell. */
        val on: java.time.LocalDate,
    ) : Standards

    /** `kstep standards check` (ADR-0208): reads both files and runs the checks of the skeleton. */
    data class StandardsCheck(
        val skeletonPath: String,
        val valuesPath: String,
    ) : Standards

    /** `kstep desktop [path]` (ADR-0083): starts the packaged macOS app. */
    data class Desktop(
        val path: String?,
    ) : CliCommand

    /** The full usage text, exit 0 (`kstep`, `kstep help`, `kstep --help`). */
    data object ShowUsage : CliCommand

    /** `kstep <command> --help` / `-h`: the help block of one command on stdout, exit 0 (ADR-0189). */
    data class ShowCommandHelp(
        val command: String,
    ) : CliCommand

    /**
     * A malformed command line (ADR-0189): [message] goes to stderr, exit 2. [command] is `null` when the command
     * itself is unknown. Exit 1 stays reserved for model and run-time errors.
     */
    data class UsageError(
        val command: String?,
        val message: String,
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
): CliCommand {
    if (args.isEmpty()) return CliCommand.ShowUsage
    if (args.size == 1) {
        when (args[0]) {
            "--version", "version" -> return CliCommand.ShowVersion
            "help", "--help" -> return CliCommand.ShowUsage
        }
    }
    val command = args[0]
    val rest = args.drop(1)
    // Help has priority over every other error, before any sub-parser runs (ADR-0189 D1).
    if (command in COMMAND_HELP && wantsHelp(rest)) return CliCommand.ShowCommandHelp(command)
    return when (command) {
        "mcp" -> resolveMcpCommand(rest)
        "export" -> resolveExportCommand(rest)
        "render" -> resolveRenderCommand(rest)
        "drawing" -> resolveDrawingCommand(rest, clock)
        "asciidoc" -> resolveAsciidocCommand(rest)
        "import" -> resolveImportCommand(rest)
        "convert" -> resolveConvertCommand(rest)
        "desktop" -> resolveDesktopCommand(rest)
        "verify" -> resolveVerifyCommand(rest, clock)
        "standards" -> resolveStandardsCommand(rest, clock)
        "bom" -> resolveBomCommand(rest)
        "interference" -> resolveInterferenceCommand(rest)
        "motion" -> resolveMotionCommand(rest)
        "klipper-config" -> resolveKlipperConfigCommand(rest)
        "print-job" -> resolvePrintJobCommand(rest)
        "motion-video" -> resolveMotionVideoCommand(rest)
        else -> CliCommand.UsageError(null, "unknown command '${shown(command)}'")
    }
}

/**
 * `-h`/`--help` anywhere before a `--` terminator. By CLI convention help wins, also over a value taken verbatim
 * (`convert x --to okf --title --help` prints the help, it does not set the title).
 */
private fun wantsHelp(rest: List<String>): Boolean = rest.takeWhile { it != "--" }.any { it == "-h" || it == "--help" }

internal fun usageError(
    cmd: String,
    msg: String,
): CliCommand = CliCommand.UsageError(cmd, msg)

internal fun missingValue(
    cmd: String,
    flag: String,
): CliCommand = usageError(cmd, "$flag needs a value")

internal fun givenTwice(
    cmd: String,
    flag: String,
): CliCommand = usageError(cmd, "$flag given twice")

internal fun unknownOption(
    cmd: String,
    arg: String,
): CliCommand =
    // ADR-0205: the `=` form must not echo the path of a values file.
    if (arg.startsWith("$STANDARD_VALUES=")) {
        usageError(cmd, "$STANDARD_VALUES takes the file as the next argument, without '='")
    } else {
        usageError(cmd, "unknown option '${shown(arg)}'")
    }

internal fun unexpectedArgument(
    cmd: String,
    arg: String,
): CliCommand = usageError(cmd, "unexpected argument '${shown(arg)}'")

internal fun invalidValue(
    cmd: String,
    flag: String,
    v: String,
): CliCommand = usageError(cmd, "invalid value '${shown(v)}' for $flag")

/** A flag value that is missing ([v] is `null`) or invalid. */
internal fun valueError(
    cmd: String,
    flag: String,
    v: String?,
): CliCommand = if (v == null) missingValue(cmd, flag) else invalidValue(cmd, flag, v)

internal fun needs(
    cmd: String,
    a: String,
    b: String,
): CliCommand = usageError(cmd, "$a needs $b")

internal fun notWith(
    cmd: String,
    a: String,
    b: String,
): CliCommand = usageError(cmd, "$a cannot be used with $b")

internal fun missingArg(
    cmd: String,
    what: String,
): CliCommand = usageError(cmd, "missing $what")

private const val SHOWN_MAX_CHARS = 64

/**
 * Echo of user input in an error message (ADR-0189): at most 64 characters, every character outside printable ASCII
 * becomes `?` (no terminal control or escape sequences reach stderr), a cut is marked with an ellipsis.
 */
internal fun shown(s: String): String {
    val cut = s.length > SHOWN_MAX_CHARS
    val text = if (cut) s.substring(0, SHOWN_MAX_CHARS) else s
    val clean = text.map { if (it.code in 0x20..0x7E) it else '?' }.joinToString("")
    return if (cut) "$clean\u2026" else clean
}

/** The two stderr lines of a usage error. */
internal fun usageErrorLines(e: CliCommand.UsageError): String =
    if (e.command != null) {
        "kstep ${e.command}: ${e.message}\nTry 'kstep ${e.command} --help'."
    } else {
        "kstep: ${e.message}\nTry 'kstep --help'."
    }

// `kstep mcp` flags (ADR-0186 D2): each tool family has its own opt-in, order is free; a duplicate
// or unknown flag is a usage error (exit 2, ADR-0189).
private const val ALLOW_MOTION_VIDEO = "--allow-motion-video"
private const val MCP_FFMPEG = "--ffmpeg"
private const val ALLOW_CONFIGURATION_READ = "--allow-configuration-read"

private fun resolveMcpCommand(rest: List<String>): CliCommand {
    val known =
        setOf(
            "--allow-scripts",
            "--allow-pmi-read",
            "--allow-drawing",
            "--allow-measure",
            "--allow-render",
            "--allow-standards-list",
            ALLOW_MOTION_VIDEO,
            ALLOW_CONFIGURATION_READ,
        )
    if (rest.any { it == STANDARD_VALUES || it.startsWith("$STANDARD_VALUES=") }) {
        return usageError("mcp", "$STANDARD_VALUES is not available: values files are never loaded over MCP")
    }
    val flags = ArrayList<String>()
    var ffmpeg: String? = null
    var i = 0
    while (i < rest.size) {
        val arg = rest[i]
        if (arg == MCP_FFMPEG) {
            if (ffmpeg != null) return givenTwice("mcp", arg)
            // The next argument is the value, also when it starts with '-'.
            ffmpeg = rest.getOrNull(i + 1) ?: return missingValue("mcp", arg)
            i += 2
        } else {
            if (arg !in known) return unknownOption("mcp", arg)
            flags += arg
            i += 1
        }
    }
    flags.firstOrNull { flag -> flags.count { it == flag } > 1 }?.let { return givenTwice("mcp", it) }
    if (ffmpeg != null) {
        if (ALLOW_MOTION_VIDEO !in flags) return needs("mcp", MCP_FFMPEG, ALLOW_MOTION_VIDEO)
        if (!isUsablePath(ffmpeg)) return invalidValue("mcp", MCP_FFMPEG, ffmpeg)
    }
    return CliCommand.StartMcpServer(
        allowScripts = "--allow-scripts" in flags,
        allowPmiRead = "--allow-pmi-read" in flags,
        allowDrawing = "--allow-drawing" in flags,
        allowMeasure = "--allow-measure" in flags,
        allowRender = "--allow-render" in flags,
        allowStandardsList = "--allow-standards-list" in flags,
        allowMotionVideo = ALLOW_MOTION_VIDEO in flags,
        ffmpegPath = ffmpeg,
        allowConfigurationRead = ALLOW_CONFIGURATION_READ in flags,
    )
}

// Small hand-rolled flag loop -- deliberately no argument-parsing library, matching this
// module's existing "a plain `when` is enough at this scope" stance (see resolveCommand
// above). Any malformed flag combination (no script path, `--out`/`--output` with no value, an
// unknown flag, an `--output` value other than "json", or more than one positional argument)
// resolves to UsageError, never a partially-filled CliCommand.Export.
private fun resolveExportCommand(rest: List<String>): CliCommand {
    var scriptPath: String? = null
    var outPath: String? = null
    var jsonOutput = false
    var validate = false
    var requireGeometry = false
    var measure = false
    var kinematics = false
    var validationProperties = false
    val selectors = ArrayList<String>()
    var allTargets = false
    var outDir: String? = null
    var force = false
    var toleranceMm: Double? = null
    var toleranceSeen = false
    val parameters = LinkedHashMap<String, Double>()
    val standardValuePaths = ArrayList<String>()
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            STANDARD_VALUES -> {
                standardValuePaths += rest.getOrNull(i + 1) ?: return missingValue("export", STANDARD_VALUES)
                i += 2
            }
            "--set" -> {
                val text = rest.getOrNull(i + 1) ?: return missingValue("export", "--set")
                val (key, value) = parseParameterOption(text) ?: return invalidValue("export", "--set", text)
                if (parameters.put(key, value) != null) return givenTwice("export", "--set ${shown(key)}")
                i += 2
            }
            "--require-geometry" -> {
                requireGeometry = true
                i += 1
            }
            "--out" -> {
                outPath = rest.getOrNull(i + 1) ?: return missingValue("export", "--out")
                i += 2
            }
            "--output" -> {
                val value = rest.getOrNull(i + 1) ?: return missingValue("export", "--output")
                if (value != "json") return invalidValue("export", "--output", value)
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
            "--kinematics" -> {
                kinematics = true
                i += 1
            }
            "--validation-properties" -> {
                validationProperties = true
                i += 1
            }
            // The value of --target/--out-dir is taken verbatim, also when it starts with "--".
            "--target" -> {
                selectors += rest.getOrNull(i + 1) ?: return missingValue("export", "--target")
                i += 2
            }
            "--all-targets" -> {
                allTargets = true
                i += 1
            }
            "--out-dir" -> {
                if (outDir != null) return givenTwice("export", "--out-dir")
                outDir = rest.getOrNull(i + 1) ?: return missingValue("export", "--out-dir")
                i += 2
            }
            "--force" -> {
                force = true
                i += 1
            }
            "--tolerance" -> {
                val toleranceText = rest.getOrNull(i + 1)
                toleranceMm =
                    toleranceText?.toDoubleOrNull() ?: return valueError("export", "--tolerance", toleranceText)
                toleranceSeen = true
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("--")) return unknownOption("export", arg)
                if (scriptPath != null) return unexpectedArgument("export", arg)
                scriptPath = arg
                i += 1
            }
        }
    }
    val resolvedScriptPath = scriptPath ?: return missingArg("export", "<script.kstep.kts>")
    val targetsChosen = selectors.isNotEmpty() || allTargets
    if (!targetsChosen) {
        // The new flags only exist together with a target choice; alone they stay what they always were: unknown.
        if (outDir != null ||
            force ||
            toleranceSeen
        ) {
            return usageError("export", "--out-dir, --force and --tolerance need --target or --all-targets")
        }
        return CliCommand.Export(
            scriptPath = resolvedScriptPath,
            outPath = outPath,
            jsonOutput = jsonOutput,
            validate = validate,
            requireGeometry = requireGeometry,
            measure = measure,
            parameters = parameters,
            standardValuePaths = standardValuePaths,
            kinematics = kinematics,
            validationProperties = validationProperties,
        )
    }
    if (measure) return notWith("export", "--measure", "--target/--all-targets")
    if (outPath != null ||
        (allTargets && selectors.isNotEmpty())
    ) {
        return usageError(
            "export",
            "--out cannot be used with --target/--all-targets, and --all-targets not with --target",
        )
    }
    if (selectors.size > MAX_EXPORT_TARGET_SELECTORS || selectors.toSet().size != selectors.size) {
        return usageError("export", "--target takes at most $MAX_EXPORT_TARGET_SELECTORS different targets")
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
        parameters = parameters,
        standardValuePaths = standardValuePaths,
        kinematics = kinematics,
        validationProperties = validationProperties,
    )
}

private const val MAX_EXPORT_TARGET_SELECTORS = 6

private const val MAX_NUMBER_CHARS = 32

// Strict decimal notation: toDoubleOrNull alone also takes NaN, Infinity, 8d, hex floats and blanks. No nested
// quantifiers, and the length is checked first.
private val PARAMETER_NUMBER = Regex("""[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d{1,3})?""")

private val JOINT_POSITION_ID = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")

// `<joint>=<number>` of `--at` (ADR-0218), split at the last `=`.
internal fun parseJointPosition(text: String): JointPosition? {
    val split = text.lastIndexOf('=')
    if (split <= 0) return null
    val id = text.substring(0, split)
    val number = text.substring(split + 1)
    if (!JOINT_POSITION_ID.matches(id)) return null
    if (number.length > MAX_NUMBER_CHARS || !PARAMETER_NUMBER.matches(number)) return null
    val value = number.toDouble()
    return if (value.isFinite()) JointPosition(id, value) else null
}

// `<partId>.<name>=<number>`, split at the last `=` (a part id may contain one). The host checks the key itself.
private fun parseParameterOption(text: String): Pair<String, Double>? {
    val split = text.lastIndexOf('=')
    if (split <= 0) return null
    val number = text.substring(split + 1)
    if (number.length > MAX_NUMBER_CHARS || !PARAMETER_NUMBER.matches(number)) return null
    val value = number.toDouble()
    return if (value.isFinite()) text.substring(0, split) to value else null
}

// `convert <file|dir> --to okf|kts [--out <dir>] [--force] [--recursive] [--output json] [--title <t>] [--tag <t>]...`; any malformed combination -> UsageError.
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
                if (recursive) return givenTwice("convert", "--recursive")
                recursive = true
                i += 1
            }
            "--output" -> {
                if (outputSeen) return givenTwice("convert", "--output")
                val outputValue = rest.getOrNull(i + 1) ?: return missingValue("convert", "--output")
                if (outputValue != "json") return invalidValue("convert", "--output", outputValue)
                outputSeen = true
                jsonOutput = true
                i += 2
            }
            // The value of --title/--tag is taken verbatim, also when it starts with "--".
            "--title" -> {
                if (title != null) return givenTwice("convert", "--title")
                title = rest.getOrNull(i + 1) ?: return missingValue("convert", "--title")
                i += 2
            }
            "--tag" -> {
                tags += rest.getOrNull(i + 1) ?: return missingValue("convert", "--tag")
                i += 2
            }
            "--to" -> {
                if (target != null) return givenTwice("convert", "--to")
                target =
                    when (rest.getOrNull(i + 1)) {
                        "okf" -> ConvertTarget.OKF
                        "kts" -> ConvertTarget.KTS
                        else -> return valueError("convert", "--to", rest.getOrNull(i + 1))
                    }
                i += 2
            }
            "--out" -> {
                if (outDir != null) return givenTwice("convert", "--out")
                outDir = rest.getOrNull(i + 1) ?: return missingValue("convert", "--out")
                i += 2
            }
            "--force" -> {
                force = true
                i += 1
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("--")) return unknownOption("convert", arg)
                if (input != null) return unexpectedArgument("convert", arg)
                input = arg
                i += 1
            }
        }
    }
    val resolvedTarget = target ?: return usageError("convert", "missing --to okf|kts")
    // Checked after the loop so that the order of the flags does not matter.
    if (resolvedTarget == ConvertTarget.KTS &&
        (title != null || tags.isNotEmpty())
    ) {
        return notWith("convert", "--title/--tag", "--to kts")
    }
    return CliCommand.Convert(
        inputPath = input ?: return missingArg("convert", "<file|dir>"),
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
        rest.size == 1 -> unknownOption("desktop", rest[0])
        else -> usageError("desktop", "takes at most one path")
    }

// `drawing <script> --out <file.svg|file.pdf|file.dxf|file.png> [--png-width 800..8000] [--projection first|third|1|3] [--views a,b,c] [--isometric]
// [--sheet A4..A0 [--orientation landscape|portrait]] [--scale auto|1:2|...] [--title-block] [--title T]
// [--drawing-number N] [--owner O] [--creator C] [--approver A] [--date D] [--revision R] [--document-type T]
// [--output json]`;
// each value flag at most once; any malformed combination -> UsageError.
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
    var partsList = false
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--png-width" -> {
                if (pngWidth != null) return givenTwice("drawing", "--png-width")
                pngWidth =
                    parsePngWidth(rest.getOrNull(i + 1))
                        ?: return valueError("drawing", "--png-width", rest.getOrNull(i + 1))
                i += 2
            }
            "--parts-list" -> {
                if (partsList) return givenTwice("drawing", "--parts-list")
                partsList = true
                i += 1
            }
            "--centerlines" -> {
                if (centerlines) return givenTwice("drawing", "--centerlines")
                centerlines = true
                i += 1
            }
            "--section" -> {
                sections +=
                    dev.kstep.geometry.drawing.DrawingSection
                        .parse(rest.getOrNull(i + 1) ?: return missingValue("drawing", "--section"))
                        ?: return invalidValue("drawing", "--section", rest[i + 1])
                if (dev.kstep.geometry.drawing.DrawingSections
                        .validate(sections) != null
                ) {
                    return usageError("drawing", "--section is not valid together with the earlier sections")
                }
                i += 2
            }
            in TitleBlockAccumulator.FLAG_TO_FIELD.keys -> {
                if (!titleBlock.accept(rest[i], rest.getOrNull(i + 1))) {
                    return valueError("drawing", rest[i], rest.getOrNull(i + 1))
                }
                i += 2
            }
            TitleBlockAccumulator.BARE_FLAG -> {
                titleBlock.accept(TitleBlockAccumulator.BARE_FLAG, null)
                i += 1
            }
            "--dimensions" -> {
                if (dimensions != null) return givenTwice("drawing", "--dimensions")
                dimensions =
                    dev.kstep.geometry.drawing.DrawingDimensions
                        .parse(rest.getOrNull(i + 1) ?: return missingValue("drawing", "--dimensions"))
                        ?: return invalidValue("drawing", "--dimensions", rest[i + 1])
                i += 2
            }
            "--sheet" -> {
                if (sheetSize != null) return givenTwice("drawing", "--sheet")
                sheetSize =
                    dev.kstep.geometry.drawing.SheetSize
                        .parse(rest.getOrNull(i + 1) ?: return missingValue("drawing", "--sheet"))
                        ?: return invalidValue("drawing", "--sheet", rest[i + 1])
                i += 2
            }
            "--orientation" -> {
                if (orientation != null) return givenTwice("drawing", "--orientation")
                orientation =
                    dev.kstep.geometry.drawing.SheetOrientation
                        .parse(rest.getOrNull(i + 1) ?: return missingValue("drawing", "--orientation"))
                        ?: return invalidValue("drawing", "--orientation", rest[i + 1])
                i += 2
            }
            "--scale" -> {
                if (scale != null) return givenTwice("drawing", "--scale")
                scale =
                    dev.kstep.geometry.drawing.ScaleChoice
                        .parse(rest.getOrNull(i + 1) ?: return missingValue("drawing", "--scale"))
                        ?: return invalidValue("drawing", "--scale", rest[i + 1])
                i += 2
            }
            "-o", "--out" -> {
                if (outPath != null) return givenTwice("drawing", "--out")
                outPath = rest.getOrNull(i + 1) ?: return missingValue("drawing", "--out")
                i += 2
            }
            "--projection" -> {
                if (projection != null) return givenTwice("drawing", "--projection")
                projection =
                    when (rest.getOrNull(i + 1)?.lowercase()) {
                        "first", "1" -> dev.kstep.geometry.drawing.ProjectionMethod.FIRST_ANGLE
                        "third", "3" -> dev.kstep.geometry.drawing.ProjectionMethod.THIRD_ANGLE
                        else -> return valueError("drawing", "--projection", rest.getOrNull(i + 1))
                    }
                i += 2
            }
            "--views" -> {
                if (views != null) return givenTwice("drawing", "--views")
                val value = rest.getOrNull(i + 1) ?: return missingValue("drawing", "--views")
                val parsed =
                    value.split(',').map {
                        dev.kstep.geometry.drawing.DrawingView
                            .parse(it)
                            ?: return invalidValue("drawing", "--views", it)
                    }
                if (parsed.isEmpty() ||
                    parsed.toSet().size != parsed.size ||
                    parsed.size > 4
                ) {
                    return usageError("drawing", "--views takes one to four different views")
                }
                views = parsed
                i += 2
            }
            "--isometric" -> {
                isometric = true
                i += 1
            }
            "--output" -> {
                if (rest.getOrNull(i + 1) != "json") return valueError("drawing", "--output", rest.getOrNull(i + 1))
                jsonOutput = true
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("-")) return unknownOption("drawing", arg)
                if (scriptPath != null) return unexpectedArgument("drawing", arg)
                scriptPath = arg
                i += 1
            }
        }
    }
    val script = scriptPath ?: return missingArg("drawing", "<script.kstep.kts|file.step>")
    val out = outPath ?: return usageError("drawing", "missing --out <file.svg|file.pdf|file.dxf|file.png>")
    val format =
        dev.kstep.render.drawing.DrawingFormat
            .fromFileName(out) ?: return usageError("drawing", "--out must end in .svg, .pdf, .dxf or .png")
    if (pngWidth != null &&
        format != dev.kstep.render.drawing.DrawingFormat.PNG
    ) {
        return notWith("drawing", "--png-width", "a --out that is not .png")
    }
    val stepInput = StepContainer.isStepName(script)
    if (orientation != null && sheetSize == null) return needs("drawing", "--orientation", "--sheet")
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
            return usageError("drawing", "invalid title block value")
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
        partsList,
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

// Same "any malformed combination -> UsageError, never a partially-filled command" discipline
// as resolveExportCommand above -- deliberately no argument-parsing library (see that function's
// KDoc). Numeric --width/--height values that fail to parse as Int also resolve to UsageError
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
    val standardValuePaths = ArrayList<String>()
    var at: JointPosition? = null
    var i = 0
    while (i < rest.size) {
        when (rest[i]) {
            "--at" -> {
                if (at != null) return givenTwice("render", "--at")
                val value = rest.getOrNull(i + 1) ?: return missingValue("render", "--at")
                at = parseJointPosition(value) ?: return invalidValue("render", "--at", value)
                i += 2
            }
            STANDARD_VALUES -> {
                standardValuePaths += rest.getOrNull(i + 1) ?: return missingValue("render", STANDARD_VALUES)
                i += 2
            }
            "--validate" -> {
                validate = true
                i += 1
            }
            "--tolerance" -> {
                toleranceMm =
                    rest.getOrNull(i + 1)?.toDoubleOrNull()
                        ?: return valueError("render", "--tolerance", rest.getOrNull(i + 1))
                i += 2
            }
            "--require-watertight" -> {
                requireWatertight = true
                i += 1
            }
            "-f", "--format" -> {
                val value = rest.getOrNull(i + 1) ?: return missingValue("render", rest[i])
                format = RenderFormat.parse(value) ?: return invalidValue("render", rest[i], value)
                i += 2
            }
            "-o", "--out" -> {
                outPath = rest.getOrNull(i + 1) ?: return missingValue("render", rest[i])
                i += 2
            }
            "-w", "--width" -> {
                width =
                    rest.getOrNull(i + 1)?.toIntOrNull() ?: return valueError("render", rest[i], rest.getOrNull(i + 1))
                i += 2
            }
            "--height" -> {
                height =
                    rest.getOrNull(i + 1)?.toIntOrNull()
                        ?: return valueError("render", "--height", rest.getOrNull(i + 1))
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
                val value = rest.getOrNull(i + 1) ?: return missingValue("render", "--output")
                if (value != "json") return invalidValue("render", "--output", value)
                jsonOutput = true
                i += 2
            }
            else -> {
                val arg = rest[i]
                if (arg.startsWith("--")) return unknownOption("render", arg)
                if (scriptPath != null) return unexpectedArgument("render", arg)
                scriptPath = arg
                i += 1
            }
        }
    }
    val resolvedScriptPath = scriptPath ?: return missingArg("render", "<script.kstep.kts>")
    // ADR-0218: neither the Part-21 text nor a text card shows a position; refused instead of ignored.
    if (at != null && withStep) return notWith("render", "--at", "--with-step")
    if (at != null && format == RenderFormat.TEXT) return notWith("render", "--at", "-f text")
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
        standardValuePaths = standardValuePaths,
        at = at,
    )
}

// Same "any malformed combination -> UsageError, never a partially-filled command" discipline
// as resolveExportCommand/resolveRenderCommand above. Two mutually exclusive modes (single-file
// via --input/--output, or a whole tree via --input-dir/--output-dir) -- mixing them, giving
// neither, or giving one half of a pair without the other, all resolve to UsageError. This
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
                inputPath = rest.getOrNull(i + 1) ?: return missingValue("asciidoc", "--input")
                i += 2
            }
            "--output" -> {
                outputPath = rest.getOrNull(i + 1) ?: return missingValue("asciidoc", "--output")
                i += 2
            }
            "--input-dir" -> {
                inputDir = rest.getOrNull(i + 1) ?: return missingValue("asciidoc", "--input-dir")
                i += 2
            }
            "--output-dir" -> {
                outputDir = rest.getOrNull(i + 1) ?: return missingValue("asciidoc", "--output-dir")
                i += 2
            }
            "-f", "--format" -> {
                val value = rest.getOrNull(i + 1) ?: return missingValue("asciidoc", rest[i])
                format =
                    when (value.lowercase()) {
                        "svg" -> RenderFormat.SVG
                        "png" -> RenderFormat.PNG
                        else -> return invalidValue("asciidoc", rest[i], value)
                    }
                i += 2
            }
            "-w", "--width" -> {
                width =
                    rest.getOrNull(i + 1)?.toIntOrNull()
                        ?: return valueError("asciidoc", rest[i], rest.getOrNull(i + 1))
                i += 2
            }
            "--height" -> {
                height =
                    rest.getOrNull(i + 1)?.toIntOrNull()
                        ?: return valueError("asciidoc", "--height", rest.getOrNull(i + 1))
                i += 2
            }
            "--require-geometry" -> {
                requireGeometry = true
                i += 1
            }
            "--on-error" -> {
                val value = rest.getOrNull(i + 1) ?: return missingValue("asciidoc", "--on-error")
                onError =
                    when (value.lowercase()) {
                        "fail" -> OnErrorPolicy.FAIL
                        "card" -> OnErrorPolicy.CARD
                        else -> return invalidValue("asciidoc", "--on-error", value)
                    }
                i += 2
            }
            else -> return if (rest[i].startsWith(
                    "-",
                )
            ) {
                unknownOption("asciidoc", rest[i])
            } else {
                unexpectedArgument("asciidoc", rest[i])
            }
        }
    }

    val mode =
        when {
            inputPath != null && inputDir != null -> return notWith("asciidoc", "--input", "--input-dir")
            inputPath != null -> {
                // --input pairs only with --output -- a stray --output-dir alongside it must be
                // rejected, not silently discarded (see this function's own KDoc: "mixing them,
                // giving neither, or giving one half of a pair without the other, all resolve to
                // UsageError" already promised this for the FULL half-mix case, not just the
                // pure inputPath/inputDir mix checked above).
                if (outputDir != null) return notWith("asciidoc", "--output-dir", "--input")
                val resolvedOutput = outputPath ?: return needs("asciidoc", "--input", "--output")
                AsciidocMode.SingleFile(inputPath, resolvedOutput)
            }
            inputDir != null -> {
                // Symmetric guard: --input-dir pairs only with --output-dir.
                if (outputPath != null) return notWith("asciidoc", "--output", "--input-dir")
                val resolvedOutputDir = outputDir ?: return needs("asciidoc", "--input-dir", "--output-dir")
                AsciidocMode.Tree(inputDir, resolvedOutputDir)
            }
            else -> return usageError("asciidoc", "give --input and --output, or --input-dir and --output-dir")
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

/** The real path of `kstep mcp --ffmpeg`, or the end of the process (ADR-0231). */
private fun startFfmpeg(path: String): Path =
    try {
        mcpFfmpegProgram(path, Path.of("").toRealPath())
    } catch (e: MotionVideoException) {
        errLine("kstep mcp: ${e.message}")
        exitProcess(1)
    }

/** The arguments as typed: on Windows read from the real command line (ADR-0244); ends the process if unreadable. */
private fun recoveredArguments(args: Array<String>): Array<String> =
    when (val recovered = CommandLineArguments.recover(args, "dev.kstep.cli.MainKt")) {
        is CommandLineArguments.Result.Ok -> {
            recovered.warning?.let { errLine(it) }
            recovered.args
        }
        is CommandLineArguments.Result.Unreadable -> {
            errLine("kstep: ${recovered.message}")
            exitProcess(USAGE_EXIT_CODE)
        }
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
    val command = resolveCommand(recoveredArguments(args))
    if (NativeDist.isActive() &&
        (
            command is CliCommand.Export ||
                command is CliCommand.ExportTargets ||
                command is CliCommand.Render ||
                command is CliCommand.Drawing ||
                command is CliCommand.Import ||
                command is CliCommand.Verify ||
                command is CliCommand.Bom ||
                command is CliCommand.Interference ||
                command is CliCommand.Motion ||
                command is CliCommand.KlipperConfig ||
                command is CliCommand.PrintJobPrepare ||
                command is CliCommand.MotionVideo
        )
    ) {
        NativeDist.occtHintOrNull()?.let { errLine(it) }
    }
    when (command) {
        is CliCommand.StartMcpServer ->
            runBlocking {
                // Before anything else: a server with an unusable ffmpeg does not start.
                val ffmpeg = command.ffmpegPath?.let { startFfmpeg(it) }
                if (command.allowScripts || command.allowDrawing || command.allowRender || command.allowMotionVideo) {
                    errLine(
                        "run_script/list_parameters/set_parameters/verify/bill_of_materials/interference/motion/" +
                            "list_joints/drawing/render/motion_video run scripts in a supervised subprocess " +
                            "without OS sandbox.",
                    )
                }
                runStdioServerWith(
                    McpCapabilities(
                        scriptRunner = if (command.allowScripts) McpScriptRunner() else null,
                        pmiReader = if (command.allowPmiRead) McpPmiReader() else null,
                        drawingRunner = if (command.allowDrawing) McpDrawingRunner() else null,
                        measureReader = if (command.allowMeasure) McpMeasureReader() else null,
                        renderRunner = if (command.allowRender) McpRenderRunner() else null,
                        verifyRunner = if (command.allowScripts) McpVerifyRunner() else null,
                        standardsList = command.allowStandardsList,
                        bomRunner = if (command.allowScripts) McpBomRunner() else null,
                        interferenceRunner = if (command.allowScripts) McpInterferenceRunner() else null,
                        motionRunner = if (command.allowScripts) McpMotionRunner() else null,
                        motionVideoRunner = if (command.allowMotionVideo) McpMotionVideoRunner(ffmpeg) else null,
                        configurationReader =
                            if (command.allowConfigurationRead) McpConfigurationDataReader() else null,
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
        is CliCommand.Verify -> exitProcess(runVerifyGuarded(command))
        is CliCommand.Bom -> exitProcess(runBomGuarded(command))
        is CliCommand.Interference -> exitProcess(runInterference(command))
        is CliCommand.Motion -> exitProcess(runMotion(command))
        is CliCommand.KlipperConfig -> exitProcess(runKlipperConfigGuarded(command))
        is CliCommand.PrintJobPrepare -> exitProcess(runPrintJobPrepareGuarded(command))
        is CliCommand.MotionVideo -> exitProcess(runMotionVideoGuarded(command))
        is CliCommand.PrintJobApprove -> exitProcess(approvePrintJob(Path.of(command.folder)))
        is CliCommand.PrintJobCheck -> exitProcess(checkPrintJobApproval(Path.of(command.folder)))
        is CliCommand.Standards -> {
            val code = runStandards(command)
            if (code != 0) exitProcess(code)
        }
        is CliCommand.Convert -> {
            val code = runConvert(command)
            if (code != 0) exitProcess(code)
        }
        is CliCommand.Desktop -> {
            val code = runDesktop(command)
            if (code != 0) exitProcess(code)
        }
        CliCommand.ShowVersion -> printVersion()
        CliCommand.ShowUsage -> outLine(USAGE_TEXT)
        is CliCommand.ShowCommandHelp -> outLine(COMMAND_HELP.getValue(command.command))
        is CliCommand.UsageError -> {
            errLine(usageErrorLines(command))
            exitProcess(USAGE_EXIT_CODE)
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
    // ADR-0205: the values files are read and checked before the script runs.
    val standardValues =
        try {
            loadStandardValues(command.standardValuePaths)
        } catch (e: StandardsException) {
            printError(command.jsonOutput, e.toLoadFailure())
        }
    projectWarnings(standardValues, command.scriptPath).forEach { errLine("kstep export: $it") }
    when (val outcome = KStepScriptHost.eval(File(command.scriptPath), command.parameters, standardValues)) {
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
        when (
            val step =
                produceStepText(model, command.requireGeometry, command.kinematics, command.validationProperties)
        ) {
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
    kinematicsNote(model, written = command.kinematics)?.let { errLine(it) }
    geometry?.validationPropertyParts?.takeIf { it > 0 }?.let { errLine(validationPropertiesNote(it)) }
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
                    model.display.clean(e.message.orEmpty()),
                )
            }
        }
    val outPath = command.outPath ?: deriveOutputPath(command.scriptPath)
    // ADR-0188: measured before any closeShapes (the caller closes in `finally`), after the text exists.
    val measurements = if (command.measure) measureModel(model) else null
    // The complete text exists before the file is opened, so a failure above never leaves a
    // partial or truncated output file behind.
    StepFileWriter.write(Path.of(outPath), text, createParentDirectories = false)
    if (command.jsonOutput) {
        // ADR-0194: with a partReport the masses are already in it; twice would strain the worker's output limit.
        val masses = if (command.partReport) null else partMassesJson(model.parts)
        // ADR-0203: likewise already part of the partReport.
        val standards = if (command.partReport) null else standardsJson(model.standardValues, model.parameters)
        val document =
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
                if (command.partReport) put("partReport", partReportJson(model.parts, model.parameters))
                if (masses != null) {
                    put("parts", masses.first)
                    put("partsOmitted", masses.second)
                }
                if (standards != null) put("standards", standards)
            }.toString()
        // ADR-0193: part ids may be non-ASCII and the console charset of the reader is not ours to choose.
        outLine(
            if (command.partReport || masses != null || standards != null) asciiJson(document) else document,
        )
    } else {
        outLine(stepSuccessText(model.roots.size, shapeCount, geometry, outPath))
        partMassLines(model.parts).forEach { outLine(it) }
        standardLines(model.standardValues, model.parameters).forEach { outLine(it) }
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

internal fun errorText(outcome: KStepScriptOutcome): String =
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
                val parameter = outcome.parameter
                if (parameter != null) put("parameter", parameter)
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
