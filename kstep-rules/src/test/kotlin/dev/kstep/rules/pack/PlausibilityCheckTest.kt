package dev.kstep.rules.pack

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

// All numbers, names and texts here are invented.

private val COLUMNS = listOf("a", "b", "c")

private fun columnsJson(columns: List<String>): String =
    columns.joinToString(",", "[", "]") { """{"id":"$it","unit":"mm"}""" }

private fun rowJson(row: List<String>): String = row.joinToString(",", "[", "]") { "\"$it\"" }

/**
 * A filled skeleton with keys `size` and `fit`, `mm` columns and one `entered` cell per non-null value of [values]
 * (column to values by row).
 */
private fun filled(
    checks: List<String>,
    values: Map<String, List<String?>>,
    rows: List<List<String>> = (1..values.values.first().size).map { listOf("s$it", "x") },
    columns: List<String> = COLUMNS,
): FilledSkeleton {
    val declared = if (checks.isEmpty()) "" else ""","checks":[${checks.joinToString(",")}]"""
    val table =
        skeletonTable(columns = columnsJson(columns), rows = rows.joinToString(",", "[", "]") { rowJson(it) })
            .dropLast(1) + declared + "}"
    val cells =
        values.flatMap { (column, byRow) ->
            byRow.mapIndexedNotNull { i, value ->
                value?.let { cell("entered", rowJson(rows[i]), column, it, ORIGIN, null) }
            }
        }
    val content = cells.ifEmpty { listOf(emptyCell(rowJson(rows[0]), columns[0])) }
    val valuesText =
        valuesDocument(
            "tables" to
                "[${valuesTable(columns = columnsJson(columns), cells = content.joinToString(",", "[", "]"))}]",
        )
    return decodeSkeleton(skeletonDocument("tables" to "[$table]", "rules" to null)).fill(decodeValues(valuesText))
}

private fun rowOrder(
    order: String = "increasing",
    columns: String = """["a"]""",
    key: String = "size",
) = """{"kind":"row-order","columns":$columns,"key":"$key","order":"$order"}"""

private fun columnOrder(order: String = "increasing") =
    """{"kind":"column-order","columns":["a","b","c"],"order":"$order"}"""

private fun grid(
    name: String,
    columns: String = """["a"]""",
) = """{"kind":"grid","columns":$columns,"grid":"$name"}"""

private val MAGNITUDE = """{"kind":"neighbour-magnitude","columns":["a"],"key":"size"}"""

private val SUM = """{"kind":"sum","total":"c","parts":["a","b"]}"""

/** `row column [other row or column]` of every finding. */
private fun PlausibilityReport.places(): List<String> =
    findings.map { "${it.row} ${it.column} ${it.otherRow ?: it.otherColumn ?: "-"}" }

private fun one(
    check: String,
    vararg values: String?,
): PlausibilityReport = filled(listOf(check), mapOf("a" to values.toList()), columns = listOf("a")).checkPlausibility()

class PlausibilityCheckTest :
    FunSpec({
        test("row-order: the four orders with equal values") {
            val expected =
                mapOf(
                    "increasing" to listOf("2 a 1", "3 a 2"),
                    "non-decreasing" to listOf("3 a 2"),
                    "decreasing" to listOf("2 a 1"),
                    "non-increasing" to emptyList(),
                )
            for ((order, places) in expected) {
                withClue(order) { one(rowOrder(order), "5", "5", "4").places() shouldBe places }
            }
            val good = one(rowOrder(), "1", "2", "3")
            good.findings shouldBe emptyList()
            good.complete shouldBe true
            good.outcomes.single().done shouldBe 2L
            good.outcomes.single().possible shouldBe 2L
        }

        test("row-order compares with the last filled cell across a gap") {
            val report = one(rowOrder(), "3", null, "2")
            report.places() shouldBe listOf("3 a 1")
            report.outcomes.single().done shouldBe 1L
            report.outcomes.single().possible shouldBe 2L
            report.complete shouldBe false
        }

        test("two keys give two interleaved series") {
            val rows = listOf(listOf("1", "p"), listOf("1", "q"), listOf("2", "p"), listOf("2", "q"))
            val values = mapOf("a" to listOf("1", "100", "2", "1.5"))
            val report = filled(listOf(rowOrder()), values, rows, listOf("a")).checkPlausibility()
            report.places() shouldBe listOf("4 a 2")
            report.outcomes.single().possible shouldBe 2L
            // Along the other key the rows of one size form the series.
            val byFit = filled(listOf(rowOrder(key = "fit")), values, rows, listOf("a")).checkPlausibility()
            byFit.places() shouldBe listOf("4 a 3")
        }

        test("a series of single rows is not performed and never complete") {
            val rows = listOf(listOf("1", "p"), listOf("2", "q"))
            val report =
                filled(listOf(rowOrder()), mapOf("a" to listOf("1", "2")), rows, listOf("a")).checkPlausibility()
            report.findings shouldBe emptyList()
            report.outcomes.single().possible shouldBe 0L
            report.outcomes.single().complete shouldBe false
            report.complete shouldBe false
        }

        test("column-order within a row, in the listed columns") {
            val values =
                mapOf("a" to listOf("1", "3", "1"), "b" to listOf("2", "2", null), "c" to listOf("3", "4", "1"))
            val report = filled(listOf(columnOrder()), values).checkPlausibility()
            report.places() shouldBe listOf("2 b a", "3 c a")
            report.outcomes.single().done shouldBe 5L
            report.outcomes.single().possible shouldBe 6L
            val equal = mapOf("a" to listOf("2"), "b" to listOf("2"), "c" to listOf("2"))
            filled(listOf(columnOrder("non-decreasing")), equal).checkPlausibility().complete shouldBe true
            filled(listOf(columnOrder("decreasing")), equal).checkPlausibility().places() shouldBe
                listOf("1 b a", "1 c b")
        }

        test("grid is exact") {
            one(grid("tenth"), "0.3", "-0.3", "0", "1e100").findings shouldBe emptyList()
            one(grid("tenth"), "0.05").places() shouldBe listOf("1 a -")
            one(grid("twentieth"), "0.05", "-0.15").findings shouldBe emptyList()
            one(grid("thousandth"), "1e-100").places() shouldBe listOf("1 a -")
            one(grid("whole"), "1e100", "3", "3.5", "-4").places() shouldBe listOf("3 a -")
            one(grid("half"), "3.5", "3.25").places() shouldBe listOf("2 a -")
            one(grid("hundredth"), "73125.5", "0.01").findings shouldBe emptyList()
            val gap = one(grid("whole"), "1", null)
            gap.outcomes.single().done shouldBe 1L
            gap.complete shouldBe false
        }

        test("neighbour-magnitude: a factor of ten is a finding, just below is not") {
            one(MAGNITUDE, "2", "20").places() shouldBe listOf("2 a 1")
            one(MAGNITUDE, "20", "2").places() shouldBe listOf("2 a 1")
            one(MAGNITUDE, "2", "19.999999").findings shouldBe emptyList()
            one(MAGNITUDE, "-2", "-25").places() shouldBe listOf("2 a 1")
            one(MAGNITUDE, "10", "11", "1.1", "13").places() shouldBe listOf("3 a 2", "4 a 3")
        }

        test("neighbour-magnitude: gaps, zeros and changes of sign are not performed") {
            for (values in listOf(arrayOf("1", null, "500"), arrayOf("0", "500"), arrayOf("-1", "500"))) {
                withClue(values.toList()) {
                    val report = one(MAGNITUDE, *values)
                    report.findings shouldBe emptyList()
                    report.outcomes.single().done shouldBe 0L
                    report.complete shouldBe false
                }
            }
        }

        test("sum is exact and needs every cell") {
            val values =
                mapOf("a" to listOf("0.1", "1", "1"), "b" to listOf("0.2", "1", null), "c" to listOf("0.3", "3", "1"))
            val report = filled(listOf(SUM), values).checkPlausibility()
            report.places() shouldBe listOf("2 c -")
            report.outcomes.single().done shouldBe 2L
            report.outcomes.single().possible shouldBe 3L
            report.tables.single().checked shouldBe 6L
            report.tables.single().filled shouldBe 8L
        }

        test("coverage: no check, or a column without one, is incomplete") {
            val values = mapOf("a" to listOf("1", "2"), "b" to listOf("1", "2"), "c" to listOf("1", "2"))
            val none = filled(emptyList(), values).checkPlausibility()
            none.complete shouldBe false
            none.outcomes shouldBe emptyList()
            none.tables.single().checked shouldBe 0L
            none.tables.single().undeclared shouldBe CheckKind.entries.toList()

            val part = filled(listOf(grid("whole", """["a","b"]""")), values).checkPlausibility()
            part.outcomes.single().complete shouldBe true
            part.complete shouldBe false
            part.tables.single().checked shouldBe 4L
            part.tables.single().cells shouldBe 6L
            part.tables.single().undeclared shouldBe CheckKind.entries - CheckKind.GRID

            val all = filled(listOf(grid("whole", """["a","b","c"]""")), values).checkPlausibility()
            all.complete shouldBe true
        }

        test("only the first ${'$'}MAX_LISTED_FINDINGS findings are listed") {
            val values = mapOf("a" to List(MAX_LISTED_FINDINGS + 1) { "0.5" })
            val report = filled(listOf(grid("whole")), values, columns = listOf("a")).checkPlausibility()
            report.findings.size shouldBe MAX_LISTED_FINDINGS
            report.more shouldBe 1L
            report.findingCount shouldBe MAX_LISTED_FINDINGS + 1L
            report.outcomes.single().findings shouldBe MAX_LISTED_FINDINGS + 1L
            report.findings.first().row shouldBe 1
        }

        test("nothing is changed and no value or key is shown") {
            val rows = listOf(listOf(SECRET, "x"), listOf("${SECRET}2", "x"))
            val subject =
                filled(listOf(rowOrder(), grid("whole")), mapOf("a" to listOf(VALUE, "7")), rows, listOf("a"))
            val before = CellStatus.entries.map { subject.count(it) }
            val report = subject.checkPlausibility()
            CellStatus.entries.map { subject.count(it) } shouldBe before
            subject.status("demo-holes", rows[0], "a") shouldBe CellStatus.ENTERED
            report.findings.map { it.text() } shouldBe
                listOf(
                    "KSTEP-N-021 table demo-holes, row 2, column a: not in the declared order compared with row 1",
                    "KSTEP-N-021 table demo-holes, row 1, column a: not on the declared grid",
                )
            for (shown in report.findings.flatMap { listOf(it.text(), it.toString()) }) {
                shown shouldNotContain SECRET
                shown shouldNotContain SECRET_NUMBER
            }
        }

        test("a large table with every check and colliding keys").config(timeout = 120.seconds) {
            val columns = (1..RulePackageLimits.MAX_COLUMNS).map { "c$it" }
            // "Aa" and "BB" have the same hash code, so every combination collides.
            val keys =
                (0 until 8192).map { n ->
                    (0 until 13).joinToString("") {
                        if (n shr it and 1 ==
                            0
                        ) {
                            "Aa"
                        } else {
                            "BB"
                        }
                    }
                }
            val rows = keys.mapIndexed { i, key -> listOf(key, if (i % 2 == 0) "x" else "y") }
            val names = columns.joinToString(",", "[", "]") { "\"$it\"" }
            val checks =
                List(4) { """{"kind":"row-order","columns":$names,"key":"size","order":"increasing"}""" } +
                    List(4) { """{"kind":"neighbour-magnitude","columns":$names,"key":"size"}""" } +
                    List(4) { """{"kind":"column-order","columns":$names,"order":"increasing"}""" } +
                    List(4) { grid("thousandth", names) }
            val values = mapOf("c1" to List(rows.size) { if (it < 4000) "${it + 1}" else null })
            val report = filled(checks, values, rows, columns).checkPlausibility()
            report.outcomes.size shouldBe RulePackageLimits.MAX_CHECKS
            report.tables.single().filled shouldBe 4000L
            report.tables.single().cells shouldBe 8192L * RulePackageLimits.MAX_COLUMNS
            report.complete shouldBe false
        }
    })
