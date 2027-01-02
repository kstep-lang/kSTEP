package dev.kstep.cli

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds

// All numbers, names and texts here are invented.

private const val VALUE = "73.125"

private const val SKELETON =
    """{"schema":"rule-skeleton/0","id":"demo-works","edition":"2026-03","title":"invented","coverage":"invented",""" +
        """"validFrom":"2026-03-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[""" +
        """{"id":"demo-holes","keys":["size"],"columns":[{"id":"d","unit":"mm"}],"rows":[["SECRETKEY"],["b"]]}]}"""

class StandardsCommandTest :
    FunSpec({
        val clock = Clock.fixed(Instant.parse("2026-04-05T10:00:00Z"), ZoneOffset.UTC)

        class Run(
            val code: Int,
            val out: String,
            val err: String,
        )

        fun resolve(vararg args: String) = resolveCommand(arrayOf("standards", *args), clock)

        fun run(vararg args: String): Run {
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val command = resolve(*args).shouldBeInstanceOf<CliCommand.Standards>()
            val code = runStandards(command, PrintStream(out, true), PrintStream(err, true))
            return Run(code, out.toString(), err.toString())
        }

        class Folder {
            val root: File = Files.createTempDirectory("kstep-standards").toFile().canonicalFile
            val project = File(root, "project").apply { mkdirs() }
            val licensed = File(root, "licensed").apply { mkdirs() }
            val skeleton = File(project, "demo.kstep-skeleton.json").apply { writeText(SKELETON) }
            val values = File(licensed, "demo.kstep-values.json")
            val csv = File(licensed, "demo.kstep-values.csv")

            fun create() = run("new", "--skeleton", skeleton.path, "--out", values.path, "--document", "invented sheet")

            fun template() =
                run(
                    "export-template",
                    "--skeleton",
                    skeleton.path,
                    "--table",
                    "demo-holes",
                    "--separator",
                    "semicolon",
                    "--out",
                    csv.path,
                )

            fun import(vararg extra: String) =
                run(
                    "import",
                    csv.path,
                    "--skeleton",
                    skeleton.path,
                    "--values",
                    values.path,
                    "--table",
                    "demo-holes",
                    "--separator",
                    "semicolon",
                    "--decimal",
                    "point",
                    "--place",
                    "sheet 7",
                    "--by",
                    "A",
                    *extra,
                )

            val second = File(licensed, "second.kstep-values.csv")

            fun verifyEntry(
                by: String,
                vararg extra: String,
            ) = run(
                "verify-entry",
                second.path,
                "--skeleton",
                skeleton.path,
                "--values",
                values.path,
                "--table",
                "demo-holes",
                "--separator",
                "semicolon",
                "--decimal",
                "point",
                "--by",
                by,
                *extra,
            )

            fun rows(
                first: String,
                other: String,
                file: File = second,
            ) = file.writeText("size;d [mm]\r\nSECRETKEY;$first\r\nb;$other\r\n")
        }

        fun message(vararg args: String): String {
            val error = resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>()
            error.command shouldBe "standards"
            return error.message
        }

        val importArgs =
            arrayOf(
                "import",
                "/abs/SECRETPATH.csv",
                "--skeleton",
                "/abs/s",
                "--values",
                "/abs/v",
                "--table",
                "t",
                "--separator",
                "semicolon",
                "--decimal",
                "comma",
                "--place",
                "p",
                "--by",
                "b",
            )

        test("every usage error names the reason and never an argument") {
            val cases =
                listOf(
                    arrayOf<String>() to "missing subcommand",
                    arrayOf("/abs/SECRETPATH") to "unknown subcommand",
                    arrayOf("new") to "missing --skeleton",
                    arrayOf("new", "--skeleton") to "--skeleton needs a value",
                    arrayOf("new", "--skeleton", "a", "--skeleton", "b") to "--skeleton given twice",
                    arrayOf("new", "--values=/abs/SECRETPATH") to "unknown option",
                    arrayOf("new", "/abs/SECRETPATH") to "unexpected argument",
                    arrayOf("new", "--skeleton", "s", "--out", "/abs/SECRETPATH.json", "--document", "d") to
                        ".kstep-values.json",
                    arrayOf(
                        "new",
                        "--skeleton",
                        "s",
                        "--out",
                        "v.kstep-values.json",
                        "--document",
                        "d",
                        "--acquired",
                        "/abs/SECRETPATH",
                    ) to "--acquired",
                    arrayOf(
                        "export-template",
                        "--skeleton",
                        "s",
                        "--table",
                        "t",
                        "--separator",
                        "/abs/SECRETPATH",
                        "--out",
                        "a.kstep-values.csv",
                    ) to "--separator",
                    arrayOf(
                        "export-template",
                        "--skeleton",
                        "s",
                        "--table",
                        "t",
                        "--separator",
                        "comma",
                        "--out",
                        "/abs/SECRETPATH.csv",
                    ) to ".kstep-values.csv",
                    arrayOf("import", *importArgs.drop(2).toTypedArray()) to "missing <file.csv>",
                    arrayOf(*importArgs, "/abs/SECRETPATH2") to "unexpected argument",
                    arrayOf(*importArgs, "--replace", "--replace") to "--replace given twice",
                    arrayOf(*importArgs, "--status=/abs/SECRETPATH") to "unknown option",
                )
            for ((args, expected) in cases) {
                withClue(args.toList()) {
                    val text = message(*args)
                    text shouldContain expected
                    text shouldNotContain "SECRETPATH"
                    text shouldNotContain "/abs"
                }
            }
            val both = importArgs.copyOf()
            both[both.indexOf("semicolon")] = "comma"
            message(*both) shouldContain "cannot be combined"
        }

        test("the day of an import comes from the clock") {
            val command = resolve(*importArgs).shouldBeInstanceOf<CliCommand.StandardsImport>()
            command.on.toString() shouldBe "2026-04-05"
            command.replace shouldBe false
        }

        test("new, export-template and import, without a path or a value in the output").config(timeout = 60.seconds) {
            val f = Folder()
            val created = f.create()
            created.code shouldBe 0
            created.out shouldContain "2 cells listed"
            created.err shouldBe ""
            f.template().code shouldBe 0
            f.csv.readText() shouldBe "size;d [mm]\r\nSECRETKEY;\r\nb;\r\n"
            f.csv.writeText("size;d [mm]\r\nSECRETKEY;$VALUE\r\nb;\r\n")
            val imported = f.import()
            imported.code shouldBe 0
            imported.out shouldBe
                "Imported into demo-works 2026-03, table demo-holes: 1 captured (entered, not verified), " +
                "0 unchanged, 1 left empty.\n"
            val written = f.values.readText()
            written shouldContain "\"status\":\"entered\""
            written shouldContain "\"method\":\"imported\""
            written shouldContain "\"on\":\"2026-04-05\""
            written shouldNotContain "verification"

            val again = f.import()
            again.code shouldBe 0
            again.out shouldContain "0 captured (entered, not verified), 1 unchanged"
            f.values.readText() shouldBe written

            f.csv.writeText("size;d [mm]\r\nSECRETKEY;999.5\r\nb;\r\n")
            val conflict = f.import()
            conflict.code shouldBe 1
            conflict.err shouldContain "KSTEP-N-019"
            conflict.err shouldContain "line 2, column 2"
            f.values.readText() shouldBe written
            val replaced = f.import("--replace")
            replaced.code shouldBe 0
            replaced.out shouldContain "1 replaced"

            for (run in listOf(created, imported, again, conflict, replaced)) {
                for (shown in listOf(run.out, run.err)) {
                    shown shouldNotContain "\r"
                    shown shouldNotContain f.root.name
                    shown shouldNotContain VALUE
                    shown shouldNotContain "999.5"
                    shown shouldNotContain "SECRETKEY"
                }
            }
        }

        test("errors are exit 1, write nothing and name no path, value or key").config(timeout = 60.seconds) {
            val f = Folder()

            fun failed(
                run: Run,
                code: String,
            ) {
                withClue(run.err) {
                    run.code shouldBe 1
                    run.out shouldBe ""
                    run.err shouldContain code
                    run.err shouldNotContain f.root.name
                    run.err shouldNotContain VALUE
                    run.err shouldNotContain "SECRETKEY"
                }
            }
            failed(f.import(), "kstep standards new")
            f.create().code shouldBe 0
            val before = f.values.readText()
            failed(f.create(), "KSTEP-N-020")
            f.values.readText() shouldBe before
            failed(f.import(), "KSTEP-N-002")
            f.csv.writeText("size;d [mm]\r\nSECRETKEY;1,5\r\n")
            failed(f.import(), "KSTEP-N-018")
            f.csv.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 's'.code.toByte(), 0))
            val utf16 = f.import()
            failed(utf16, "KSTEP-N-018")
            utf16.err shouldContain "CSV UTF-8"
            f.csv.writeBytes("size;d [mm]\r\nSECRETKEY;".toByteArray() + byteArrayOf(0xE4.toByte()))
            failed(f.import(), "KSTEP-N-018")
            f.values.readText() shouldBe before
            failed(
                run("new", "--skeleton", File(f.root, "no.json").path, "--out", f.values.path, "--document", "d"),
                "KSTEP-N-002",
            )
            failed(
                run(
                    "new",
                    "--skeleton",
                    f.skeleton.path,
                    "--out",
                    File(f.root, "no/x.kstep-values.json").path,
                    "--document",
                    "d",
                ),
                "KSTEP-N-020",
            )
            File(f.root, "no").exists() shouldBe false
            f.values.writeText("{}")
            failed(f.import(), "KSTEP-N-006")
            failed(
                run(
                    "export-template",
                    "--skeleton",
                    f.skeleton.path,
                    "--table",
                    "other",
                    "--separator",
                    "comma",
                    "--out",
                    f.csv.path,
                ),
                "KSTEP-N-014",
            )
        }

        val verifyArgs =
            arrayOf(
                "verify-entry",
                "/abs/SECRETPATH.csv",
                "--skeleton",
                "/abs/s",
                "--values",
                "/abs/v",
                "--table",
                "t",
                "--separator",
                "semicolon",
                "--decimal",
                "comma",
                "--by",
                "b",
            )

        test("verify-entry: usage errors never echo an argument and the day comes from the clock") {
            val cases =
                listOf(
                    arrayOf("verify-entry") to "missing --skeleton",
                    verifyArgs.dropLast(2).toTypedArray() to "missing --by",
                    arrayOf("verify-entry", *verifyArgs.drop(2).toTypedArray()) to "missing <second.csv>",
                    arrayOf(*verifyArgs, "/abs/SECRETPATH2") to "unexpected argument",
                    arrayOf(*verifyArgs, "--replace") to "unknown option",
                    arrayOf(*verifyArgs, "--place", "p") to "unknown option",
                    arrayOf(*verifyArgs, "--status=/abs/SECRETPATH") to "unknown option",
                    arrayOf(*verifyArgs, "--by", "c") to "--by given twice",
                )
            for ((args, expected) in cases) {
                withClue(args.toList()) {
                    val text = message(*args)
                    text shouldContain expected
                    text shouldNotContain "SECRETPATH"
                    text shouldNotContain "/abs"
                }
            }
            val both = verifyArgs.copyOf()
            both[both.indexOf("semicolon")] = "comma"
            message(*both) shouldContain "--separator comma cannot be combined with --decimal comma"
            resolve(*verifyArgs)
                .shouldBeInstanceOf<CliCommand.StandardsVerifyEntry>()
                .on
                .toString() shouldBe "2026-04-05"
        }

        test("verify-entry: exit 0, 3 and 4, partial writes and protected cells").config(timeout = 60.seconds) {
            val f = Folder()
            f.create().code shouldBe 0
            f.template().code shouldBe 0
            val template = f.csv.readText()
            f.rows(VALUE, "8", f.csv)
            f.import().out shouldContain "2 captured"
            val template2 = File(f.licensed, "again.kstep-values.csv")
            run(
                "export-template",
                "--skeleton",
                f.skeleton.path,
                "--table",
                "demo-holes",
                "--separator",
                "semicolon",
                "--out",
                template2.path,
            ).code shouldBe 0
            // The empty template shows nothing of the first entry.
            template2.readText() shouldBe template

            fun shown(run: Run) {
                for (text in listOf(run.out, run.err)) {
                    text shouldNotContain "\r"
                    text shouldNotContain f.root.name
                    text shouldNotContain VALUE
                    text shouldNotContain "999.5"
                    text shouldNotContain "SECRETKEY"
                    text shouldNotContain "sheet 7"
                    text shouldNotContain "SECRETPERSON"
                }
            }
            val statements =
                "Persons are statements, not signatures; kSTEP cannot tell whether the second entry was independent.\n"
            val head = "Compared with demo-works 2026-03, table demo-holes: "

            val before = f.values.readText()
            f.rows("", "")
            val none = f.verifyEntry("SECRETPERSON")
            none.code shouldBe 4
            none.out shouldBe
                head + "0 verified (0 double-entry, 0 double-entry-same-person), 0 already verified, 0 differing, " +
                "0 without a first entry, 2 not entered again, 2 left empty.\n" + statements
            f.values.readText() shouldBe before
            shown(none)

            f.rows(VALUE, "999.5")
            val partial = f.verifyEntry("A")
            partial.code shouldBe 3
            partial.out shouldBe
                head + "1 verified (0 double-entry, 1 double-entry-same-person), 0 already verified, 1 differing, " +
                "0 without a first entry, 0 not entered again, 0 left empty.\n" +
                "KSTEP-N-022 table demo-holes, row 2, column d: the two entries differ; the cell stays 'entered'\n" +
                "Results that use a cell entered twice by the same person stay not_checked.\n" + statements
            val written = f.values.readText()
            written shouldContain "\"method\":\"double-entry-same-person\""
            written.lines().single { "\"b\"]" in it } shouldBe before.lines().single { "\"b\"]" in it }
            shown(partial)

            f.rows(VALUE, "8")
            val rest = f.verifyEntry("SECRETPERSON")
            rest.code shouldBe 0
            rest.out shouldBe
                head + "1 verified (1 double-entry, 0 double-entry-same-person), 1 already verified, 0 differing, " +
                "0 without a first entry, 0 not entered again, 0 left empty.\n" + statements
            shown(rest)

            val full = f.values.readBytes()
            val again = f.verifyEntry("SECRETPERSON")
            again.code shouldBe 0
            again.out shouldContain "0 verified (0 double-entry, 0 double-entry-same-person), 2 already verified"
            f.values.readBytes().toList() shouldBe full.toList()
            shown(again)

            // A verified cell is never replaced by an import.
            f.rows("999.5", "", f.csv)
            val replaced = f.import("--replace")
            replaced.code shouldBe 1
            replaced.err shouldContain "KSTEP-N-019"
            f.values.readBytes().toList() shouldBe full.toList()
        }

        test("verify-entry: errors are exit 1 and write nothing").config(timeout = 60.seconds) {
            val f = Folder()

            fun failed(
                run: Run,
                code: String,
            ) {
                withClue(run.err) {
                    run.code shouldBe 1
                    run.out shouldBe ""
                    run.err shouldContain code
                    run.err shouldNotContain f.root.name
                    run.err shouldNotContain VALUE
                    run.err shouldNotContain "SECRETKEY"
                }
            }
            failed(f.verifyEntry("B"), "KSTEP-N-002")
            f.create().code shouldBe 0
            f.rows(VALUE, "", f.csv)
            f.import().code shouldBe 0
            val before = f.values.readText()
            failed(f.verifyEntry("B"), "KSTEP-N-002")
            f.second.writeText("size;d [mm]\r\nSECRETKEY;1,5\r\n")
            failed(f.verifyEntry("B"), "KSTEP-N-018")
            f.rows(VALUE, "")
            failed(f.verifyEntry("x".repeat(65)), "KSTEP-N-006")
            val other = File(f.project, "other.kstep-skeleton.json")
            other.writeText(SKELETON.replace("demo-works", "other-works"))
            failed(
                run(
                    *arrayOf("verify-entry", f.second.path, "--skeleton", other.path, "--values", f.values.path),
                    "--table",
                    "demo-holes",
                    "--separator",
                    "semicolon",
                    "--decimal",
                    "point",
                    "--by",
                    "B",
                ),
                "KSTEP-N-014",
            )
            f.values.readText() shouldBe before

            val inside = File(f.project, "second.kstep-values.csv")
            f.second.copyTo(inside)
            val warned =
                run(
                    "verify-entry",
                    inside.path,
                    "--skeleton",
                    f.skeleton.path,
                    "--values",
                    f.values.path,
                    "--table",
                    "demo-holes",
                    "--separator",
                    "semicolon",
                    "--decimal",
                    "point",
                    "--by",
                    "B",
                )
            warned.code shouldBe 0
            warned.err shouldContain "KSTEP-N-017"
            warned.err shouldNotContain f.root.name

            f.values.writeText("{}")
            failed(f.verifyEntry("B"), "KSTEP-N-006")
        }

        test("check: usage errors never echo an argument") {
            val cases =
                listOf(
                    arrayOf("check") to "missing --skeleton",
                    arrayOf("check", "--skeleton", "s") to "missing --values",
                    arrayOf("check", "--skeleton", "s", "--values") to "--values needs a value",
                    arrayOf("check", "--values", "v", "--values", "w") to "--values given twice",
                    arrayOf("check", "/abs/SECRETPATH") to "unexpected argument",
                    arrayOf("check", "--replace") to "unknown option",
                    arrayOf("check", "--out=/abs/SECRETPATH") to "unknown option",
                )
            for ((args, expected) in cases) {
                withClue(args.toList()) {
                    val text = message(*args)
                    text shouldContain expected
                    text shouldNotContain "SECRETPATH"
                }
            }
        }

        test("check: exit 0, 3 and 4, read only and without a value, key or path").config(timeout = 60.seconds) {
            val f = Folder()
            f.create().code shouldBe 0
            f.csv.writeText("size;d [mm]\r\nSECRETKEY;$VALUE\r\nb;\r\n")
            f.import().code shouldBe 0

            fun skeletonWith(checks: String): String {
                val file = File(f.project, "checked.kstep-skeleton.json")
                file.writeText(SKELETON.replace("[\"b\"]]}", "[\"b\"]],\"checks\":[$checks]}"))
                return file.path
            }

            fun check(skeleton: String): Run {
                val before = f.values.readBytes()
                val files =
                    f.root
                        .walk()
                        .map { it.path }
                        .toSet()
                val result = run("check", "--skeleton", skeleton, "--values", f.values.path)
                f.values.readBytes().toList() shouldBe before.toList()
                f.root
                    .walk()
                    .map { it.path }
                    .toSet() shouldBe files
                for (shown in listOf(result.out, result.err)) {
                    shown shouldNotContain "\r"
                    shown shouldNotContain f.root.name
                    shown shouldNotContain VALUE
                    shown shouldNotContain "SECRETKEY"
                    shown shouldNotContain "invented sheet"
                    shown shouldNotContain "sheet 7"
                }
                return result
            }

            val none = check(f.skeleton.path)
            none.code shouldBe 4
            none.out shouldBe
                "Checked demo-works 2026-03: no findings, incomplete.\n" +
                "table demo-holes: 2 cells, 1 with a value, 0 covered by a performed check\n" +
                "  row-order, column-order, grid, neighbour-magnitude, sum: not performed (not declared)\n" +
                "sample calculations: not performed (not supported)\n" +
                "No status was changed. A value without a finding is not verified.\n"

            // One cell is empty and one is off the grid: a finding comes before incomplete.
            val finding = check(skeletonWith("""{"kind":"grid","columns":["d"],"grid":"tenth"}"""))
            finding.code shouldBe 3
            finding.out shouldContain "Checked demo-works 2026-03: 1 finding.\n"
            finding.out shouldContain "  check 1 grid: 1 of 2 comparisons performed, 1 finding\n"
            finding.out shouldContain "KSTEP-N-021 table demo-holes, row 1, column d: not on the declared grid\n"

            val gap = check(skeletonWith("""{"kind":"grid","columns":["d"],"grid":"thousandth"}"""))
            gap.code shouldBe 4
            gap.out shouldContain "no findings, incomplete."

            f.csv.writeText("size;d [mm]\r\nSECRETKEY;\r\nb;$VALUE\r\n")
            f.import().code shouldBe 0
            val all = check(skeletonWith("""{"kind":"grid","columns":["d"],"grid":"thousandth"}"""))
            all.code shouldBe 0
            all.out shouldContain "Checked demo-works 2026-03: no findings.\n"
            all.out shouldContain "No status was changed."
        }

        test("check: errors are exit 1, a values file in the project only warns").config(timeout = 60.seconds) {
            val f = Folder()

            fun check(
                values: String,
                skeleton: String = f.skeleton.path,
            ) = run("check", "--skeleton", skeleton, "--values", values)

            fun failed(
                result: Run,
                code: String,
            ) {
                withClue(result.err) {
                    result.code shouldBe 1
                    result.out shouldBe ""
                    result.err shouldContain code
                    result.err shouldNotContain f.root.name
                    result.err shouldNotContain "SECRETKEY"
                }
            }
            failed(check(f.values.path), "KSTEP-N-002")
            f.create().code shouldBe 0
            val other = File(f.project, "other.kstep-skeleton.json")
            other.writeText(SKELETON.replace("demo-works", "other-works"))
            failed(check(f.values.path, other.path), "KSTEP-N-014")
            failed(check(f.values.path, File(f.root, "no.json").path), "KSTEP-N-002")

            val inside = File(f.project, "v.kstep-values.json")
            f.values.copyTo(inside)
            val warned = check(inside.path)
            warned.code shouldBe 4
            warned.err shouldContain "KSTEP-N-017"
            warned.err shouldNotContain f.root.name

            f.values.writeText("{}")
            failed(check(f.values.path), "KSTEP-N-006")
            f.values.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            failed(check(f.values.path), "KSTEP-N-004")
        }

        test("files in the folder of the skeleton warn and still succeed").config(timeout = 60.seconds) {
            val f = Folder()
            val inside = File(f.project, "v.kstep-values.json")
            val result =
                run("new", "--skeleton", f.skeleton.path, "--out", inside.path, "--document", "d")
            result.code shouldBe 0
            result.err shouldContain "KSTEP-N-017"
            result.err shouldNotContain f.root.name
        }

        test("verify refuses a filled CSV file as an input of a script").config(timeout = 120.seconds) {
            val f = Folder()
            File(f.project, "numbers.kstep-values.csv").writeText("size;d [mm]\r\nb;$VALUE\r\n")
            val script = File(f.project, "v.kstep.kts")
            script.writeText(
                "stepFile(fileName = \"v.step\") {\n" +
                    "    requirement(\"R\", \"t\") { notMeasurable(\"m\") }\n" +
                    "    inputFile(\"numbers.kstep-values.csv\")\n}\n",
            )
            val process =
                ProcessBuilder(
                    File(File(System.getProperty("java.home"), "bin"), "java").path,
                    "--enable-native-access=ALL-UNNAMED",
                    "-cp",
                    System.getProperty("java.class.path"),
                    "dev.kstep.cli.MainKt",
                    "verify",
                    script.path,
                ).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            process.waitFor() shouldBe 1
            output shouldContain "KSTEP-R-001"
            output shouldContain "a values file must not be an input file"
            output shouldNotContain VALUE
        }
    })
