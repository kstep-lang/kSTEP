package dev.kstep.rules.pack

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

class RuleValuesCsvTest :
    FunSpec({
        val table = csvSkeleton().tables.single()

        fun numbers(csv: CsvTable) = csv.entries.map { Triple(it.row, it.valueColumn, it.value.number) }

        test("the template is ASCII, CRLF, without a mark, one line per row") {
            RuleValuesCsv.template(table, CsvSeparator.SEMICOLON) shouldBe
                csv(HEADER, "A1;loose;;", "A2;loose;;")
            RuleValuesCsv.template(table, CsvSeparator.COMMA) shouldBe
                csv("size,fit,diameter [mm],depth [mm]", "A1,loose,,", "A2,loose,,")
        }

        test("a template read back holds no entry") {
            for (separator in CsvSeparator.entries) {
                val text = RuleValuesCsv.template(table, separator)
                val read = RuleValuesCsv.read(text, table, separator, CsvDecimal.POINT)
                read.entries.size shouldBe 0
                read.emptyFields shouldBe 4
            }
        }

        test("separators, decimal signs, line ends, the mark and a missing last line end") {
            val cases =
                listOf(
                    Triple(csv(HEADER, "A1;loose;1,5;-2", "A2;loose;;0,25"), CsvSeparator.SEMICOLON, CsvDecimal.COMMA),
                    Triple(csv(HEADER, "A1;loose;1.5;-2", "A2;loose;;0.25"), CsvSeparator.SEMICOLON, CsvDecimal.POINT),
                )
            for ((text, separator, decimal) in cases) {
                val variants =
                    listOf(text, text.replace("\r\n", "\n"), "\uFEFF$text", text.removeSuffix("\r\n"))
                for (variant in variants) {
                    val read = RuleValuesCsv.read(variant, table, separator, decimal)
                    numbers(read) shouldBe
                        listOf(
                            Triple(listOf("A1", "loose"), "diameter", 1.5),
                            Triple(listOf("A1", "loose"), "depth", -2.0),
                            Triple(listOf("A2", "loose"), "depth", 0.25),
                        )
                    read.emptyFields shouldBe 1
                    read.entries.map { it.line to it.column } shouldBe listOf(2 to 3, 2 to 4, 3 to 4)
                }
            }
            val comma = "size,fit,diameter [mm],depth [mm]\n\"A1\",loose,\"1.5\",-0\nA2,loose,123456789012345,\n"
            numbers(RuleValuesCsv.read(comma, table, CsvSeparator.COMMA, CsvDecimal.POINT)).map { it.third } shouldBe
                listOf(1.5, 0.0, 123456789012345.0)
        }

        test("rows may be missing and units without a slash or with one are headers") {
            val units = csvSkeleton(tableJson(columns = listOf("d" to "kg/m3", "n" to "1"))).tables.single()
            val read =
                RuleValuesCsv.read(
                    csv("size;fit;d [kg/m3];n [1]"),
                    units,
                    CsvSeparator.SEMICOLON,
                    CsvDecimal.POINT,
                )
            read.entries.size shouldBe 0
        }

        test("key cells that start like a formula or with a quote are masked and unmasked exactly") {
            val keys = listOf("=x", "-20", "'x", "''x", "a,b", "a\"b", "@y", "+1", "a;b", "x=y")
            val shaped =
                csvSkeleton(
                    tableJson(keys = listOf("k"), columns = listOf("v" to "mm"), rows = keys.map { listOf(it) }),
                ).tables
                    .single()
            for (separator in CsvSeparator.entries) {
                val text = RuleValuesCsv.template(shaped, separator)
                val filled =
                    text
                        .lines()
                        .filter { it.isNotEmpty() }
                        .drop(1)
                        .joinToString("\r\n", "") { it + "5" }
                val all = text.lines().first().removeSuffix("\r") + "\r\n" + filled + "\r\n"
                val read = RuleValuesCsv.read(all, shaped, separator, CsvDecimal.POINT)
                withClue(separator) { read.entries.map { it.row.single() } shouldBe keys }
            }
            val text = RuleValuesCsv.template(shaped, CsvSeparator.SEMICOLON)
            text.lines()[1] shouldBe "'=x;"
        }

        test("10000 rows with a long key stay within the limits").config(timeout = 120.seconds) {
            val rows = List(10_000) { listOf("k$it", "loose") }
            val big = csvSkeleton(tableJson(rows = rows))
            val shaped = big.tables.single()
            val text = RuleValuesCsv.template(shaped, CsvSeparator.SEMICOLON).replace(";;\r\n", ";1.5;2\r\n")
            val read = RuleValuesCsv.read(text, shaped, CsvSeparator.SEMICOLON, CsvDecimal.POINT)
            read.entries.size shouldBe 20_000
            val filled = big.fill(big.emptyValues(ValueSource.of("d")).values)
            val result = filled.importCsv(read, "p", "a", LocalDate.of(2026, 3, 2), false)
            result.captured shouldBe 20_000
        }
    })
