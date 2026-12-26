package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

private const val MARK = "73125"

class RuleValuesCsvHostileInputTest :
    FunSpec({
        val table = csvSkeleton().tables.single()

        fun rejected(
            text: String,
            decimal: CsvDecimal = CsvDecimal.POINT,
            separator: CsvSeparator = CsvSeparator.SEMICOLON,
            of: SkeletonTable = table,
        ): RuleValuesCsvException {
            val error =
                shouldThrow<RuleValuesCsvException> { RuleValuesCsv.read(text, of, separator, decimal) }
            error.code shouldBe "KSTEP-N-018"
            error.cause.shouldBeNull()
            for (shown in listOf(error.message!!, error.toString(), error.stackTraceToString())) {
                shown shouldNotContain MARK
                shown shouldNotContain "SECRET"
            }
            return error
        }

        fun line(value: String) = csv(HEADER, "A1;loose;$value;")

        test("numbers in any other spelling are refused") {
            val point =
                listOf(
                    "=$MARK",
                    "+$MARK",
                    "@$MARK",
                    "-",
                    "1,5",
                    "1E5",
                    "1e5",
                    "05",
                    "00",
                    "5 mm",
                    "5mm",
                    " 5",
                    "5 ",
                    "\u00a05",
                    "5\u00a0",
                    "NaN",
                    "Infinity",
                    "1.",
                    ".5",
                    "1..2",
                    "1 000",
                    "0x1",
                    "--1",
                    "\"1,000.5\"",
                    "=1+1",
                    "1.000.000",
                    "${MARK}1234567890.123",
                    "1".repeat(65),
                )
            for (value in point) {
                withClue(value) { rejected(line(value)).problems.single().column shouldBe 3 }
            }
            for (value in listOf("1.234", "1.5", "1.000,5", "${MARK}1234567890,123")) {
                withClue(value) { rejected(line(value), CsvDecimal.COMMA) }
            }
        }

        test("the limits of a number hold exactly") {
            val ok = listOf("123456789012345", "0.000000000000000000001", "1000000000000000000000000", "-0")
            for (value in ok) {
                RuleValuesCsv.read(line(value), table, CsvSeparator.SEMICOLON, CsvDecimal.POINT).entries.size shouldBe 1
            }
            rejected(line("1234567890123456")).problems.single().message shouldContain "15 significant"
        }

        test("structure problems end the reading at once") {
            val cases =
                mapOf(
                    "empty file" to "",
                    "only a mark" to "\uFEFF",
                    "two marks" to "\uFEFF\uFEFF" + line("1"),
                    "open quote" to csv(HEADER, "\"A1;loose;1;"),
                    "line break in a field" to "$HEADER\r\n\"A\r\n1\";loose;1;\r\n",
                    "NUL" to line("1\u0000"),
                    "tab" to line("1\t"),
                    "DEL" to line("1\u007f"),
                    "single CR" to "$HEADER\rA1;loose;1;\r\n",
                    "CR at the end" to "$HEADER\r\nA1;loose;1;\r",
                    "quote inside" to line("1\"2"),
                    "text after quote" to line("\"1\"2"),
                    "empty line" to csv(HEADER, "", "A1;loose;1;"),
                    "empty last line" to csv(HEADER, "A1;loose;1;") + "\r\n",
                    "sep line" to csv("sep=;", HEADER),
                    "swapped columns" to csv("size;fit;depth [mm];diameter [mm]"),
                    "extra column" to csv("$HEADER;status"),
                    "verification column" to csv("$HEADER;verification"),
                    "wrong unit" to csv("size;fit;diameter [kg];depth [mm]"),
                    "no unit" to csv("size;fit;diameter;depth [mm]"),
                    "missing column" to csv("size;fit;diameter [mm]"),
                    "more fields" to csv(HEADER, "A1;loose;1;2;3"),
                    "fewer fields" to csv(HEADER, "A1;loose;1"),
                )
            for ((name, text) in cases) {
                withClue(name) { rejected(text).problems.size shouldBe 1 }
            }
            rejected(csv("size,fit,diameter [mm],depth [mm]")).problems.single().message shouldContain "--separator"
        }

        test("key cells: unknown, twice and unmasked formulas") {
            rejected(csv(HEADER, "B9;loose;1;")).problems.single().message shouldContain "no row"
            rejected(csv(HEADER, "a1;loose;1;")).problems.single().message shouldContain "no row"
            rejected(csv(HEADER, "A1;loose;;", "A1;loose;;")).problems.single().let {
                it.line shouldBe 3
                it.message shouldContain "twice"
            }
            for (key in listOf("=A1", "+A1", "-A1", "@A1")) {
                rejected(csv(HEADER, "$key;loose;;")).problems.single().message shouldContain "formula"
            }
        }

        test("a field of 80 characters is read, 81 is refused") {
            rejected(line("1".repeat(80))).problems.single().message shouldContain "plain number"
            rejected(line("1".repeat(81))).problems.single().message shouldContain "80 characters"
        }

        test("at most 20 problems are listed, the rest are counted") {
            val rows = List(30) { listOf("r$it", "loose") }
            val big = csvSkeleton(tableJson(rows = rows)).tables.single()
            val lines = rows.map { "${it[0]};loose;x$MARK;" }
            val error = rejected(csv(HEADER, *lines.toTypedArray()), of = big)
            error.problems.size shouldBe 20
            error.more shouldBe 10
            error.message!! shouldContain "and 10 more"
        }

        test("10001 lines are read, one more is refused").config(timeout = 60.seconds) {
            val rows = List(10_000) { listOf("r$it", "loose") }
            val big = csvSkeleton(tableJson(rows = rows)).tables.single()
            val lines = listOf(HEADER) + rows.map { "${it[0]};loose;;" }
            val text = csv(*lines.toTypedArray())
            RuleValuesCsv.read(text, big, CsvSeparator.SEMICOLON, CsvDecimal.POINT).emptyFields shouldBe 20_000
            rejected(text + "r0;loose;;\r\n", of = big).problems.single().message shouldContain "lines"
        }

        test("the size limit is counted in bytes").config(timeout = 60.seconds) {
            val over = "x".repeat(RuleValuesCsv.MAX_BYTES + 1)
            rejected(over).problems.single().message shouldContain "bytes"
            rejected("\u00e4".repeat(RuleValuesCsv.MAX_BYTES / 2 + 1)).problems.single().message shouldContain "bytes"
            rejected("x".repeat(RuleValuesCsv.MAX_BYTES)).problems.single().message shouldContain "80 characters"
        }

        test("a skeleton that hides a formula behind the other separator has no template") {
            for (key in listOf("a;=1", "a,+1", "a\"=1", "a, \"-1", "a; @x", "x,\"\"=1")) {
                val hostile =
                    csvSkeleton(
                        tableJson(keys = listOf("k"), columns = listOf("v" to "mm"), rows = listOf(listOf(key))),
                    ).tables.single()
                for (separator in CsvSeparator.entries) {
                    withClue(key) {
                        val error =
                            shouldThrow<RuleValuesCsvException> { RuleValuesCsv.template(hostile, separator) }
                        error.code shouldBe "KSTEP-N-018"
                        error.message!! shouldNotContain key
                    }
                }
            }
        }

        test("no field of a template starts a formula under either separator") {
            val keys = listOf("=a,b", "-a;b", "a;", "a,", "a\"", "\"a", ";x", ",x", "'=;a", "a;;b")
            val hostile =
                csvSkeleton(
                    tableJson(keys = listOf("k"), columns = listOf("v" to "mm"), rows = keys.map { listOf(it) }),
                ).tables.single()
            for (written in CsvSeparator.entries) {
                val text = RuleValuesCsv.template(hostile, written)
                for (opened in CsvSeparator.entries) {
                    for (row in text.split("\r\n")) {
                        for (field in lenient(row, opened.char)) {
                            withClue("$written $opened $row") {
                                (field.isNotEmpty() && field.first() in "=+-@") shouldBe false
                            }
                        }
                    }
                }
            }
        }

        test("mutated files end only in a CSV refusal").config(timeout = 120.seconds) {
            val golden = csv(HEADER, "A1;loose;$MARK.5;2", "A2;loose;;3")
            val pieces =
                listOf("", ";", ",", "\"", "\r", "\n", "\u0000", "'", "=", "-", ".", "e", " ", "\uFEFF", "9".repeat(90))
            val random = Random(20261226)
            repeat(10_000) {
                val at = random.nextInt(golden.length)
                val drop = random.nextInt(0, minOf(8, golden.length - at) + 1)
                val damaged = golden.replaceRange(at, at + drop, pieces.random(random))
                try {
                    RuleValuesCsv.read(damaged, table, CsvSeparator.SEMICOLON, CsvDecimal.POINT)
                } catch (e: RuleValuesCsvException) {
                    e.message!! shouldNotContain MARK
                }
            }
        }
    })

/** How a forgiving program might split a line: a quote opens a quoted part only at the start of a field. */
private fun lenient(
    line: String,
    separator: Char,
): List<String> {
    val fields = ArrayList<String>()
    val field = StringBuilder()
    var quoted = false
    var start = true
    var i = 0
    while (i < line.length) {
        val c = line[i]
        if (quoted) {
            if (c == '"' && line.getOrNull(i + 1) == '"') {
                field.append('"')
                i++
            } else if (c == '"') {
                quoted = false
            } else {
                field.append(c)
            }
        } else if (c == separator) {
            fields.add(field.toString())
            field.setLength(0)
            start = true
            i++
            continue
        } else if (c == '"' && start) {
            quoted = true
        } else {
            field.append(c)
        }
        start = false
        i++
    }
    fields.add(field.toString())
    return fields
}
