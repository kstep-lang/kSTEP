package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

// All numbers, names and texts here are invented.

private const val FIRST = "73125.5"
private const val COLUMNS = """[{"id":"diameter","unit":"mm"},{"id":"depth","unit":"mm"}]"""

class SecondEntryTest :
    FunSpec({
        val day = LocalDate.of(2026, 4, 1)
        val rows = listOf(listOf("A1", "loose"), listOf("A2", "loose"), listOf("A3", "loose"))
        val skeleton = csvSkeleton(tableJson(rows = rows), tableJson(id = "second", rows = rows))

        fun originBy(
            by: String,
            on: String = "2026-03-02",
        ) = """{"place":"SECRETCELL row 1","by":"$by","on":"$on","method":"typed"}"""

        fun entered(
            row: String = "A1",
            column: String = "diameter",
            value: String = FIRST,
            by: String = "SECRETCELL A",
            status: String = "entered",
        ) = cell(status, """["$row","loose"]""", column, value, originBy(by), null)

        fun verified(row: String = "A1") = cell(row = """["$row","loose"]""")

        fun existing(vararg cells: String): FilledSkeleton {
            val table = valuesTable(columns = COLUMNS, cells = cells.joinToString(",", "[", "]"))
            val other =
                valuesTable(id = "second", columns = COLUMNS, cells = "[${cell(row = """["A2","loose"]""")}]")
            return skeleton.fill(decodeValues(valuesDocument("tables" to "[$table,$other]")))
        }

        fun read(vararg lines: String): CsvTable =
            RuleValuesCsv.read(
                csv(HEADER, *lines),
                skeleton.table("demo-holes")!!,
                CsvSeparator.SEMICOLON,
                CsvDecimal.POINT,
            )

        fun FilledSkeleton.second(
            vararg lines: String,
            by: String = "SECRETCELL B",
        ) = verifyEntry(read(*lines), by, day)

        fun SecondEntryResult.cell(
            row: String = "A1",
            column: String = "diameter",
        ) = values.table("demo-holes")!!.cell(listOf(row, "loose"), column)!!

        fun SecondEntryResult.counts() =
            listOf(verifiedByOther, verifiedBySamePerson, alreadyVerified, differing, withoutFirstEntry)

        test("the same number from another person makes the cell verified and keeps value and origin") {
            val filled = existing(entered())
            val before = filled.values.table("demo-holes")!!.cell(listOf("A1", "loose"), "diameter")!!
            val result = filled.second("A1;loose;$FIRST;")
            result.counts() shouldBe listOf(1, 0, 0, 0, 0)
            val cell = result.cell()
            cell.status shouldBe CellStatus.VERIFIED
            cell.value!!.number shouldBe 73125.5
            cell.origin shouldBe before.origin
            cell.origin!!.method shouldBe EntryMethod.TYPED
            cell.verification!!.method shouldBe VerificationMethod.DOUBLE_ENTRY
            cell.verification.by shouldBe "SECRETCELL B"
            cell.verification.on shouldBe day
            result.complete shouldBe true
        }

        test("spelling variants of a name are the same person") {
            for (name in listOf("A. B.", "ab", "AB", " a b ", "a-b", "\uFF21\uFF22")) {
                withClue(name) {
                    val result = existing(entered(by = "A. B.")).second("A1;loose;$FIRST;", by = name)
                    result.counts() shouldBe listOf(0, 1, 0, 0, 0)
                    result.cell().verification!!.method shouldBe VerificationMethod.DOUBLE_ENTRY_SAME_PERSON
                }
            }
            samePerson("A. B.", "ab") shouldBe true
            samePerson("AB", "AC") shouldBe false
            // The written file is accepted by the reader.
            val result = existing(entered(by = "A. B.")).second("A1;loose;$FIRST;", by = "A. B.")
            RuleValuesFormat.decode(RuleValuesFormat.write(result.values))
        }

        test("the method is chosen per cell") {
            val result =
                existing(entered(by = "X"), entered(column = "depth", by = "Y"))
                    .second("A1;loose;$FIRST;$FIRST", by = "y")
            result.counts() shouldBe listOf(1, 1, 0, 0, 0)
            result.cell().verification!!.method shouldBe VerificationMethod.DOUBLE_ENTRY
            result.cell(column = "depth").verification!!.method shouldBe VerificationMethod.DOUBLE_ENTRY_SAME_PERSON
            RuleValuesFormat.decode(RuleValuesFormat.write(result.values))
        }

        test("a difference in the last digit stays entered, the other cells are taken") {
            val result =
                existing(entered(), entered(column = "depth"), entered("A2"))
                    .second("A1;loose;73125.6;$FIRST", "A2;loose;$FIRST;")
            result.counts() shouldBe listOf(2, 0, 0, 1, 0)
            result.cell().status shouldBe CellStatus.ENTERED
            result.cell().value!!.number shouldBe 73125.5
            result.cell().verification.shouldBeNull()
            result.cell(column = "depth").status shouldBe CellStatus.VERIFIED
            result.cell("A2").status shouldBe CellStatus.VERIFIED
            result.problems.map { it.text() } shouldBe
                listOf(
                    "KSTEP-N-022 table demo-holes, row 1, column diameter: the two entries differ; " +
                        "the cell stays 'entered'",
                )
        }

        test("numbers are compared exactly as numbers") {
            for ((first, second) in listOf("12.50" to "12.5", "12.5" to "12.50", "-0" to "0", "0" to "-0")) {
                withClue("$first / $second") {
                    existing(entered(value = first)).second("A1;loose;$second;").verified shouldBe 1
                }
            }
            existing(entered(value = "12.5")).second("A1;loose;12.500000000001;").differing shouldBe 1
        }

        test("every status with the same and another number") {
            val statuses =
                listOf(
                    "missing" to emptyCell("""["A3","loose"]"""),
                    "empty" to emptyCell("""["A1","loose"]"""),
                    "draft" to entered(status = "draft"),
                    "entered" to entered(),
                    "verified" to verified(),
                )
            for ((status, stored) in statuses) {
                for (value in listOf(FIRST, "5")) {
                    withClue("$status $value") {
                        val filled = existing(stored)
                        val result = filled.second("A1;loose;$value;")
                        val same = value == FIRST
                        when (status) {
                            "missing", "empty", "draft" -> {
                                result.counts() shouldBe listOf(0, 0, 0, 0, 1)
                                result.values shouldBeSameInstanceAs filled.values
                                val stays = if (status == "draft") "draft" else "empty"
                                result.problems.single().text() shouldBe
                                    "KSTEP-N-022 table demo-holes, row 1, column diameter: " +
                                    "no first entry to compare with; the cell stays '$stays'"
                            }
                            "entered" ->
                                if (same) {
                                    result.counts() shouldBe listOf(1, 0, 0, 0, 0)
                                } else {
                                    result.counts() shouldBe listOf(0, 0, 0, 1, 0)
                                    result.values shouldBeSameInstanceAs filled.values
                                }
                            else -> {
                                result.counts() shouldBe listOf(0, 0, if (same) 1 else 0, if (same) 0 else 1, 0)
                                result.values shouldBeSameInstanceAs filled.values
                                val kept = result.cell().verification!!
                                kept.by shouldBe "SECRETCELL B"
                                kept.on shouldBe LocalDate.of(2026, 3, 3)
                                kept.method shouldBe VerificationMethod.DOUBLE_ENTRY
                            }
                        }
                    }
                }
            }
        }

        test("a verified cell is not raised by another person") {
            val stored =
                cell(
                    "verified",
                    """["A1","loose"]""",
                    value = FIRST,
                    origin = originBy("A"),
                    verification = """{"by":"A","on":"2026-03-03","method":"double-entry-same-person"}""",
                )
            val result = existing(stored).second("A1;loose;$FIRST;", by = "B")
            result.alreadyVerified shouldBe 1
            result.cell().verification!!.method shouldBe VerificationMethod.DOUBLE_ENTRY_SAME_PERSON
        }

        test("the row is that of the skeleton and the findings follow the skeleton") {
            val filled =
                existing(
                    entered(),
                    entered(column = "depth"),
                    entered("A2"),
                    entered("A3"),
                )
            val result = filled.second("A3;loose;1;", "A2;loose;2;", "A1;loose;3;4")
            result.problems.map { "${it.row} ${it.column}" } shouldBe
                listOf("1 diameter", "1 depth", "2 diameter", "3 diameter")
            result.differing shouldBe 4
        }

        test("cells without a second entry and empty fields") {
            val filled =
                existing(
                    entered(),
                    entered(column = "depth", status = "draft"),
                    entered("A2"),
                    verified("A3"),
                )
            val partial = filled.second("A1;loose;$FIRST;")
            partial.withoutSecondEntry shouldBe 2
            partial.complete shouldBe false

            val none = filled.second("A1;loose;;", "A2;loose;;")
            none.counts() shouldBe listOf(0, 0, 0, 0, 0)
            none.withoutSecondEntry shouldBe 3
            none.complete shouldBe false
            none.values shouldBeSameInstanceAs filled.values

            existing(verified()).second().complete shouldBe false
            existing(verified(), emptyCell("""["A2","loose"]""")).second("A1;loose;$FIRST;").complete shouldBe true
        }

        test("a value table that is missing has no first entry") {
            val columns = """[{"id":"diameter","unit":"mm"},{"id":"depth","unit":"mm"}]"""
            val other = valuesTable(id = "second", columns = columns, cells = "[${verified("A2")}]")
            val filled = skeleton.fill(decodeValues(valuesDocument("tables" to "[$other]")))
            val result = filled.second("A1;loose;1;2")
            result.withoutFirstEntry shouldBe 2
            result.values shouldBeSameInstanceAs filled.values
        }

        test("other tables, the order of the cells and the file format stay") {
            val filled = existing(entered("A3"), entered(), entered("A2"))
            val result = filled.second("A1;loose;$FIRST;", "A2;loose;$FIRST;")
            result.values
                .table("demo-holes")!!
                .cells
                .map { it.row.first() } shouldBe listOf("A3", "A1", "A2")
            result.values.tables.map { it.id } shouldBe listOf("demo-holes", "second")
            result.values.table("second") shouldBeSameInstanceAs filled.values.table("second")
            result.values.source shouldBeSameInstanceAs filled.values.source
            val again = RuleValuesFormat.decode(RuleValuesFormat.write(result.values))
            val method =
                again
                    .table("demo-holes")!!
                    .cell(listOf("A1", "loose"), "diameter")!!
                    .verification!!
                    .method
            method shouldBe VerificationMethod.DOUBLE_ENTRY
        }

        test("a day before the origin and a bad name are refused") {
            val origin = originBy("A", "2026-05-01")
            val late =
                existing(cell("entered", """["A1","loose"]""", value = FIRST, origin = origin, verification = null))
            for (value in listOf(FIRST, "5")) {
                val error = shouldThrow<RulePackageException> { late.second("A1;loose;$value;") }
                error.message!! shouldContain "KSTEP-N-006"
                error.path shouldBe "/verification/on"
            }
            for (by in listOf("", "x".repeat(65), "a\nb")) {
                withClue(by.length) {
                    val error = shouldThrow<RulePackageException> { existing(entered()).second("A1;loose;1;", by = by) }
                    error.message!! shouldContain "KSTEP-N-006"
                    error.path shouldBe "/verification/by"
                }
            }
        }

        test("no finding, text or message holds a value, a key or a person") {
            val filled = existing(entered(), entered(column = "depth", status = "draft"))
            val result = filled.second("A1;loose;999.25;$FIRST")
            val shown =
                result.problems.flatMap { listOf(it.text(), it.toString()) } + result.toString() +
                    shouldThrow<RulePackageException> { filled.second(by = "SECRETCELL\nx") }.stackTraceToString()
            for (text in shown) {
                text shouldNotContain SECRET_NUMBER
                text shouldNotContain "999"
                text shouldNotContain "SECRETCELL"
                text shouldNotContain "A1"
            }
        }

        test("10000 rows are compared and at most 50 findings are listed").config(timeout = 180.seconds) {
            val large = List(10_000) { listOf("r$it", "loose") }
            val shape = csvSkeleton(tableJson(columns = listOf("diameter" to "mm"), rows = large))
            val origin = """{"place":"p","by":"a","on":"2026-03-02","method":"typed"}"""
            val cells =
                large.joinToString(",", "[", "]") {
                    cell("entered", """["${it[0]}","loose"]""", value = "1.5", origin = origin, verification = null)
                }
            val table = valuesTable(columns = """[{"id":"diameter","unit":"mm"}]""", cells = cells)
            val filled = shape.fill(decodeValues(valuesDocument("tables" to "[$table]")))
            val lines = large.indices.reversed().map { "r$it;loose;${if (it % 2 == 0) "1.5" else "2.5"}" }
            val second =
                RuleValuesCsv.read(
                    csv("size;fit;diameter [mm]", *lines.toTypedArray()),
                    shape.table("demo-holes")!!,
                    CsvSeparator.SEMICOLON,
                    CsvDecimal.POINT,
                )
            val result = filled.verifyEntry(second, "b", day)
            result.verified shouldBe 5_000
            result.differing shouldBe 5_000
            result.problems.size shouldBe MAX_LISTED_FINDINGS
            result.more shouldBe 5_000 - MAX_LISTED_FINDINGS
            result.problems.map { it.row } shouldBe (0 until MAX_LISTED_FINDINGS).map { it * 2 + 2 }
            RuleValuesFormat.decode(RuleValuesFormat.write(result.values))
        }
    })
