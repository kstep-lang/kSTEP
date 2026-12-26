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

// ADR-0210: one matrix over all five `standards` subcommands. All numbers, names and texts are invented.

private const val FIRST = "73.125"
private const val OTHER = "61.375"

private val FORBIDDEN =
    listOf(FIRST, OTHER, "73,125", "61,375", "SECRETBY", "SECRETTWO", "SECRETPLACE", "SECRETDOC", "SECRETLIC") +
        "SECRETKEY"

private fun skeletonText(
    checks: String = "",
    id: String = "demo-leak",
): String {
    val declared = if (checks.isEmpty()) "" else ""","checks":[$checks]"""
    return """{"schema":"rule-skeleton/0","id":"$id","edition":"2026-03","title":"invented","coverage":"invented",""" +
        """"validFrom":"2026-03-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[""" +
        """{"id":"demo-holes","keys":["size"],"columns":[{"id":"d","unit":"mm"}],""" +
        """"rows":[["SECRETKEY"],["b"]]$declared}]}"""
}

class StandardsLeakTest :
    FunSpec({
        val clock = Clock.fixed(Instant.parse("2026-04-05T10:00:00Z"), ZoneOffset.UTC)
        val root = Files.createTempDirectory("kstep-standards-leak").toFile().canonicalFile
        afterSpec { root.deleteRecursively() }

        class Run(
            val code: Int,
            val out: String,
            val err: String,
        )

        // Every output of a command, also of a refused one, is checked here.
        fun quiet(vararg shown: String) {
            for (text in shown) {
                withClue(text) {
                    for (secret in FORBIDDEN) text shouldNotContain secret
                    text shouldNotContain root.path
                    text shouldNotContain root.name
                }
            }
        }

        fun run(vararg args: String): Run {
            val command =
                resolveCommand(arrayOf("standards", *args), clock).shouldBeInstanceOf<CliCommand.Standards>()
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val code = runStandards(command, PrintStream(out, true), PrintStream(err, true))
            val run = Run(code, out.toString(), err.toString())
            quiet(run.out, run.err)
            return run
        }

        fun refused(
            run: Run,
            code: String,
        ) {
            withClue(run.err) {
                run.code shouldBe 1
                run.out shouldBe ""
                run.err shouldContain code
            }
        }

        val project = File(root, "project").apply { mkdirs() }
        val licensed = File(root, "licensed").apply { mkdirs() }
        val skeleton = File(project, "demo.kstep-skeleton.json").apply { writeText(skeletonText()) }
        val values = File(licensed, "demo.kstep-values.json")
        val csv = File(licensed, "first.kstep-values.csv")
        val second = File(licensed, "second.kstep-values.csv")
        val table = arrayOf("--table", "demo-holes", "--separator", "semicolon")

        fun rows(
            file: File,
            first: String,
            other: String,
        ) = file.writeText("size;d [mm]\r\nSECRETKEY;$first\r\nb;$other\r\n")

        fun create(
            out: File = values,
            skeletonFile: File = skeleton,
        ) = run(
            "new",
            "--skeleton",
            skeletonFile.path,
            "--out",
            out.path,
            "--document",
            "SECRETDOC",
            "--licensee",
            "SECRETLIC",
        )

        fun template(
            skeletonFile: File = skeleton,
            vararg names: String = table,
        ) = run("export-template", "--skeleton", skeletonFile.path, *names, "--out", csv.path)

        fun import(
            valuesFile: File = values,
            skeletonFile: File = skeleton,
        ) = run(
            "import",
            csv.path,
            "--skeleton",
            skeletonFile.path,
            "--values",
            valuesFile.path,
            *table,
            "--decimal",
            "point",
            "--place",
            "SECRETPLACE",
            "--by",
            "SECRETBY",
        )

        fun verifyEntry(
            valuesFile: File = values,
            skeletonFile: File = skeleton,
        ) = run(
            "verify-entry",
            second.path,
            "--skeleton",
            skeletonFile.path,
            "--values",
            valuesFile.path,
            *table,
            "--decimal",
            "point",
            "--by",
            "SECRETTWO",
        )

        fun check(
            valuesFile: File = values,
            skeletonFile: File = skeleton,
        ) = run("check", "--skeleton", skeletonFile.path, "--values", valuesFile.path)

        test("success, finding, incomplete, conflict and broken files of all subcommands").config(
            timeout = 90.seconds,
        ) {
            create().code shouldBe 0
            template().code shouldBe 0
            rows(csv, FIRST, "")
            import().code shouldBe 0
            // Control: the number and the texts really are in the files the commands read.
            val written = values.readText()
            for (text in listOf(FIRST, "SECRETBY", "SECRETPLACE", "SECRETDOC", "SECRETLIC", "SECRETKEY")) {
                written shouldContain text
            }

            // Conflict (N-019).
            rows(csv, OTHER, "")
            refused(import(), "KSTEP-N-019")

            // verify-entry: differs (3), incomplete (4), complete (0).
            rows(second, OTHER, "")
            verifyEntry().code shouldBe 3
            rows(second, "", "")
            verifyEntry().code shouldBe 4
            rows(second, FIRST, "")
            verifyEntry().code shouldBe 0
            values.readText() shouldContain "SECRETTWO"

            // check: incomplete (4), finding (3), complete (0).
            check().code shouldBe 4
            val grid = File(project, "grid.kstep-skeleton.json")
            grid.writeText(skeletonText("""{"kind":"grid","columns":["d"],"grid":"tenth"}"""))
            check(skeletonFile = grid).code shouldBe 3
            rows(csv, FIRST, OTHER)
            import().code shouldBe 0
            grid.writeText(skeletonText("""{"kind":"grid","columns":["d"],"grid":"thousandth"}"""))
            check(skeletonFile = grid).code shouldBe 0

            // A number at a wrong place of the CSV file (N-018): as a key, as a header, as a third field.
            val broken =
                listOf(
                    "size;d [mm]\r\n$FIRST;1\r\n",
                    "size;$FIRST\r\nSECRETKEY;1\r\n",
                    "size;d [mm]\r\nSECRETKEY;1;$FIRST\r\n",
                    "size;d [mm]\r\nSECRETKEY;$FIRST mm\r\n",
                    "size;d [mm]\r\nSECRETKEY;\"$FIRST\r\n",
                )
            for (text in broken) {
                withClue(text) {
                    csv.writeText(text)
                    second.writeText(text)
                    refused(import(), "KSTEP-N-018")
                    refused(verifyEntry(), "KSTEP-N-018")
                }
            }

            // A values file that is not acceptable (N-006).
            val bad = File(licensed, "bad.kstep-values.json")
            bad.writeText(values.readText().replace("\"status\":\"", "\"status\":\"$FIRST"))
            rows(csv, FIRST, "")
            rows(second, FIRST, "")
            refused(import(bad), "KSTEP-N-006")
            refused(verifyEntry(bad), "KSTEP-N-006")
            refused(check(bad), "KSTEP-N-006")

            // The values file of another skeleton.
            val other = File(project, "other.kstep-skeleton.json")
            other.writeText(skeletonText(id = "demo-other"))
            for (run in listOf(
                import(skeletonFile = other),
                verifyEntry(skeletonFile = other),
                check(skeletonFile = other),
            )) {
                refused(run, "KSTEP-N-")
            }

            // new and export-template refused: an existing file, a broken skeleton, an unknown table.
            refused(create(), "KSTEP-N-020")
            val damaged = File(project, "damaged.kstep-skeleton.json")
            damaged.writeText(skeletonText().replace("\"mm\"", "\"$FIRST\""))
            refused(create(File(licensed, "new.kstep-values.json"), damaged), "KSTEP-N-006")
            refused(template(damaged), "KSTEP-N-006")
            refused(template(skeleton, "--table", FIRST, "--separator", "semicolon"), "KSTEP-N-014")
        }

        test("a number as a wrong argument is never echoed") {
            val commands =
                listOf("new", "export-template", "import", "verify-entry", "check").flatMap { sub ->
                    listOf(
                        listOf(sub, FIRST),
                        listOf(sub, "--$FIRST"),
                        listOf(sub, "--skeleton", FIRST, "--skeleton", OTHER),
                        listOf(sub, "--separator", FIRST),
                        listOf(sub, "--decimal", FIRST),
                        listOf(sub, "--by"),
                    )
                } + listOf(listOf(FIRST), listOf("$FIRST", OTHER))
            for (args in commands) {
                val error =
                    resolveCommand(arrayOf("standards", *args.toTypedArray()), clock)
                        .shouldBeInstanceOf<CliCommand.UsageError>()
                withClue(args) { quiet(error.message) }
            }
        }
    })
