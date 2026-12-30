package dev.kstep.tests

import dev.kstep.asciidoc.OnErrorPolicy
import dev.kstep.cli.AsciidocMode
import dev.kstep.cli.CliCommand
import dev.kstep.cli.ConvertTarget
import dev.kstep.cli.USAGE_TEXT
import dev.kstep.cli.resolveCommand
import dev.kstep.preview.RenderFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

// resolveCommand only -- never main() itself, since main()'s error path calls exitProcess, which
// would tear down this whole test JVM (and every other test running in it) rather than just
// failing one assertion. See kstep-mcp's own KStepMcpServerTest for the "mcp" branch's actual
// end-to-end coverage; that isn't re-tested here.
class CliMainTest :
    StringSpec({
        "no arguments resolves to ShowUsage" {
            resolveCommand(emptyArray()) shouldBe CliCommand.ShowUsage
        }

        "the \"mcp\" argument resolves to StartMcpServer" {
            resolveCommand(arrayOf("mcp")) shouldBe CliCommand.StartMcpServer()
        }

        "each mcp flag opts in to exactly its own tool family, in any order" {
            resolveCommand(arrayOf("mcp", "--allow-scripts")) shouldBe CliCommand.StartMcpServer(allowScripts = true)
            resolveCommand(arrayOf("mcp", "--allow-pmi-read")) shouldBe CliCommand.StartMcpServer(allowPmiRead = true)
            resolveCommand(arrayOf("mcp", "--allow-drawing")) shouldBe CliCommand.StartMcpServer(allowDrawing = true)
            val all = CliCommand.StartMcpServer(allowScripts = true, allowPmiRead = true, allowDrawing = true)
            resolveCommand(arrayOf("mcp", "--allow-drawing", "--allow-scripts", "--allow-pmi-read")) shouldBe all
            resolveCommand(arrayOf("mcp", "--allow-pmi-read", "--allow-drawing", "--allow-scripts")) shouldBe all
            resolveCommand(arrayOf("mcp", "--allow-measure")) shouldBe CliCommand.StartMcpServer(allowMeasure = true)
            resolveCommand(arrayOf("mcp", "--allow-render")) shouldBe CliCommand.StartMcpServer(allowRender = true)
            resolveCommand(arrayOf("mcp", "--allow-render", "--allow-measure")) shouldBe
                CliCommand.StartMcpServer(allowMeasure = true, allowRender = true)
        }

        "--allow-standards-list is a flag of its own, also with the others (ADR-0211)" {
            resolveCommand(arrayOf("mcp", "--allow-standards-list")) shouldBe
                CliCommand.StartMcpServer(allowStandardsList = true)
            resolveCommand(arrayOf("mcp", "--allow-standards-list", "--allow-scripts", "--allow-render")) shouldBe
                CliCommand.StartMcpServer(allowScripts = true, allowRender = true, allowStandardsList = true)
            resolveCommand(
                arrayOf("mcp", "--allow-standards-list", "--allow-standards-list"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("--allow-standards-list", "mcp")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "--allow-motion-video is a flag of its own and --ffmpeg needs it (ADR-0231)" {
            resolveCommand(arrayOf("mcp", "--allow-motion-video")) shouldBe
                CliCommand.StartMcpServer(allowMotionVideo = true)
            resolveCommand(arrayOf("mcp", "--allow-scripts")) shouldBe CliCommand.StartMcpServer(allowScripts = true)
            val with = CliCommand.StartMcpServer(allowMotionVideo = true, ffmpegPath = "/opt/bin/ffmpeg")
            resolveCommand(arrayOf("mcp", "--allow-motion-video", "--ffmpeg", "/opt/bin/ffmpeg")) shouldBe with
            resolveCommand(arrayOf("mcp", "--ffmpeg", "/opt/bin/ffmpeg", "--allow-motion-video")) shouldBe with

            fun message(vararg args: String) =
                resolveCommand(arrayOf("mcp", *args)).shouldBeInstanceOf<CliCommand.UsageError>().message
            message("--ffmpeg", "ffmpeg") shouldBe "--ffmpeg needs --allow-motion-video"
            message("--allow-motion-video", "--ffmpeg") shouldBe "--ffmpeg needs a value"
            message("--allow-motion-video", "--ffmpeg", "a", "--ffmpeg", "b") shouldBe "--ffmpeg given twice"
            message("--allow-motion-video", "--ffmpeg", "") shouldBe "invalid value '' for --ffmpeg"
            message("--allow-motion-video", "--allow-motion-video") shouldBe "--allow-motion-video given twice"
            message("--allow-motion-video", "--ffmpeg=x") shouldBe "unknown option '--ffmpeg=x'"
        }

        "--allow-configuration-read is a flag of its own, also with the others (ADR-0240)" {
            resolveCommand(arrayOf("mcp", "--allow-configuration-read")) shouldBe
                CliCommand.StartMcpServer(allowConfigurationRead = true)
            resolveCommand(arrayOf("mcp", "--allow-configuration-read", "--allow-measure")) shouldBe
                CliCommand.StartMcpServer(allowMeasure = true, allowConfigurationRead = true)
            resolveCommand(
                arrayOf("mcp", "--allow-configuration-read", "--allow-configuration-read"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("--allow-configuration-read", "mcp")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "duplicate, unknown and misplaced mcp flags are a usage error" {
            resolveCommand(arrayOf("mcp", "--allow-script")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("mcp", "--allow-scripts", "--allow-scripts"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("mcp", "--allow-drawing", "--allow-drawing"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("mcp", "--allow-measure", "--allow-measure"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("mcp", "--allow-render", "--allow-render"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("--allow-render", "mcp")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("mcp", "--bogus")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("--allow-scripts", "mcp")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "the \"help\" argument resolves to ShowUsage" {
            resolveCommand(arrayOf("help")) shouldBe CliCommand.ShowUsage
        }

        "the \"--help\" argument resolves to ShowUsage" {
            resolveCommand(arrayOf("--help")) shouldBe CliCommand.ShowUsage
        }

        "an unknown subcommand resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("bogus")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"mcp\" with a trailing extra argument is rejected, not silently accepted" {
            resolveCommand(arrayOf("mcp", "extra")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "two unrelated arguments resolve to UsageError (exit 2)" {
            resolveCommand(arrayOf("foo", "bar")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "a very long garbage argument does not throw and resolves to UsageError (exit 2)" {
            val error = resolveCommand(arrayOf("x".repeat(50_000))).shouldBeInstanceOf<CliCommand.UsageError>()
            (error.message.length < 200) shouldBe true
        }

        "an argument with control/unusual characters does not throw and resolves to UsageError (exit 2)" {
            val weird = "\u0000\n\t\uFFFF"
            val error = resolveCommand(arrayOf(weird)).shouldBeInstanceOf<CliCommand.UsageError>()
            error.message.all { it.code in 0x20..0x7E } shouldBe true
        }

        "a single empty-string argument does not throw and resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents the mcp subcommand" {
            USAGE_TEXT shouldContain "kstep mcp"
        }

        "USAGE_TEXT documents the help subcommand" {
            USAGE_TEXT shouldContain "kstep help"
        }

        "\"export <path>\" with no flags resolves to Export with a null outPath and jsonOutput false" {
            resolveCommand(arrayOf("export", "a.kstep.kts")) shouldBe
                CliCommand.Export(scriptPath = "a.kstep.kts", outPath = null, jsonOutput = false)
        }

        "\"export <path> --out <file>\" resolves to Export with the given outPath" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--out", "b.step")) shouldBe
                CliCommand.Export(scriptPath = "a.kstep.kts", outPath = "b.step", jsonOutput = false)
        }

        "\"export <path> --output json\" resolves to Export with jsonOutput true" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--output", "json")) shouldBe
                CliCommand.Export(scriptPath = "a.kstep.kts", outPath = null, jsonOutput = true)
        }

        "\"export\" parses --out and --output json together, in any order" {
            resolveCommand(arrayOf("export", "--output", "json", "--out", "b.step", "a.kstep.kts")) shouldBe
                CliCommand.Export(scriptPath = "a.kstep.kts", outPath = "b.step", jsonOutput = true)
        }

        "\"export <path> --require-geometry\" resolves to Export with requireGeometry true" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--require-geometry")) shouldBe
                CliCommand.Export(
                    scriptPath = "a.kstep.kts",
                    outPath = null,
                    jsonOutput = false,
                    requireGeometry = true,
                )
        }

        "export --require-geometry combines with --validate, --out and --output json in any order" {
            resolveCommand(
                arrayOf(
                    "export",
                    "--output",
                    "json",
                    "--require-geometry",
                    "a.kstep.kts",
                    "--validate",
                    "--out",
                    "o.step",
                ),
            ) shouldBe
                CliCommand.Export(
                    scriptPath = "a.kstep.kts",
                    outPath = "o.step",
                    jsonOutput = true,
                    validate = true,
                    requireGeometry = true,
                )
        }

        "export --require-geometry=true (a valued form) resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("export", "a.kstep.kts", "--require-geometry=true"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents the export --require-geometry flag" {
            USAGE_TEXT shouldContain "Fail (exit 1), writing nothing, unless the script's geometry"
        }

        "\"export <path> --validate\" resolves to Export with validate true" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--validate")) shouldBe
                CliCommand.Export(scriptPath = "a.kstep.kts", outPath = null, jsonOutput = false, validate = true)
        }

        "\"export\" parses --validate together with --out and --output json, in any order" {
            resolveCommand(
                arrayOf("export", "--validate", "--output", "json", "a.kstep.kts", "--out", "b.step"),
            ) shouldBe
                CliCommand.Export(scriptPath = "a.kstep.kts", outPath = "b.step", jsonOutput = true, validate = true)
        }

        "\"export --validate\" without a script path resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("export", "--validate")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"export --validate=true\" resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("export", "a.kstep.kts", "--validate=true"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents --validate" {
            USAGE_TEXT shouldContain "--validate"
        }

        "\"export\" with no script path resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("export")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"export\" with only flags and no script path resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("export", "--out", "b.step")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"export <path> --out\" with no value resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--out")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"export <path> --output\" with no value resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--output")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"export <path> --output xml\" (an unknown --output value) resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("export", "a.kstep.kts", "--output", "xml"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"export <path> --bogus\" (an unknown flag) resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--bogus")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"export\" with two positional script paths resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "b.kstep.kts")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents the export subcommand" {
            USAGE_TEXT shouldContain "kstep export"
        }

        "\"render <path>\" with no flags resolves to Render with defaults" {
            resolveCommand(arrayOf("render", "a.kstep.kts")) shouldBe
                CliCommand.Render(
                    scriptPath = "a.kstep.kts",
                    format = RenderFormat.AUTO,
                    outPath = null,
                    width = 1024,
                    height = 768,
                    withStep = false,
                    requireGeometry = false,
                    jsonOutput = false,
                )
        }

        "\"render\" parses -f/-o/-w/--height/--with-step/--require-geometry/--output json together" {
            resolveCommand(
                arrayOf(
                    "render",
                    "a.kstep.kts",
                    "-f",
                    "png",
                    "-o",
                    "b.png",
                    "-w",
                    "800",
                    "--height",
                    "600",
                    "--with-step",
                    "--require-geometry",
                    "--output",
                    "json",
                ),
            ) shouldBe
                CliCommand.Render(
                    scriptPath = "a.kstep.kts",
                    format = RenderFormat.PNG,
                    outPath = "b.png",
                    width = 800,
                    height = 600,
                    withStep = true,
                    requireGeometry = true,
                    jsonOutput = true,
                )
        }

        "\"render\" accepts the long --format/--out flag spellings too" {
            resolveCommand(arrayOf("render", "a.kstep.kts", "--format", "svg", "--out", "b.svg")) shouldBe
                CliCommand.Render(
                    scriptPath = "a.kstep.kts",
                    format = RenderFormat.SVG,
                    outPath = "b.svg",
                    width = 1024,
                    height = 768,
                    withStep = false,
                    requireGeometry = false,
                    jsonOutput = false,
                )
        }

        "\"render\" with no script path resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("render")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"render <path> -f glb\" resolves to Render with format GLB" {
            resolveCommand(arrayOf("render", "a.kstep.kts", "-f", "glb")) shouldBe
                CliCommand.Render(
                    scriptPath = "a.kstep.kts",
                    format = RenderFormat.GLB,
                    outPath = null,
                    width = 1024,
                    height = 768,
                    withStep = false,
                    requireGeometry = false,
                    jsonOutput = false,
                )
        }

        "\"render <path> --format bogus\" resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("render", "a.kstep.kts", "--format", "bogus"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"render <path> --format gltf2\" (not a recognized alias) resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("render", "a.kstep.kts", "--format", "gltf2"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"render <path> --width notanumber\" resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("render", "a.kstep.kts", "--width", "notanumber"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"render <path> --out\" with no value resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("render", "a.kstep.kts", "--out")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"render <path> --bogus\" (an unknown flag) resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("render", "a.kstep.kts", "--bogus")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"render\" with two positional script paths resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("render", "a.kstep.kts", "b.kstep.kts")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents the render subcommand" {
            USAGE_TEXT shouldContain "kstep render"
        }

        "\"asciidoc --input a.adoc --output b.adoc\" resolves to Asciidoc single-file mode with defaults" {
            resolveCommand(arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc")) shouldBe
                CliCommand.Asciidoc(
                    mode = AsciidocMode.SingleFile("a.adoc", "b.adoc"),
                    format = RenderFormat.SVG,
                    width = 1024,
                    height = 768,
                    requireGeometry = false,
                    onError = OnErrorPolicy.FAIL,
                )
        }

        "\"asciidoc --input-dir in --output-dir out\" resolves to Asciidoc tree mode" {
            resolveCommand(arrayOf("asciidoc", "--input-dir", "in", "--output-dir", "out")) shouldBe
                CliCommand.Asciidoc(
                    mode = AsciidocMode.Tree("in", "out"),
                    format = RenderFormat.SVG,
                    width = 1024,
                    height = 768,
                    requireGeometry = false,
                    onError = OnErrorPolicy.FAIL,
                )
        }

        "\"asciidoc\" parses -f/-w/--height/--require-geometry/--on-error together" {
            resolveCommand(
                arrayOf(
                    "asciidoc",
                    "--input",
                    "a.adoc",
                    "--output",
                    "b.adoc",
                    "-f",
                    "png",
                    "-w",
                    "800",
                    "--height",
                    "600",
                    "--require-geometry",
                    "--on-error",
                    "card",
                ),
            ) shouldBe
                CliCommand.Asciidoc(
                    mode = AsciidocMode.SingleFile("a.adoc", "b.adoc"),
                    format = RenderFormat.PNG,
                    width = 800,
                    height = 600,
                    requireGeometry = true,
                    onError = OnErrorPolicy.CARD,
                )
        }

        "\"asciidoc\" with both --input and --input-dir resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--input-dir", "in", "--output-dir", "out"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc\" with neither --input nor --input-dir resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("asciidoc")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc --input a.adoc\" without --output resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("asciidoc", "--input", "a.adoc")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc --input-dir in\" without --output-dir resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("asciidoc", "--input-dir", "in")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc --input a.adoc --output b.adoc --output-dir out\" resolves ShowUsage, not discarding --output-dir" {
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--output-dir", "out"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc --input-dir in --output-dir out --output x.adoc\" resolves to ShowUsage, not discarding --output" {
            resolveCommand(
                arrayOf("asciidoc", "--input-dir", "in", "--output-dir", "out", "--output", "x.adoc"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc\" with --format auto/text/glb/gltf all resolve to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--format", "auto"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--format", "text"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--format", "glb"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--format", "gltf"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc\" with --format png is accepted" {
            resolveCommand(arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--format", "png")) shouldBe
                CliCommand.Asciidoc(
                    mode = AsciidocMode.SingleFile("a.adoc", "b.adoc"),
                    format = RenderFormat.PNG,
                    width = 1024,
                    height = 768,
                    requireGeometry = false,
                    onError = OnErrorPolicy.FAIL,
                )
        }

        "\"asciidoc\" with an unknown --on-error value resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--on-error", "bogus"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc\" with a non-numeric --width resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--width", "notanumber"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc\" with a stray positional argument resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "extra"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc --input\" with no value resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("asciidoc", "--input")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "\"asciidoc\" with an unknown flag resolves to UsageError (exit 2)" {
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--bogus"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents the asciidoc subcommand" {
            USAGE_TEXT shouldContain "kstep asciidoc"
        }

        "\"import\" with a path resolves to Import with defaults" {
            resolveCommand(arrayOf("import", "a.step")) shouldBe
                CliCommand.Import(
                    "a.step",
                    jsonOutput = false,
                    validate = false,
                    renderOut = null,
                    width = 1024,
                    height = 768,
                )
        }

        "\"import\" accepts --output json, --validate, --render and sizes in any order" {
            resolveCommand(
                arrayOf(
                    "import",
                    "--validate",
                    "a.step",
                    "--output",
                    "json",
                    "--render",
                    "o.glb",
                    "-w",
                    "640",
                    "--height",
                    "480",
                ),
            ) shouldBe
                CliCommand.Import(
                    "a.step",
                    jsonOutput = true,
                    validate = true,
                    renderOut = "o.glb",
                    width = 640,
                    height = 480,
                )
        }

        "\"import --render\" accepts svg, png and glb extensions only" {
            for (ext in listOf("svg", "png", "glb")) {
                (resolveCommand(arrayOf("import", "a.step", "--render", "o.$ext")) is CliCommand.Import) shouldBe true
            }
            for (bad in listOf("o.txt", "o.step", "o", "o.gltf")) {
                resolveCommand(arrayOf("import", "a.step", "--render", bad)).shouldBeInstanceOf<CliCommand.UsageError>()
            }
        }

        "\"import --render\" rejects an out-of-range image size for svg and png as a usage error" {
            for (ext in listOf("svg", "png")) {
                val out = "o.$ext"
                resolveCommand(
                    arrayOf("import", "a.step", "--render", out, "-w", "5"),
                ).shouldBeInstanceOf<CliCommand.UsageError>()
                resolveCommand(
                    arrayOf("import", "a.step", "--render", out, "--height", "5000"),
                ).shouldBeInstanceOf<CliCommand.UsageError>()
                resolveCommand(
                    arrayOf("import", "a.step", "--render", out, "-w", "4096", "--height", "4096"),
                ).shouldBeInstanceOf<CliCommand.UsageError>()
                (resolveCommand(arrayOf("import", "a.step", "--render", out, "-w", "16")) is CliCommand.Import) shouldBe
                    true
            }
        }

        "\"import --render o.glb\" ignores the image size: no usage error for any value" {
            (
                resolveCommand(
                    arrayOf("import", "a.step", "--render", "o.glb", "-w", "8000"),
                ) is CliCommand.Import
            ) shouldBe
                true
            (
                resolveCommand(
                    arrayOf("import", "a.step", "--render", "o.glb", "--height", "1"),
                ) is CliCommand.Import
            ) shouldBe
                true
        }

        "\"import\" without a path, with two paths, or with a bad flag resolves to UsageError (exit 2)" {
            resolveCommand(arrayOf("import")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("import", "a.step", "b.step")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("import", "a.step", "--bogus")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("import", "a.step", "--output")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("import", "a.step", "--output", "xml")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("import", "a.step", "--render")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(arrayOf("import", "a.step", "--width", "wide")).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents the import subcommand" {
            USAGE_TEXT shouldContain "kstep import <file.step>"
            USAGE_TEXT shouldContain "--render <out.svg|out.png|out.glb>"
        }
        "convert resolves its flags" {
            resolveCommand(arrayOf("convert", "a.kstep.kts", "--to", "okf")) shouldBe
                CliCommand.Convert("a.kstep.kts", ConvertTarget.OKF, null, false)
            resolveCommand(arrayOf("convert", "--to", "kts", "n.md", "--out", "d", "--force")) shouldBe
                CliCommand.Convert("n.md", ConvertTarget.KTS, "d", true)
        }

        "convert resolves output json, title and tags" {
            resolveCommand(
                arrayOf(
                    "convert",
                    "a.kstep.kts",
                    "--to",
                    "okf",
                    "--output",
                    "json",
                    "--title",
                    "--x",
                    "--tag",
                    "a",
                    "--tag",
                    "b",
                ),
            ) shouldBe
                CliCommand.Convert("a.kstep.kts", ConvertTarget.OKF, null, false, true, "--x", listOf("a", "b"))
            resolveCommand(arrayOf("convert", "d", "--to", "kts", "--output", "json")) shouldBe
                CliCommand.Convert("d", ConvertTarget.KTS, null, false, true, null, emptyList())
        }

        "convert with malformed new flags resolves to UsageError (exit 2)" {
            val bad =
                listOf(
                    arrayOf("convert", "a", "--to", "okf", "--output"),
                    arrayOf("convert", "a", "--to", "okf", "--output", "xml"),
                    arrayOf("convert", "a", "--to", "okf", "--output", "json", "--output", "json"),
                    arrayOf("convert", "a", "--to", "okf", "--title"),
                    arrayOf("convert", "a", "--to", "okf", "--title", "x", "--title", "y"),
                    arrayOf("convert", "a", "--to", "okf", "--tag"),
                    arrayOf("convert", "a", "--to", "kts", "--title", "x"),
                    arrayOf("convert", "a", "--to", "kts", "--tag", "x"),
                    arrayOf("convert", "a", "--tag", "x", "--title", "y", "--to", "kts"),
                )
            for (args in bad) resolveCommand(args).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "convert with malformed arguments resolves to UsageError (exit 2)" {
            val bad =
                listOf(
                    arrayOf("convert", "a.kstep.kts"),
                    arrayOf("convert", "a.kstep.kts", "--to", "xml"),
                    arrayOf("convert", "a.kstep.kts", "--to"),
                    arrayOf("convert", "a.kstep.kts", "--to", "okf", "--bogus"),
                    arrayOf("convert", "a", "b", "--to", "okf"),
                    arrayOf("convert", "--to", "okf"),
                    arrayOf("convert", "a", "--to", "okf", "--to", "kts"),
                    arrayOf("convert", "a", "--to", "okf", "--out"),
                )
            for (args in bad) resolveCommand(args).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents convert" {
            USAGE_TEXT shouldContain "kstep convert <file|dir> --to okf|kts"
            USAGE_TEXT shouldContain "--output json"
            USAGE_TEXT shouldContain "--title <text>"
            USAGE_TEXT shouldContain "--tag <tag>"
        }
        "render parses --validate, alone and combined with -f glb and --output json" {
            resolveCommand(
                arrayOf("render", "a.kstep.kts", "--validate"),
            ).shouldBeInstanceOf<CliCommand.Render>().validate shouldBe
                true
            resolveCommand(arrayOf("render", "a.kstep.kts")).shouldBeInstanceOf<CliCommand.Render>().validate shouldBe
                false
            val combined =
                resolveCommand(arrayOf("render", "a.kstep.kts", "--validate", "-f", "glb", "--output", "json"))
                    .shouldBeInstanceOf<CliCommand.Render>()
            combined.validate shouldBe true
            combined.format shouldBe RenderFormat.GLB
            combined.jsonOutput shouldBe true
        }

        "render --validate without a script and a valued --validate=true resolve to ShowUsage" {
            resolveCommand(arrayOf("render", "--validate")).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("render", "a.kstep.kts", "--validate=true"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "asciidoc parses --validate in single-file and tree mode" {
            resolveCommand(arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--validate"))
                .shouldBeInstanceOf<CliCommand.Asciidoc>()
                .validate shouldBe true
            resolveCommand(arrayOf("asciidoc", "--input-dir", "in", "--output-dir", "out", "--validate"))
                .shouldBeInstanceOf<CliCommand.Asciidoc>()
                .validate shouldBe true
            resolveCommand(arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc"))
                .shouldBeInstanceOf<CliCommand.Asciidoc>()
                .validate shouldBe false
            resolveCommand(
                arrayOf("asciidoc", "--input", "a.adoc", "--output", "b.adoc", "--validate=true"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "USAGE_TEXT documents --validate under render and asciidoc" {
            val renderPart = USAGE_TEXT.substringAfter("kstep render").substringBefore("kstep import")
            renderPart shouldContain "--validate"
            val asciidocPart = USAGE_TEXT.substringAfter("kstep asciidoc").substringBefore("kstep convert")
            asciidocPart shouldContain "--validate"
        }

        "drawing resolves its flags, and any malformed combination is a usage error" {
            resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "a.svg")) shouldBe
                CliCommand.Drawing("a.kstep.kts", "a.svg", null, null, false, false)
            resolveCommand(
                arrayOf(
                    "drawing",
                    "a.kstep.kts",
                    "--out",
                    "a.SVG",
                    "--projection",
                    "third",
                    "--views",
                    "front,Top",
                    "--isometric",
                    "--output",
                    "json",
                ),
            ) shouldBe
                CliCommand.Drawing(
                    "a.kstep.kts",
                    "a.SVG",
                    dev.kstep.geometry.drawing.ProjectionMethod.THIRD_ANGLE,
                    listOf(dev.kstep.geometry.drawing.DrawingView.FRONT, dev.kstep.geometry.drawing.DrawingView.TOP),
                    true,
                    true,
                )
            // A STEP input is recognised by its ending (ADR-0167), in any case; a script is never read as STEP.
            listOf("a.step", "a.STP", "dir/part.Step").forEach {
                (resolveCommand(arrayOf("drawing", it, "-o", "a.svg")) as CliCommand.Drawing).stepInput shouldBe true
            }
            (resolveCommand(arrayOf("drawing", "a.kstep.kts", "-o", "a.svg")) as CliCommand.Drawing).stepInput shouldBe
                false
            (resolveCommand(arrayOf("drawing", "a.kts", "-o", "a.svg", "--projection", "1")) as CliCommand.Drawing)
                .projection shouldBe dev.kstep.geometry.drawing.ProjectionMethod.FIRST_ANGLE
            val bad =
                listOf(
                    arrayOf("drawing"),
                    arrayOf("drawing", "a.kts"),
                    arrayOf("drawing", "--out", "a.svg"),
                    arrayOf("drawing", "a.kts", "--out", "a.gif"),
                    arrayOf("drawing", "a.kts", "--out"),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--projection", "second"),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--projection"),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--views", "front,bottom"),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--views", "front,front"),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--views", ""),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--output", "xml"),
                    arrayOf("drawing", "a.kts", "b.kts", "--out", "a.svg"),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--out", "b.svg"),
                    arrayOf("drawing", "a.kts", "--out", "a.svg", "--bogus"),
                )
            bad.forEach { resolveCommand(it).shouldBeInstanceOf<CliCommand.UsageError>() }
        }
        "export --measure is parsed and combines with --validate and --output json" {
            resolveCommand(arrayOf("export", "a.kstep.kts", "--measure")) shouldBe
                CliCommand.Export("a.kstep.kts", null, jsonOutput = false, measure = true)
            val command =
                resolveCommand(arrayOf("export", "--measure", "--validate", "--output", "json", "a.kstep.kts"))
                    .shouldBeInstanceOf<CliCommand.Export>()
            command.measure shouldBe true
            command.validate shouldBe true
            command.jsonOutput shouldBe true
            resolveCommand(arrayOf("export", "a.kstep.kts")).shouldBeInstanceOf<CliCommand.Export>().measure shouldBe
                false
        }

        "export --measure with a target is a usage error" {
            resolveCommand(
                arrayOf("export", "a.kstep.kts", "--measure", "--target", "step"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolveCommand(
                arrayOf("export", "a.kstep.kts", "--measure", "--all-targets"),
            ).shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "the usage text documents --measure" {
            USAGE_TEXT shouldContain "--measure"
        }

        // ADR-0205.
        "--standard-values is repeatable for verify, export and render" {
            val two = arrayOf("--standard-values", "a.json", "--standard-values", "b.json")
            val expected = listOf("a.json", "b.json")
            resolveCommand(arrayOf("verify", "v.kstep.kts", *two))
                .shouldBeInstanceOf<CliCommand.Verify>()
                .standardValuePaths shouldBe expected
            resolveCommand(arrayOf("export", "v.kstep.kts", *two))
                .shouldBeInstanceOf<CliCommand.Export>()
                .standardValuePaths shouldBe expected
            resolveCommand(arrayOf("export", "v.kstep.kts", "--all-targets", *two))
                .shouldBeInstanceOf<CliCommand.ExportTargets>()
                .standardValuePaths shouldBe expected
            resolveCommand(arrayOf("render", "v.kstep.kts", *two))
                .shouldBeInstanceOf<CliCommand.Render>()
                .standardValuePaths shouldBe expected
        }

        "--standard-values without a value, with '=' or for mcp is a usage error without the path" {
            for (command in listOf("verify", "export", "render")) {
                resolveCommand(arrayOf(command, "v.kstep.kts", "--standard-values"))
                    .shouldBeInstanceOf<CliCommand.UsageError>()
                val joined = arrayOf(command, "v.kstep.kts", "--standard-values=SECRETPATH.json")
                resolveCommand(joined).toString().contains("SECRETPATH") shouldBe false
                resolveCommand(joined).shouldBeInstanceOf<CliCommand.UsageError>()
            }
            for (args in listOf(listOf("--standard-values", "SECRETPATH"), listOf("--standard-values=SECRETPATH"))) {
                val error = resolveCommand(arrayOf("mcp", *args.toTypedArray()))
                error.shouldBeInstanceOf<CliCommand.UsageError>()
                error.toString() shouldContain "values files are never loaded over MCP"
                error.toString().contains("SECRETPATH") shouldBe false
            }
        }
    })
