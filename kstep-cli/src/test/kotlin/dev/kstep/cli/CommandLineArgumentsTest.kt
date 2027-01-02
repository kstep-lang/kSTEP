package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.charset.Charset

private const val MAIN = "dev.kstep.cli.MainKt"
private val ANSI: Charset = Charset.forName("windows-1252")

/** The command line as the Windows start script builds it. */
private fun line(arguments: String): String =
    "\"C:\\Program Files\\Java\\bin\\java.exe\" \"-Djava.awt.headless=true\" -classpath \"C:\\k\\lib\\*\" $MAIN $arguments"

private fun recover(
    jvm: List<String>,
    real: String?,
): CommandLineArguments.Result =
    CommandLineArguments.recover(jvm.toTypedArray(), MAIN, "Windows 11", ANSI) { real?.let(::line) }

private fun CommandLineArguments.Result.args(): List<String> =
    shouldBeInstanceOf<CommandLineArguments.Result.Ok>().args.toList()

private fun CommandLineArguments.Result.refusal(): String =
    shouldBeInstanceOf<CommandLineArguments.Result.Unreadable>().message

class CommandLineArgumentsTest :
    StringSpec({
        "split follows the rules of the Microsoft C runtime" {
            fun split(arguments: String) = CommandLineArguments.split("prog $arguments").drop(1)
            split("a b\tc   d") shouldBe listOf("a", "b", "c", "d")
            split("\"a b\" c") shouldBe listOf("a b", "c")
            split("a\"b c\"d") shouldBe listOf("ab cd")
            split("\\\"x\\\"") shouldBe listOf("\"x\"")
            split("a\\\\b c\\d") shouldBe listOf("a\\\\b", "c\\d")
            split("\"a\\\\\" b") shouldBe listOf("a\\", "b")
            split("a\\\\\\\"b") shouldBe listOf("a\\\"b")
            split("\"\" x") shouldBe listOf("", "x")
            split("\"say \"\"hi\"\"\"") shouldBe listOf("say \"hi\"")
            split("end\\") shouldBe listOf("end\\")
        }

        "the program name may hold spaces and has no escapes" {
            CommandLineArguments.split("\"C:\\Program Files\\java.exe\" x") shouldBe
                listOf("C:\\Program Files\\java.exe", "x")
            CommandLineArguments.split("java") shouldBe listOf("java")
        }

        "CJK arguments come from the real command line" {
            recover(listOf("export", "??.step"), "export \u90E8\u54C1.step").args() shouldBe
                listOf("export", "\u90E8\u54C1.step")
        }

        "a best-fit replacement is undone" {
            recover(listOf("import", "a.step"), "import \u0101.step").args() shouldBe listOf("import", "\u0101.step")
        }

        "U+FF02 read as a quote changes the count, the real arguments win" {
            recover(listOf("a b", "c"), "a\uFF02b c").args() shouldBe listOf("a\uFF02b", "c")
        }

        "a character outside the BMP survives" {
            recover(listOf("??"), "\uD840\uDC00").args() shouldBe listOf("\uD840\uDC00")
        }

        "a command line the code page holds keeps the arguments of the JVM" {
            // The launcher expanded the wildcard: that stays as it is.
            recover(listOf("import", "b.step"), "import *.step").args() shouldBe listOf("import", "b.step")
        }

        "a command line without the program name is refused" {
            CommandLineArguments
                .recover(arrayOf("x"), MAIN, "Windows 11", ANSI) { "java.exe -jar k.jar \u4E2D" }
                .refusal() shouldContain "cannot read the command line"
        }

        "a wildcard together with characters outside the code page is refused" {
            recover(listOf("a.step"), "?.step \u4E2D").refusal() shouldContain "wildcards"
            recover(listOf("x"), "\u4E2D*.step").refusal() shouldContain "wildcards"
        }

        "a difference in an argument the code page holds is refused" {
            recover(listOf("import", "?", "other"), "import \u4E2D mine").refusal() shouldContain "differ"
        }

        "without the command line damaged arguments are refused, others warned about" {
            recover(listOf("import", "?.step"), null).refusal() shouldContain "damaged"
            recover(listOf("import", "\uFFFD.step"), null).refusal() shouldContain "damaged"
            val ok = recover(listOf("import", "a.step"), null)
            ok.args() shouldBe listOf("import", "a.step")
            ok.shouldBeInstanceOf<CommandLineArguments.Result.Ok>().warning!! shouldContain "warning"
        }

        "nothing is read on macOS or Linux, or without arguments" {
            var reads = 0
            val reader = {
                reads++
                null
            }
            for (os in listOf("Mac OS X", "Linux")) {
                CommandLineArguments.recover(arrayOf("?"), MAIN, os, ANSI, reader).args() shouldBe listOf("?")
            }
            CommandLineArguments.recover(emptyArray(), MAIN, "Windows 11", ANSI, reader).args() shouldBe emptyList()
            reads shouldBe 0
        }
    })
