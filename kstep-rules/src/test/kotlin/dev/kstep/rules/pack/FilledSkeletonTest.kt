package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.SKELETON_MISMATCH
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

private const val TWO_COLUMNS = """[{"id":"diameter","unit":"mm"},{"id":"depth","unit":"mm"}]"""
private const val ROWS = """[["a","x"],["b","x"],["c","x"]]"""

class FilledSkeletonTest :
    FunSpec({
        val skeleton =
            decodeSkeleton(
                skeletonDocument(
                    "tables" to
                        "[${skeletonTable(columns = TWO_COLUMNS, rows = ROWS)}," +
                        "${skeletonTable(id = "second", columns = TWO_COLUMNS, rows = ROWS)}]",
                ),
            )

        fun values(
            keys: String = """["size","fit"]""",
            columns: String = TWO_COLUMNS,
            id: String = "demo-holes",
            cells: String =
                "[" +
                    listOf(
                        cell(row = """["a","x"]"""),
                        cell("entered", row = """["b","x"]""", verification = null),
                        cell("draft", row = """["c","x"]""", verification = null),
                        cell("draft", row = """["c","x"]""", column = "depth", verification = null),
                        emptyCell("""["a","x"]""", "depth"),
                    ).joinToString(",") +
                    "]",
        ) = decodeValues(valuesDocument("tables" to "[${valuesTable(id, keys, columns, cells)}]"))

        test("status of every kind of cell, with a missing table and missing cells as empty") {
            val filled = skeleton.fill(values())
            filled.status("demo-holes", listOf("a", "x"), "diameter") shouldBe CellStatus.VERIFIED
            filled.status("demo-holes", listOf("b", "x"), "diameter") shouldBe CellStatus.ENTERED
            filled.status("demo-holes", listOf("c", "x"), "diameter") shouldBe CellStatus.DRAFT
            filled.status("demo-holes", listOf("a", "x"), "depth") shouldBe CellStatus.EMPTY
            filled.status("demo-holes", listOf("b", "x"), "depth") shouldBe CellStatus.EMPTY
            filled.status("second", listOf("a", "x"), "depth") shouldBe CellStatus.EMPTY
            filled.status("other", listOf("a", "x"), "depth").shouldBeNull()
            filled.status("second", listOf("z", "x"), "depth").shouldBeNull()
            filled.status("second", listOf("a", "x"), "width").shouldBeNull()
            filled.count(CellStatus.VERIFIED) shouldBe 1L
            filled.count(CellStatus.ENTERED) shouldBe 1L
            filled.count(CellStatus.DRAFT) shouldBe 2L
            // Twelve cells in the skeleton, four of them captured.
            filled.count(CellStatus.EMPTY) shouldBe 8L
        }

        test("every difference is a mismatch that names nothing") {
            val good =
                valuesDocument(
                    "tables" to "[${valuesTable(columns = TWO_COLUMNS, cells = "[${emptyCell("""["a","x"]""")}]")}]",
                )

            fun changed(
                old: String,
                new: String,
            ) = decodeValues(good.replaceFirst(old, new))

            val cases =
                listOf(
                    Triple("id", "/skeleton/id", changed("demo-works", "other-73125")),
                    Triple("edition", "/skeleton/edition", changed("2026-03\"", "73125\"")),
                    Triple("table", "/tables/0/id", values(id = "t73125")),
                    Triple("key order", "/tables/0/keys", values(keys = """["fit","size"]""")),
                    Triple("key name", "/tables/0/keys", values(keys = """["size","t73125"]""")),
                    Triple(
                        "column order",
                        "/tables/0/columns",
                        values(columns = """[{"id":"depth","unit":"mm"},{"id":"diameter","unit":"mm"}]"""),
                    ),
                    Triple(
                        "unit",
                        "/tables/0/columns",
                        values(columns = TWO_COLUMNS.replaceFirst("\"mm\"", "\"kg\"")),
                    ),
                    Triple(
                        "extra column",
                        "/tables/0/columns",
                        values(columns = TWO_COLUMNS.dropLast(1) + """,{"id":"t73125","unit":"1"}]"""),
                    ),
                    Triple("missing column", "/tables/0/columns", values(columns = "[$COLUMN]", cells = "[${cell()}]")),
                    Triple("row", "/tables/0/cells/0/row", values(cells = "[${cell(row = """["SECRETCELL","x"]""")}]")),
                )
            for ((name, path, other) in cases) {
                withClue(name) {
                    val error = shouldThrow<RulePackageException> { skeleton.fill(other) }
                    checkQuiet(error, SKELETON_MISMATCH, "rule values")
                    error.code shouldBe "KSTEP-N-014"
                    error.path shouldBe path
                    error.message!! shouldNotContain "demo"
                    error.message!! shouldNotContain "diameter"
                }
            }
        }
    })
