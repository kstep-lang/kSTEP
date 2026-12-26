package dev.kstep.cli

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files

/** The command line of `kstep bom` (ADR-0212) and the output file checks it shares with `verify`. */
class BomCommandTest :
    StringSpec({
        fun resolve(vararg args: String): CliCommand = resolveCommand(arrayOf("bom", *args))

        fun usage(vararg args: String): String = resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>().message

        val dir = Files.createTempDirectory("kstep-bom-cli").toRealPath()

        afterSpec { dir.toFile().deleteRecursively() }

        "the format comes from --format, else from --out, else csv" {
            resolve("s") shouldBe CliCommand.Bom("s", BomFormat.CSV, null, false)
            resolve("s", "--format", "json") shouldBe CliCommand.Bom("s", BomFormat.JSON, null, false)
            resolve("s", "--out", "l.JSON") shouldBe CliCommand.Bom("s", BomFormat.JSON, "l.JSON", false)
            resolve("--totals", "--out", "l.csv", "s", "--format", "csv") shouldBe
                CliCommand.Bom("s", BomFormat.CSV, "l.csv", true)
            resolve("s", "--standard-values", "v.json", "--standard-values", "w.json") shouldBe
                CliCommand.Bom("s", BomFormat.CSV, null, false, listOf("v.json", "w.json"))
        }

        "malformed command lines are usage errors" {
            usage() shouldBe "missing <script.kstep.kts>"
            usage("a", "b") shouldBe "unexpected argument 'b'"
            usage("s", "--set", "a.b=1") shouldBe "unknown option '--set'"
            usage("s", "--format") shouldBe "--format needs a value"
            usage("s", "--format", "xml") shouldBe "invalid value 'xml' for --format"
            usage("s", "--format", "csv", "--format", "csv") shouldBe "--format given twice"
            usage("s", "--out") shouldBe "--out needs a value"
            usage("s", "--out", "l.txt") shouldBe "invalid value 'l.txt' for --out"
            usage("s", "--format", "json", "--out", "l.txt") shouldBe "invalid value 'l.txt' for --out"
            usage("s", "--out", "a.csv", "--out", "b.csv") shouldBe "--out given twice"
            usage("s", "--format", "json", "--out", "l.csv") shouldBe
                "--format json does not match the extension of --out"
            usage("s", "--totals", "--totals") shouldBe "--totals given twice"
            usage("s", "--totals", "--format", "json") shouldBe "--totals cannot be used with the json format"
            usage("s", "--totals", "--out", "l.json") shouldBe "--totals cannot be used with the json format"
            usage("s", "--standard-values") shouldBe "--standard-values needs a value"
            resolve("--help") shouldBe CliCommand.ShowCommandHelp("bom")
        }

        "a target that is a folder or an input is refused" {
            val script = Files.writeString(dir.resolve("s.kstep.kts"), "x")
            val values = Files.writeString(dir.resolve("v.json"), "{}")
            val folder = Files.createDirectory(dir.resolve("f.csv"))

            fun refused(target: java.nio.file.Path): String =
                shouldThrow<OutputFileException> { OutputFile.check(target, listOf(script, values), "parts list") }
                    .message!!

            refused(folder) shouldContain "not a regular file"
            refused(script) shouldContain "overwrite the script"
            refused(values) shouldContain "overwrite the script"
            shouldThrow<OutputFileException> {
                OutputFile.write(script, "new", listOf(script), "parts list")
            }
            Files.readString(script) shouldBe "x"
        }

        "a missing folder is an error and is not created" {
            val target = dir.resolve("absent/l.csv")
            shouldThrow<OutputFileException> { OutputFile.write(target, "a", emptyList(), "parts list") }
                .message!! shouldContain "was not written"
            Files.exists(target.parent) shouldBe false
        }

        "a link is never replaced" {
            val real = Files.writeString(dir.resolve("real.csv"), "old")
            val link = dir.resolve("link.csv")
            // Without the right to create links (Windows) there is nothing to test.
            if (runCatching { Files.createSymbolicLink(link, real) }.isSuccess) {
                shouldThrow<OutputFileException> { OutputFile.write(link, "new", emptyList(), "parts list") }
                    .message!! shouldContain "symbolic link"
                Files.readString(real) shouldBe "old"
            }
        }
    })
