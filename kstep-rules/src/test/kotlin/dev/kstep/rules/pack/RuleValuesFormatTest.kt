package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.MISSING_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.UNKNOWN_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.UNSUPPORTED_SCHEMA
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.time.LocalDate

private val ROW_KEYS = listOf(SECRET, "loose")

class RuleValuesFormatTest :
    FunSpec({
        fun only(text: String): ValueCell = decodeValues(text).tables[0].cells.single()

        test("a full document") {
            val values = RuleValuesFormat.read(ByteArrayInputStream(valuesDocument().toByteArray()))
            values.skeletonId shouldBe "demo-works"
            values.skeletonEdition shouldBe "2026-03"
            values.source.licensee shouldBe "SECRETCELL Ltd"
            values.source.acquired shouldBe LocalDate.of(2026, 1, 5)
            val cell = values.table("demo-holes")!!.cell(ROW_KEYS, "diameter")!!
            cell.value!!.number shouldBe 73125.5
            cell.value!!.unit shouldBe RuleUnit.MM
            cell.origin!!.method shouldBe EntryMethod.TYPED
            cell.verification!!.method shouldBe VerificationMethod.DOUBLE_ENTRY
            values.table("demo-holes")!!.cell(listOf("$SECRET\nloose"), "diameter").shouldBeNull()
            values.table("demo-holes")!!.cell(listOf("A3", "loose"), "diameter").shouldBeNull()
        }

        test("optional source fields") {
            val values = decodeValues(valuesDocument("source" to """{"document":"sheet"}"""))
            values.source.licensee.shouldBeNull()
            values.source.acquired.shouldBeNull()
        }

        test("one valid cell per status") {
            only(valuesWith(emptyCell())).let {
                it.status shouldBe CellStatus.EMPTY
                it.value.shouldBeNull()
                it.origin.shouldBeNull()
                it.verification.shouldBeNull()
            }
            for (status in listOf("draft", "entered")) {
                only(valuesWith(cell(status, verification = null))).let {
                    it.status.id shouldBe status
                    it.value.shouldNotBeNull()
                    it.origin.shouldNotBeNull()
                    it.verification.shouldBeNull()
                }
            }
            only(valuesWith(cell())).verification.shouldNotBeNull()
        }

        test("the whole matrix of status and fields") {
            for (status in CellStatus.entries) {
                for (mask in 0 until 8) {
                    val value = mask and 1 != 0
                    val origin = mask and 2 != 0
                    val verification = mask and 4 != 0
                    val text =
                        valuesWith(
                            cell(
                                status.id,
                                value = VALUE.takeIf { value },
                                origin = ORIGIN.takeIf { origin },
                                verification = VERIFICATION.takeIf { verification },
                            ),
                        )
                    val valid =
                        when (status) {
                            CellStatus.EMPTY -> mask == 0
                            CellStatus.DRAFT, CellStatus.ENTERED -> mask == 3
                            CellStatus.VERIFIED -> mask == 7
                        }
                    withClue("$status value=$value origin=$origin verification=$verification") {
                        if (valid) {
                            only(text).status shouldBe status
                        } else {
                            val forbidden =
                                when (status) {
                                    CellStatus.EMPTY -> mask != 0
                                    CellStatus.DRAFT, CellStatus.ENTERED -> verification
                                    CellStatus.VERIFIED -> false
                                }
                            valuesRejected(if (forbidden) INVALID_VALUE else MISSING_FIELD) { text }
                        }
                    }
                }
            }
        }

        test("only 'verified' counts as verified") {
            CellStatus.entries.associateWith { it.isVerified } shouldBe
                mapOf(
                    CellStatus.EMPTY to false,
                    CellStatus.DRAFT to false,
                    CellStatus.ENTERED to false,
                    CellStatus.VERIFIED to true,
                )
        }

        test("a forbidden field is not decoded") {
            valuesRejected(INVALID_VALUE) { valuesWith(cell("empty", value = "\"x\"", origin = null)) }
                .path shouldBe "/tables/0/cells/0/value"
        }

        test("the date and the person of a verification") {
            fun verification(
                by: String,
                on: String,
                method: String,
            ) = valuesWith(cell(verification = """{"by":"$by","on":"$on","method":"$method"}"""))

            valuesRejected(INVALID_VALUE) { verification("B", "2026-03-01", "double-entry") }
                .path shouldBe "/tables/0/cells/0/verification/on"
            only(verification("B", "2026-03-02", "double-entry")).status shouldBe CellStatus.VERIFIED
            valuesRejected(INVALID_VALUE) { verification("$SECRET A", "2026-03-03", "double-entry") }
                .path shouldBe "/tables/0/cells/0/verification/by"
            only(verification("$SECRET A", "2026-03-03", "double-entry-same-person")).verification!!.method shouldBe
                VerificationMethod.DOUBLE_ENTRY_SAME_PERSON
        }

        test("cells, columns and keys") {
            valuesRejected(DUPLICATE) { valuesWith(cell(), emptyCell("""["SECRETCELL","loose"]""")) }
                .path shouldBe "/tables/0/cells/1"
            valuesRejected(INVALID_VALUE) { valuesWith(cell(column = "width")) }
                .path shouldBe "/tables/0/cells/0/column"
            valuesRejected(INVALID_VALUE) { valuesWith(cell(row = """["a"]""")) }
                .path shouldBe "/tables/0/cells/0/row"
            valuesRejected(INVALID_VALUE) { valuesWith(cell(row = """["a","b","c"]""")) }
            valuesRejected(INVALID_VALUE) { valuesWith(cell(row = """["a","b "]""")) }
                .path shouldBe "/tables/0/cells/0/row/1"
            only(valuesWith(cell(row = """["5","5"]"""))).row shouldBe listOf("5", "5")
            valuesRejected(DUPLICATE) { valuesDocument("tables" to "[${valuesTable()},${valuesTable()}]") }
                .path shouldBe "/tables/1/id"
            valuesRejected(INVALID_VALUE) { valuesDocument("tables" to "[${valuesTable(cells = "[]")}]") }
        }

        test("numbers are unquoted, finite numbers") {
            valuesRejected(WRONG_TYPE) { valuesWith(cell(value = "null")) }
            valuesRejected(WRONG_TYPE) { valuesWith(cell(value = "\"$VALUE\"")) }
            only(valuesWith(cell(value = "-0"))).value!!.number.toString() shouldBe "0.0"
            valuesRejected(INVALID_VALUE) { valuesWith(cell(value = "73125.00000000001")) }
        }

        test("schema, unknown and missing fields") {
            valuesRejected(UNSUPPORTED_SCHEMA) { valuesDocument("schema" to "\"rule-values/1\"", "x" to "1") }
                .path shouldBe "/schema"
            valuesRejected(UNKNOWN_FIELD) { valuesDocument("sha256" to "\"x\"") }
            valuesRejected(MISSING_FIELD) { valuesDocument("source" to null) }.path shouldBe "/source"
            valuesRejected(WRONG_TYPE) { valuesDocument("skeleton" to "[]") }.path shouldBe "/skeleton"
            valuesRejected(UNKNOWN_FIELD) { valuesWith(cell().dropLast(1) + ",\"note\":1}") }
        }
    })
