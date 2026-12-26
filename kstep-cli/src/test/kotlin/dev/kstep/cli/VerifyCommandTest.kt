package dev.kstep.cli

import dev.kstep.rules.report.Verdict
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The command line of `kstep verify` (ADR-0198) and its pure helpers. */
class VerifyCommandTest :
    StringSpec({
        // 23:30 UTC on the 1st is already the 2nd in Berlin.
        val clock = Clock.fixed(Instant.parse("2026-03-01T23:30:00Z"), ZoneId.of("Europe/Berlin"))

        fun resolve(vararg args: String): CliCommand = resolveCommand(arrayOf("verify", *args), clock)

        fun usage(vararg args: String): String = resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>().message

        "asOf defaults to the local day of the clock" {
            resolve("s.kstep.kts") shouldBe CliCommand.Verify("s.kstep.kts", LocalDate.of(2026, 3, 2), null)
        }

        "--as-of and --out are taken in any order" {
            resolve("--as-of", "2025-12-31", "--out", "R.JSON", "s.kstep.kts") shouldBe
                CliCommand.Verify("s.kstep.kts", LocalDate.of(2025, 12, 31), "R.JSON")
        }

        "dates outside YYYY-MM-DD and the years 1 to 9999 are refused" {
            for (bad in listOf("2026-13-01", "26-1-1", "0000-01-01", "2026-02-30", "+12026-01-01", "today")) {
                usage("s", "--as-of", bad) shouldBe "invalid value '$bad' for --as-of"
            }
        }

        "double and missing values are refused" {
            usage("s", "--as-of", "2026-01-01", "--as-of", "2026-01-01") shouldBe "--as-of given twice"
            usage("s", "--out", "a.json", "--out", "b.json") shouldBe "--out given twice"
            usage("s", "--as-of") shouldBe "--as-of needs a value"
            usage("s", "--out") shouldBe "--out needs a value"
        }

        "other malformed command lines are refused" {
            usage("s", "--out", "x.txt") shouldBe "invalid value 'x.txt' for --out"
            usage("s", "--set", "a.b=1") shouldBe "unknown option '--set'"
            usage("a", "b") shouldBe "unexpected argument 'b'"
            usage() shouldBe "missing <script.kstep.kts>"
        }

        "--help prints the help of verify" {
            resolve("--help") shouldBe CliCommand.ShowCommandHelp("verify")
        }

        "every verdict has its exit code" {
            Verdict.entries.associateWith { exitCodeOf(it) } shouldBe
                mapOf(
                    Verdict.PASSED to 0,
                    Verdict.PASSED_WITH_WAIVERS to 0,
                    Verdict.VIOLATED to 3,
                    Verdict.INCOMPLETE to 4,
                )
        }

        "file names a report cannot hold are refused" {
            reportInputPath("bracket.kstep.kts") shouldBe "bracket.kstep.kts"
            for (bad in listOf("a:b", "a\\b", "a\nb", "a\u001bb", "a\u202eb", "")) {
                reportInputPath(bad).shouldBeNull()
            }
        }
    })
