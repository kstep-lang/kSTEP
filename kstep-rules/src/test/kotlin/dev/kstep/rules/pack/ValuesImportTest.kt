package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.LocalDate

private const val OLD = "73125.5"

class ValuesImportTest :
    FunSpec({
        val day = LocalDate.of(2026, 4, 1)
        val rows = listOf(listOf("A1", "loose"), listOf("A2", "loose"))
        val skeleton = csvSkeleton(tableJson(rows = rows), tableJson(id = "second", rows = rows))

        fun existing(vararg cells: String): FilledSkeleton {
            val columns = """[{"id":"diameter","unit":"mm"},{"id":"depth","unit":"mm"}]"""
            val table = valuesTable(columns = columns, cells = cells.joinToString(",", "[", "]"))
            val other =
                valuesTable(id = "second", columns = columns, cells = "[${cell(row = """["A2","loose"]""")}]")
            return skeleton.fill(decodeValues(valuesDocument("tables" to "[$table,$other]")))
        }

        fun old(status: String) =
            when (status) {
                "empty" -> emptyCell("""["A1","loose"]""")
                "verified" -> cell(row = """["A1","loose"]""")
                else -> cell(status, """["A1","loose"]""", verification = null)
            }

        fun read(value: String): CsvTable =
            RuleValuesCsv.read(
                csv(HEADER, "A1;loose;$value;", "A2;loose;;"),
                skeleton.table("demo-holes")!!,
                CsvSeparator.SEMICOLON,
                CsvDecimal.POINT,
            )

        fun FilledSkeleton.take(
            value: String,
            replace: Boolean = false,
        ) = importCsv(read(value), "new place", "N", day, replace)

        fun ValuesImport.target() = values.table("demo-holes")!!.cell(listOf("A1", "loose"), "diameter")!!

        fun ValuesImport.counts() = listOf(captured, replaced, unchanged)

        test("empty and missing cells are captured as entered and imported") {
            for (filled in listOf(existing(old("empty")), existing(emptyCell("""["A2","loose"]""")))) {
                for (replace in listOf(false, true)) {
                    val result = filled.take("5", replace)
                    result.counts() shouldBe listOf(1, 0, 0)
                    val cell = result.target()
                    cell.status shouldBe CellStatus.ENTERED
                    cell.value!!.number shouldBe 5.0
                    cell.origin!!.method shouldBe EntryMethod.IMPORTED
                    cell.origin!!.place shouldBe "new place"
                    cell.origin!!.by shouldBe "N"
                    cell.origin!!.on shouldBe day
                    cell.verification.shouldBeNull()
                }
            }
        }

        test("a draft conflicts without --replace and becomes entered with it") {
            for (value in listOf(OLD, "5")) {
                val error = shouldThrow<RuleValuesCsvException> { existing(old("draft")).take(value) }
                error.code shouldBe "KSTEP-N-019"
                error.message!! shouldContain "line 2, column 3: the cell is already 'draft'"
                val result = existing(old("draft")).take(value, replace = true)
                result.counts() shouldBe listOf(0, 1, 0)
                result.target().status shouldBe CellStatus.ENTERED
                result.target().origin!!.method shouldBe EntryMethod.IMPORTED
            }
        }

        test("an entered cell keeps its origin for the same value and is replaced only on request") {
            for (replace in listOf(false, true)) {
                val result = existing(old("entered")).take(OLD, replace)
                result.counts() shouldBe listOf(0, 0, 1)
                result.target().origin!!.method shouldBe EntryMethod.TYPED
            }
            shouldThrow<RuleValuesCsvException> { existing(old("entered")).take("5") }.code shouldBe "KSTEP-N-019"
            val replaced = existing(old("entered")).take("5", replace = true)
            replaced.counts() shouldBe listOf(0, 1, 0)
            replaced.target().value!!.number shouldBe 5.0
        }

        test("a verified cell is never changed, also with --replace, and the same value is not a change") {
            for (replace in listOf(false, true)) {
                val error = shouldThrow<RuleValuesCsvException> { existing(old("verified")).take("5", replace) }
                error.code shouldBe "KSTEP-N-019"
                error.message!! shouldContain "already 'verified'"
                val result = existing(old("verified")).take(OLD, replace)
                result.counts() shouldBe listOf(0, 0, 1)
                result.target().status shouldBe CellStatus.VERIFIED
                result.target().verification!!.by shouldBe "SECRETCELL B"
            }
        }

        test("one conflict stops everything, and nothing of the input is in the error") {
            val filled = existing(old("verified"))
            val table =
                RuleValuesCsv.read(
                    csv(HEADER, "A1;loose;888123;", "A2;loose;888123;"),
                    skeleton.table("demo-holes")!!,
                    CsvSeparator.SEMICOLON,
                    CsvDecimal.POINT,
                )
            val error = shouldThrow<RuleValuesCsvException> { filled.importCsv(table, "p888123", "b", day, true) }
            error.problems.size shouldBe 1
            error.cause.shouldBeNull()
            for (shown in listOf(error.message!!, error.toString(), error.stackTraceToString())) {
                shown shouldNotContain "888123"
                shown shouldNotContain "73125"
                shown shouldNotContain "SECRET"
                shown shouldNotContain "loose"
            }
        }

        test("other tables stay, the order is that of the skeleton, a missing table goes to its place") {
            val second =
                valuesTable(
                    id = "second",
                    columns = """[{"id":"diameter","unit":"mm"},{"id":"depth","unit":"mm"}]""",
                    cells = "[${cell(row = """["A2","loose"]""")}]",
                )
            val filled = skeleton.fill(decodeValues(valuesDocument("tables" to "[$second]")))
            val table =
                RuleValuesCsv.read(
                    csv(HEADER, "A2;loose;4;3", "A1;loose;2;1"),
                    skeleton.table("demo-holes")!!,
                    CsvSeparator.SEMICOLON,
                    CsvDecimal.POINT,
                )
            val result = filled.importCsv(table, "p", "b", day, false)
            result.values.tables.map { it.id } shouldBe listOf("demo-holes", "second")
            result.values
                .table("demo-holes")!!
                .cells
                .map { it.value!!.number } shouldBe listOf(2.0, 1.0, 4.0, 3.0)
            result.values
                .table("second")!!
                .cells
                .single()
                .status shouldBe CellStatus.VERIFIED
            RuleValuesFormat.write(result.values)
        }

        test("nothing to take over changes nothing") {
            val filled = existing(old("entered"))
            val table =
                RuleValuesCsv.read(
                    csv(HEADER, "A1;loose;;", "A2;loose;;"),
                    skeleton.table("demo-holes")!!,
                    CsvSeparator.SEMICOLON,
                    CsvDecimal.POINT,
                )
            val result = filled.importCsv(table, "p", "b", day, true)
            result.counts() shouldBe listOf(0, 0, 0)
            (result.values === filled.values) shouldBe true
        }

        test("place and by are one line each") {
            val filled = existing(old("empty"))
            val table = read("5")
            for ((place, by) in listOf("" to "b", "x".repeat(257) to "b", "p" to "x".repeat(65), "p" to "a\nb")) {
                withClue("$place|$by") {
                    shouldThrow<RulePackageException> { filled.importCsv(table, place, by, day, false) }.code shouldBe
                        "KSTEP-N-006"
                }
            }
            filled.importCsv(table, "x".repeat(256), "y".repeat(64), day, false).captured shouldBe 1
        }
    })
