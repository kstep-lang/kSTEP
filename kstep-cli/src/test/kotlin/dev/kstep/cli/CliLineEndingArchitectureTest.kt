package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/** CLI output ends lines with '\n' on every platform (see CliOutput.kt); this keeps it from drifting back. */
class CliLineEndingArchitectureTest :
    StringSpec({
        "no CLI source prints with println or System.lineSeparator" {
            val files =
                File("src/main/kotlin")
                    .walkTopDown()
                    .filter { it.isFile && it.name.endsWith(".kt") }
                    .toList()
            (files.size > 20) shouldBe true
            val forbidden = Regex("""\bprintln\(|System\.lineSeparator|\.newLine\(\)""")
            files
                .flatMap { f ->
                    f
                        .readLines()
                        .mapIndexedNotNull { i, line ->
                            if (forbidden.containsMatchIn(line)) "${f.name}:${i + 1}" else null
                        }
                }.shouldBeEmpty()
        }

        "convert writes no carriage return, in text and JSON mode, on stdout and stderr" {
            val dir = Files.createTempDirectory("kstep-line-endings").toRealPath()
            val note = Files.writeString(dir.resolve("n.md"), "```kstep\n```\n```kstep\nb\n```\n")
            for (json in listOf(false, true)) {
                val out = ByteArrayOutputStream()
                val err = ByteArrayOutputStream()
                runConvert(
                    CliCommand.Convert(note.toString(), ConvertTarget.KTS, null, true, json, null, emptyList()),
                    PrintStream(out, true, "UTF-8"),
                    PrintStream(err, true, "UTF-8"),
                )
                out.toString("UTF-8") shouldNotContain "\r"
                err.toString("UTF-8") shouldNotContain "\r"
                (out.size() > 0) shouldBe true
            }
        }
    })
