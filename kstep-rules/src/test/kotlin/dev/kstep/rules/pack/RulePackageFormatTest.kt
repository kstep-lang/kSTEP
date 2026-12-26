package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.MISSING_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.UNKNOWN_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.time.LocalDate

class RulePackageFormatTest :
    FunSpec({
        fun withNumber(number: String) = document("tables" to "[${table(rows = "[${ROW.replace("12.5", number)}]")}]")

        fun numberOf(number: String): Double =
            decode(withNumber(number))
                .tables[0]
                .rows[0]
                .value("diameter")!!
                .number

        test("header and tables are read completely") {
            val pack = RulePackageFormat.read(ByteArrayInputStream(document().toByteArray()))
            pack.id shouldBe "demo-works"
            pack.edition shouldBe "2026-03"
            pack.title shouldBe "Invented demo package"
            pack.coverage shouldBe "Only the invented hole table; nothing else."
            pack.validFrom shouldBe LocalDate.of(2026, 3, 1)
            pack.validUntil shouldBe LocalDate.of(2027, 2, 28)
            pack.jurisdictions shouldBe listOf("DE", "AT")
            pack.sectors shouldBe listOf("machinery")
            val table = pack.table("demo-holes")!!
            table.title shouldBe "Invented holes"
            table.keys shouldBe listOf("size", "fit")
            table.columns.map { it.id to it.unit } shouldBe listOf("diameter" to RuleUnit.MM)
            table.rows.map { it.keys } shouldBe listOf(listOf(SECRET, "loose"))
            val value = table.find(listOf(SECRET, "loose"))!!.value("diameter")!!
            value.number shouldBe 12.5
            value.unit shouldBe RuleUnit.MM
            pack.table("other").shouldBeNull()
            table.rows[0].value("size").shouldBeNull()
        }

        test("find is exact: case and the number of keys matter") {
            val rows = """[{"size":"A1","fit":"loose","diameter":1}]"""
            val table = decode(document("tables" to "[${table(rows = rows)}]")).tables[0]
            table.find(listOf("A1", "loose"))!!.keys shouldBe listOf("A1", "loose")
            table.find(listOf("a1", "loose")).shouldBeNull()
            table.find(listOf("A1")).shouldBeNull()
            table.find(listOf("A1", "loose", "x")).shouldBeNull()
        }

        test("every unit is read") {
            for (unit in RuleUnit.entries) {
                val columns = """[{"id":"diameter","unit":"${unit.id}"}]"""
                decode(document("tables" to "[${table(columns = columns)}]")).tables[0].columns[0].unit shouldBe unit
            }
            RuleUnit.entries.map { it.id } shouldBe listOf("mm", "mm2", "mm3", "deg", "kg", "kg/m3", "1")
        }

        test("validUntil may equal validFrom and may be absent, but not be null or earlier") {
            decode(document("validUntil" to "\"2026-03-01\"")).validUntil shouldBe LocalDate.of(2026, 3, 1)
            decode(document("validUntil" to null)).validUntil.shouldBeNull()
            rejected(WRONG_TYPE) { document("validUntil" to "null") }.path shouldBe "/validUntil"
            rejected(INVALID_VALUE) { document("validUntil" to "\"2026-02-28\"") }.path shouldBe "/validUntil"
        }

        test("any jurisdiction and any sector, only alone") {
            val pack = decode(document("jurisdictions" to """["*"]""", "sectors" to """["*"]"""))
            pack.jurisdictions shouldBe listOf(RulePackage.ANY)
            pack.sectors shouldBe listOf(RulePackage.ANY)
            rejected(INVALID_VALUE) { document("sectors" to """["machinery","*"]""") }.path shouldBe "/sectors/1"
            rejected(DUPLICATE) { document("jurisdictions" to """["*","*"]""") }
            rejected(INVALID_VALUE) { document("jurisdictions" to "[]") }.path shouldBe "/jurisdictions"
            rejected(INVALID_VALUE) { document("jurisdictions" to """["DE\n"]""") }.path shouldBe "/jurisdictions/0"
        }

        test("lists cannot be changed") {
            val pack = decode(document())
            val table = pack.tables[0]
            val lists: List<List<Any>> =
                listOf(
                    pack.jurisdictions,
                    pack.sectors,
                    pack.tables,
                    table.keys,
                    table.columns,
                    table.rows,
                    table.rows[0].keys,
                )
            for (list in lists) {
                shouldThrow<UnsupportedOperationException> { (list as MutableList<Any>).clear() }
            }
        }

        test("numbers: zero, the magnitude range and 15 significant digits") {
            numberOf("-0") shouldBe 0.0
            numberOf("-0.0").toRawBits() shouldBe 0.0.toRawBits()
            numberOf("0e999999999") shouldBe 0.0
            numberOf("-12.5") shouldBe -12.5
            numberOf("1.23456789012345") shouldBe 1.23456789012345
            numberOf("0.000123456789012345000") shouldBe 1.23456789012345e-4
            numberOf("123456789012345000000") shouldBe 1.23456789012345e20
            numberOf("1E-100") shouldBe 1e-100
            numberOf("-1e100") shouldBe -1e100
            for (bad in listOf("1.234567890123456", "1234567890123456", "1.1e100", "9e-101", "1e-999")) {
                withClue(bad) { rejected(INVALID_VALUE) { withNumber(bad) } }
            }
            rejected(INVALID_VALUE) { withNumber("1e-99999999999") }.path shouldBe "/tables/0/rows/0/diameter"
        }

        test("every mandatory field is reported with its path") {
            for (key in header().keys - "validUntil") {
                withClue(key) { rejected(MISSING_FIELD) { document(key to null) }.path shouldBe "/$key" }
            }
            val full = table()
            val parts =
                mapOf(
                    "\"id\":\"demo-holes\"," to "/tables/0/id",
                    "\"keys\":[\"size\",\"fit\"]," to "/tables/0/keys",
                    "\"columns\":[$COLUMN]," to "/tables/0/columns",
                    ",\"rows\":[$ROW]" to "/tables/0/rows",
                    "\"id\":\"diameter\"," to "/tables/0/columns/0/id",
                    ",\"unit\":\"mm\"" to "/tables/0/columns/0/unit",
                    "\"size\":\"$SECRET\"," to "/tables/0/rows/0/size",
                    "\"fit\":\"loose\"," to "/tables/0/rows/0/fit",
                    ",\"diameter\":12.5" to "/tables/0/rows/0/diameter",
                )
            for ((part, path) in parts) {
                withClue(path) {
                    full.contains(part) shouldBe true
                    rejected(MISSING_FIELD) { document("tables" to "[${full.replaceFirst(part, "")}]") }
                        .path shouldBe path
                }
            }
            // The title of a table is optional.
            val untitled = full.replace("\"title\":\"Invented holes\",", "")
            decode(document("tables" to "[$untitled]")).tables[0].title.shouldBeNull()
        }

        test("unknown fields are refused on every level and quoted shortly") {
            val error = rejected(UNKNOWN_FIELD) { document("rules" to "[]") }
            error.path shouldBe ""
            error.message!!.endsWith("unknown field 'rules'") shouldBe true
            for ((part, path) in listOf(
                "\"keys\"" to "/tables/0",
                "\"unit\"" to "/tables/0/columns/0",
                "\"size\":" to "/tables/0/rows/0",
            )) {
                val extra = table().replaceFirst(part, "\"extra\":1,$part")
                rejected(UNKNOWN_FIELD) { document("tables" to "[$extra]") }.path shouldBe path
            }
            rejected(UNKNOWN_FIELD) { document("\u202e".repeat(2000) to "1") }
        }

        test("keys and columns share one name space") {
            val columns = """[{"id":"size","unit":"mm"}]"""
            rejected(DUPLICATE) { document("tables" to "[${table(columns = columns)}]") }
                .path shouldBe "/tables/0/columns/0/id"
            rejected(DUPLICATE) { document("tables" to "[${table(columns = "[$COLUMN,$COLUMN]")}]") }
                .path shouldBe "/tables/0/columns/1/id"
            rejected(DUPLICATE) { document("tables" to "[${table(keys = """["size","size"]""")}]") }
                .path shouldBe "/tables/0/keys/1"
        }

        test("identifier, edition, title and key cell rules") {
            for (bad in listOf("", "A", "1a", "a--b", "a-", "-a", "a_b", "a b", "a\\n")) {
                withClue(bad) { rejected(INVALID_VALUE) { document("id" to "\"$bad\"") }.path shouldBe "/id" }
            }
            for (bad in listOf("", " a", "a ", "a  b", "a@1", "a#1", "\u00e4", "a\\n")) {
                withClue(bad) { rejected(INVALID_VALUE) { document("edition" to "\"$bad\"") }.path shouldBe "/edition" }
            }
            for (bad in listOf("", "  ", "a\\nb", "a\\u202eb")) {
                withClue(bad) { rejected(INVALID_VALUE) { document("title" to "\"$bad\"") }.path shouldBe "/title" }
            }
            for (bad in listOf("", " x", "x ", "\u00e4", "a\\tb")) {
                val row = ROW.replace(SECRET, bad)
                withClue(bad) {
                    rejected(INVALID_VALUE) { document("tables" to "[${table(rows = "[$row]")}]") }
                        .path shouldBe "/tables/0/rows/0/size"
                }
            }
        }

        test("the longest id and edition leave room for a rule of 126 characters in a report") {
            val id = "a".repeat(64)
            val edition = "1".repeat(64)
            val pack = decode(document("id" to "\"$id\"", "edition" to "\"$edition\""))
            val rule = "${pack.id}@${pack.edition}#${"r".repeat(126)}"
            rule.length shouldBe 256
            RuleResult(rule, "model", Subject("part", "x"), RuleStatus.SATISFIED).rule shouldBe rule
        }
    })
