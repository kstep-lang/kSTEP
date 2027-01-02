package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** Usage errors, per-command help and the golden usage text (ADR-0189 D1). */
class UsageErrorTest :
    StringSpec({
        fun resolve(vararg args: String): CliCommand = resolveCommand(arrayOf(*args))

        fun usageError(vararg args: String): CliCommand.UsageError =
            resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>()

        "every command answers --help and -h with its own help block" {
            COMMAND_HELP.keys.toList() shouldBe
                listOf(
                    "mcp",
                    "export",
                    "render",
                    "import",
                    "asciidoc",
                    "convert",
                    "drawing",
                    "desktop",
                    "verify",
                    "standards",
                    "bom",
                    "interference",
                    "motion",
                    "klipper-config",
                    "print-job",
                    "motion-video",
                )
            for (cmd in COMMAND_HELP.keys) {
                for (flag in listOf("--help", "-h")) {
                    resolve(cmd, flag) shouldBe CliCommand.ShowCommandHelp(cmd)
                }
                val block = COMMAND_HELP.getValue(cmd)
                block shouldContain "kstep $cmd"
                for (other in COMMAND_HELP.keys - cmd) {
                    block.lines().first().contains("kstep $other ") shouldBe false
                }
            }
        }

        "help wins over every other error, in any position" {
            resolve("export", "--help", "--bogus") shouldBe CliCommand.ShowCommandHelp("export")
            resolve("export", "--bogus", "--help") shouldBe CliCommand.ShowCommandHelp("export")
            resolve("drawing", "--out", "--out", "-h") shouldBe CliCommand.ShowCommandHelp("drawing")
            // The documented consequence: help also wins over a value that would be taken verbatim.
            resolve("convert", "x", "--to", "okf", "--title", "--help") shouldBe CliCommand.ShowCommandHelp("convert")
        }

        "a -- terminator ends the search for help (the parsers do not know it and reject it)" {
            usageError("export", "a.kstep.kts", "--", "--help") shouldBe
                CliCommand.UsageError("export", "unknown option '--'")
        }

        "the unknown command is reported without a command name" {
            val e = usageError("bogus")
            e.command shouldBe null
            e.message shouldBe "unknown command 'bogus'"
            usageError("--help", "export").command shouldBe null
        }

        "malformed commands name the reason" {
            usageError("export", "s.kstep.kts", "--bogus") shouldBe
                CliCommand.UsageError("export", "unknown option '--bogus'")
            usageError(
                "export",
                "s.kstep.kts",
                "--out",
                "a",
                "--out-dir",
                "b",
                "--out-dir",
                "c",
                "--all-targets",
            ) shouldBe
                CliCommand.UsageError("export", "--out-dir given twice")
            usageError("export", "s", "--out") shouldBe CliCommand.UsageError("export", "--out needs a value")
            usageError("drawing", "s", "--out", "x.svg", "--orientation", "landscape") shouldBe
                CliCommand.UsageError("drawing", "--orientation needs --sheet")
            usageError("export") shouldBe CliCommand.UsageError("export", "missing <script.kstep.kts>")
            usageError("mcp", "--allow-scripts", "--allow-scripts") shouldBe
                CliCommand.UsageError("mcp", "--allow-scripts given twice")
            usageError("mcp", "--nope") shouldBe CliCommand.UsageError("mcp", "unknown option '--nope'")
            usageError("render", "s", "--width", "abc") shouldBe
                CliCommand.UsageError("render", "invalid value 'abc' for --width")
            usageError("export", "a", "b") shouldBe CliCommand.UsageError("export", "unexpected argument 'b'")
            usageError("convert", "x", "--to", "pdf") shouldBe
                CliCommand.UsageError("convert", "invalid value 'pdf' for --to")
            usageError("import", "f.step", "--render", "o.txt") shouldBe
                CliCommand.UsageError("import", "invalid value 'o.txt' for --render")
        }

        "valid commands are not usage errors" {
            resolve("export", "a.kstep.kts", "--out", "b.step").shouldBeInstanceOf<CliCommand.Export>()
            resolve("render", "a.kstep.kts", "--format", "svg").shouldBeInstanceOf<CliCommand.Render>()
            resolve("convert", "a.md", "--to", "kts").shouldBeInstanceOf<CliCommand.Convert>()
            resolve("mcp", "--allow-scripts").shouldBeInstanceOf<CliCommand.StartMcpServer>()
            resolve("import", "a.step").shouldBeInstanceOf<CliCommand.Import>()
            resolve("desktop") shouldBe CliCommand.Desktop(null)
        }

        "shown cuts, replaces control characters and marks the cut" {
            shown("x".repeat(100)) shouldBe "x".repeat(64) + "\u2026"
            shown("\u001b[31m") shouldBe "?[31m"
            shown("ok") shouldBe "ok"
            shown("x".repeat(64)) shouldBe "x".repeat(64)
            shown("\u00e4\u0000") shouldBe "??"
        }

        "echoed hostile input stays short and printable" {
            val e = usageError("export", "s.kstep.kts", "\u001b]0;x\u0007".repeat(40), "--out", "a")
            e.message.all { it.code in 0x20..0x7E || it == '\u2026' } shouldBe true
            (e.message.length < 120) shouldBe true
            val long = usageError("x".repeat(50_000))
            (long.message.length < 120) shouldBe true
        }

        "usageErrorLines has two forms" {
            usageErrorLines(CliCommand.UsageError("export", "--out needs a value")) shouldBe
                "kstep export: --out needs a value\nTry 'kstep export --help'."
            usageErrorLines(CliCommand.UsageError(null, "unknown command 'x'")) shouldBe
                "kstep: unknown command 'x'\nTry 'kstep --help'."
        }

        "the usage text is the pre-S7 text plus exactly the new footer lines" {
            val before =
                UsageErrorTest::class.java
                    .getResourceAsStream(
                        "/usage-before-s7.txt",
                    )!!
                    .readBytes()
                    .toString(Charsets.UTF_8)
            val beforeLines = before.lines()
            // ADR-0192 adds the two --set lines inside the export block; the fixture stays the pre-S7 text.
            val setLines =
                listOf(
                    "      --set <part>.<name>=<number>         Override a part parameter (by param) of the script; repeatable,",
                    "                                            also with --target/--all-targets",
                )
            // ADR-0193 adds one line to the mcp block.
            val mcpLine =
                "                                            (experimental: --allow-scripts also adds list_parameters, set_parameters, verify, bill_of_materials, interference, motion, list_joints)"
            USAGE_TEXT.lines().count { it == mcpLine } shouldBe 1
            // ADR-0211 adds the flag of standards_list to the mcp block.
            val standardsListLines =
                listOf(
                    "            [--allow-standards-list]",
                    "                                            (experimental: --allow-standards-list adds standards_list, which lists rule",
                    "                                            packages and skeletons of the folder, without any value)",
                )
            standardsListLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0231 adds the flags of motion_video to the mcp block.
            val motionVideoMcpLines =
                listOf(
                    "                                            (experimental: --allow-motion-video [--ffmpeg <program>] adds motion_video, which",
                    "                                            runs scripts as local code and writes a new folder of pictures; with --ffmpeg",
                    "                                            also motion.mp4)",
                )
            motionVideoMcpLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0240 adds the flag of read_configuration to the mcp block.
            val configurationLines =
                listOf(
                    "                                            (experimental: --allow-configuration-read adds read_configuration, which reads",
                    "                                            revisions, approvals (personal data) and changes of a STEP file, runs no code)",
                )
            configurationLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0215 adds the two --parts-list lines to the drawing block.
            val partsListLines =
                listOf(
                    "      --parts-list                         Draw a parts list above the title block (assembly scripts only; needs --sheet",
                    "                                            or sheet(...)).",
                )
            partsListLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0234 adds two lines about the REV. default to the drawing block.
            val revisionLines =
                listOf(
                    "                                            Without --revision, REV. shows the revision the script declares for the",
                    "                                            one thing drawn (experimental)",
                )
            revisionLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0198 adds the verify block, between the last old command and the footer.
            val verifyBlock = COMMAND_HELP.getValue("verify")
            USAGE_TEXT.split(verifyBlock).size shouldBe 2
            // ADR-0205 adds the same two --standard-values lines to the export and the render block.
            // ADR-0207 adds the standards block, taken out like the verify block.
            val standardsBlock = COMMAND_HELP.getValue("standards")
            USAGE_TEXT.split(standardsBlock).size shouldBe 2
            // ADR-0212 adds the bom block, taken out first: it has the --standard-values lines too.
            val bomBlock = COMMAND_HELP.getValue("bom")
            USAGE_TEXT.split(bomBlock).size shouldBe 2
            // ADR-0216 adds the interference block and one footer line about the exit codes 3 and 4.
            val interferenceBlock = COMMAND_HELP.getValue("interference")
            USAGE_TEXT.split(interferenceBlock).size shouldBe 2
            // ADR-0219 adds the motion block and one footer line about its exit codes.
            val motionBlock = COMMAND_HELP.getValue("motion")
            USAGE_TEXT.split(motionBlock).size shouldBe 2
            // ADR-0220 adds the klipper-config block, without a footer line.
            val klipperBlock = COMMAND_HELP.getValue("klipper-config")
            USAGE_TEXT.split(klipperBlock).size shouldBe 2
            // ADR-0222 adds the print-job block and one footer line about its exit codes.
            val printJobBlock = COMMAND_HELP.getValue("print-job")
            USAGE_TEXT.split(printJobBlock).size shouldBe 2
            // ADR-0228 adds the motion-video block, without a footer line.
            val motionVideoBlock = COMMAND_HELP.getValue("motion-video")
            USAGE_TEXT.split(motionVideoBlock).size shouldBe 2
            val old =
                USAGE_TEXT
                    .replace(motionVideoBlock, "")
                    .replace(printJobBlock, "")
                    .replace(klipperBlock, "")
                    .replace(motionBlock, "")
                    .replace(interferenceBlock, "")
                    .replace(bomBlock, "")
                    .replace(verifyBlock, "")
                    .replace(standardsBlock, "")
            // ADR-0218 adds the --at lines to the render block (those of interference leave with its block).
            val atLines =
                listOf(
                    "          --at <joint>=<value>             Show one position of a mechanism { } (experimental): mm for a",
                    "                                            prismatic joint, else degrees, the other independent joints at 0;",
                    "                                            needs rendered geometry; not with --with-step or -f text",
                )
            atLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0221 adds the two --kinematics lines to the export block.
            val kinematicsLines =
                listOf(
                    "      --kinematics                         Also write the mechanisms into the STEP file (experimental; needs",
                    "                                            geometry for every component; drive(...) is not written)",
                )
            kinematicsLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0223 adds the two --validation-properties lines to the export block.
            val validationLines =
                listOf(
                    "      --validation-properties              Also write volume, area and centroid of every part into the STEP",
                    "                                            file (experimental; needs geometry)",
                )
            validationLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            val valueLines =
                listOf(
                    "      --standard-values <file.json>        rule-values/0 file for a rule skeleton of standards { }; repeatable,",
                    "                                            at most 16; read once, never searched for (experimental)",
                )
            valueLines.forEach { line -> old.lines().count { it == line } shouldBe 2 }
            // ADR-0241 names .stpZ: two added lines, and two lines that changed.
            val compressedLines =
                listOf(
                    "                                            ending in .stpZ is written as a ZIP-compressed STEP file",
                    "                                            (a .stpZ file, ZIP or gzip, is decompressed in memory)",
                )
            compressedLines.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            val outLine =
                "      --out <file.step>                    " + "Output path (default: derived from the script name)"
            val stepLine = "                                            shape or assembly, or from a STEP file "
            val changedByCompression =
                mapOf(
                    "$outLine; a name" to outLine,
                    "$stepLine(.step/.stp/.stpZ, read in a supervised" to
                        "$stepLine(.step/.stp, read in a supervised",
                )
            changedByCompression.keys.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            // ADR-0244 rewords two lines about non-ASCII text on the title block flags (no code page any more).
            val titleIndent = "      --approver <text> --date <text>       "
            val before244 = before.lines()
            val changedByArguments =
                mapOf(
                    USAGE_TEXT.lines().single { it.endsWith("document type. PDF holds WinAnsi") } to
                        before244.single { it.endsWith("document type. Non-ASCII text") },
                    "${titleIndent}and DXF ASCII, other characters become \"?\". A title block given here" to
                        before244.single { it.startsWith("${titleIndent}on Windows") },
                )
            changedByArguments.keys.forEach { line -> USAGE_TEXT.lines().count { it == line } shouldBe 1 }
            val allLines =
                old.lines().map { changedByCompression[it] ?: changedByArguments[it] ?: it }.filterNot {
                    it == mcpLine ||
                        it in compressedLines ||
                        it in standardsListLines ||
                        it in motionVideoMcpLines ||
                        it in configurationLines ||
                        it in valueLines ||
                        it in atLines ||
                        it in kinematicsLines ||
                        it in validationLines ||
                        it in partsListLines ||
                        it in revisionLines
                }
            val at = allLines.indexOf(setLines.first())
            allLines.subList(at, at + setLines.size) shouldBe setLines
            val nowLines = allLines.take(at) + allLines.drop(at + setLines.size)
            val common = beforeLines.size - 1
            nowLines.take(common) shouldBe beforeLines.take(common)
            nowLines.drop(common) shouldBe
                listOf(
                    "  kstep <command> --help                   Show the options of one command",
                    "",
                    "Exit codes: 0 success, 1 error while running, 2 usage error (message on stderr).",
                    "kstep verify and kstep interference also use 3 (finding) and 4 (incomplete).",
                    "kstep motion also uses 3 (finding), 4 (incomplete) and 5 (not proven for the whole travel).",
                    "kstep print-job also uses 3 (failed or invalid) and 4 (incomplete or not approved).",
                    "",
                )
        }
    })
