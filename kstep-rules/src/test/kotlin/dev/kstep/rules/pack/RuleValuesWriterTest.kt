package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

class RuleValuesWriterTest :
    FunSpec({
        fun at(
            status: String,
            key: String,
            value: String?,
            origin: String? = ORIGIN,
            verification: String? = null,
        ) = cell(status, """["$key","loose"]""", value = value, origin = origin, verification = verification)

        fun read(bytes: ByteArray) = RuleValuesFormat.read(bytes.inputStream())

        fun dump(values: RuleValues): String =
            buildString {
                append(values.skeletonId).append('|').append(values.skeletonEdition)
                append('|').append(values.source.document).append('|').append(values.source.licensee)
                append('|').append(values.source.acquired)
                for (table in values.tables) {
                    append('#').append(table.id).append(table.keys)
                    append(table.columns.map { it.id to it.unit })
                    for (c in table.cells) {
                        append('\n')
                            .append(c.row)
                            .append(c.column)
                            .append(c.status)
                            .append(c.value?.number)
                        append(c.origin?.let { "${it.place}/${it.by}/${it.on}/${it.method}" })
                        append(c.verification?.let { "${it.by}/${it.on}/${it.method}" })
                    }
                }
            }

        test("all four statuses, unicode and hard numbers survive, and the bytes are the same every time") {
            val cells =
                listOf(
                    cell(row = """["a","loose"]""", value = "123456789012345"),
                    at("entered", "b", "1.5e-100"),
                    at("draft", "c", "-0.000123456789012345"),
                    emptyCell("""["d","loose"]"""),
                    at("entered", "e", "1e100"),
                )
            val text =
                valuesDocument(
                    "source" to """{"document":"Blatt Ä 😀 \"x\" \\ /","acquired":"2026-01-05"}""",
                    "tables" to "[${valuesTable(cells = cells.joinToString(",", "[", "]"))}]",
                )
            val values = decodeValues(text)
            val bytes = RuleValuesFormat.write(values)
            RuleValuesFormat.write(values).contentEquals(bytes) shouldBe true
            val again = read(bytes)
            dump(again) shouldBe dump(values)
            RuleValuesFormat.write(again).contentEquals(bytes) shouldBe true
            val written = String(bytes)
            written shouldNotContain "\r"
            written.lines().count { it.contains("\"status\"") } shouldBe 5
            written shouldContain "\"schema\": \"rule-values/0\""
        }

        test("too large a result is refused with KSTEP-N-003").config(timeout = 120.seconds) {
            val rows = List(10_000) { listOf("r$it", "loose") }
            val skeleton = csvSkeleton(tableJson(rows = rows))
            val table = skeleton.tables.single()
            val text = RuleValuesCsv.template(table, CsvSeparator.SEMICOLON).replace(";;\r\n", ";1;2\r\n")
            val read = RuleValuesCsv.read(text, table, CsvSeparator.SEMICOLON, CsvDecimal.POINT)
            val filled = skeleton.fill(skeleton.emptyValues(ValueSource.of("d")).values)
            val result = filled.importCsv(read, "p".repeat(256), "a", LocalDate.of(2026, 3, 2), false)
            val error = shouldThrow<RulePackageException> { RuleValuesFormat.write(result.values) }
            error.code shouldBe "KSTEP-N-003"
        }

        test("a new source takes only one line per text") {
            val bad = listOf("", "  ", "a\nb", "x".repeat(257), "a\u0007")
            for (text in bad) {
                shouldThrow<RulePackageException> { ValueSource.of(text) }.code shouldBe "KSTEP-N-006"
                shouldThrow<RulePackageException> { ValueSource.of("d", licensee = text) }.path shouldBe
                    "/source/licensee"
            }
            val source = ValueSource.of("x".repeat(256), "l", LocalDate.of(2026, 1, 2))
            source.licensee shouldBe "l"
        }

        test("up to 10000 cells are all listed, above that one cell per table").config(timeout = 60.seconds) {
            fun rows(n: Int) = List(n) { listOf("r$it", "loose") }

            for ((count, listed) in listOf(5_000 to 10_000, 5_001 to 1)) {
                val skeleton = csvSkeleton(tableJson(rows = rows(count)))
                val empty = skeleton.emptyValues(ValueSource.of("d"))
                empty.allCellsListed shouldBe (listed == 10_000)
                empty.values.tables
                    .single()
                    .cells.size shouldBe listed
                val again = read(RuleValuesFormat.write(empty.values))
                skeleton.fill(again).count(CellStatus.EMPTY) shouldBe count * 2L
            }
        }
    })
