package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.MISSING_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.UNKNOWN_FIELD
import dev.kstep.rules.pack.RulePackageErrorKind.UNSUPPORTED_SCHEMA
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.time.LocalDate

/** Every document that has exactly one string replaced by a number. */
private fun withOneNumber(element: JsonElement): List<JsonElement> =
    when (element) {
        is JsonObject ->
            element.keys.flatMap { key ->
                withOneNumber(element.getValue(key)).map { JsonObject(element + (key to it)) }
            }
        is JsonArray ->
            element.indices.flatMap { i ->
                withOneNumber(element[i]).map { changed ->
                    JsonArray(element.toMutableList().also { it[i] = changed })
                }
            }
        else -> listOf(JsonPrimitive(73125.5))
    }

class RuleSkeletonFormatTest :
    FunSpec({
        test("a full skeleton") {
            val skeleton = decodeSkeleton(skeletonDocument())
            skeleton.id shouldBe "demo-works"
            skeleton.edition shouldBe "2026-03"
            skeleton.validFrom shouldBe LocalDate.of(2026, 3, 1)
            skeleton.validUntil shouldBe LocalDate.of(2027, 2, 28)
            skeleton.jurisdictions shouldBe listOf("DE")
            skeleton.sectors shouldBe listOf("machinery")
            val table = skeleton.table("demo-holes")!!
            table.keys shouldBe listOf("size", "fit")
            table.columns.map { it.id to it.unit } shouldBe listOf("diameter" to RuleUnit.MM)
            table.rows shouldBe listOf(listOf(SECRET, "loose"), listOf("A2", "loose"))
            table.hasRow(listOf("A2", "loose")) shouldBe true
            table.hasRow(listOf("a2", "loose")) shouldBe false
            table.hasRow(listOf("A2\nloose")) shouldBe false
            skeleton.rules.single().tables shouldBe listOf("demo-holes")
            skeleton.table("nothing").shouldBeNull()
        }

        test("a minimal skeleton, and read() takes a stream") {
            val table =
                """{"id":"t","keys":["k"],"columns":[{"id":"c","unit":"1"}],"rows":[["a"]]}"""
            val text = skeletonDocument("validUntil" to null, "rules" to null, "tables" to "[$table]")
            val skeleton = RuleSkeletonFormat.read(ByteArrayInputStream(text.toByteArray()))
            skeleton.validUntil.shouldBeNull()
            skeleton.rules shouldBe emptyList()
            skeleton.tables
                .single()
                .title
                .shouldBeNull()
            skeleton.tables
                .single()
                .clause
                .shouldBeNull()
        }

        test("equal key cells within one row are allowed") {
            val table = skeletonTable(rows = """[["5","5"]]""")
            decodeSkeleton(skeletonDocument("tables" to "[$table]")).tables[0].rows shouldBe listOf(listOf("5", "5"))
        }

        test("each kind of error with its pointer") {
            fun rejectedTable(
                kind: RulePackageErrorKind,
                path: String,
                table: () -> String,
            ) = withClue(path) {
                skeletonRejected(kind) { skeletonDocument("tables" to "[${table()}]") }.path shouldBe path
            }

            skeletonRejected(UNSUPPORTED_SCHEMA) { skeletonDocument("schema" to "\"rule-package/0\"") }
                .path shouldBe "/schema"
            skeletonRejected(MISSING_FIELD) { skeletonDocument("coverage" to null) }.path shouldBe "/coverage"
            skeletonRejected(UNKNOWN_FIELD) { skeletonDocument("SECRETCELL" to "1") }.path shouldBe ""
            skeletonRejected(WRONG_TYPE) { skeletonDocument("tables" to "{}") }.path shouldBe "/tables"
            skeletonRejected(INVALID_VALUE) { skeletonDocument("validUntil" to "\"2026-02-28\"") }
                .path shouldBe "/validUntil"
            skeletonRejected(INVALID_VALUE) { skeletonDocument("rules" to "[]") }.path shouldBe "/rules"
            skeletonRejected(DUPLICATE) {
                skeletonDocument("tables" to "[${skeletonTable()},${skeletonTable()}]")
            }.path shouldBe "/tables/1/id"
            skeletonRejected(DUPLICATE) {
                skeletonDocument("rules" to "[${skeletonRule()},${skeletonRule()}]")
            }.path shouldBe "/rules/1/id"
            skeletonRejected(INVALID_VALUE) {
                skeletonDocument("rules" to "[${skeletonRule(tables = """["other-table"]""")}]")
            }.path shouldBe "/rules/0/tables/0"
            skeletonRejected(MISSING_FIELD) {
                skeletonDocument("rules" to """[{"id":"a","title":"t","tables":["demo-holes"]}]""")
            }.path shouldBe "/rules/0/clause"
            rejectedTable(INVALID_VALUE, "/tables/0/rows/1") { skeletonTable(rows = """[["a","b"],["a"]]""") }
            rejectedTable(WRONG_TYPE, "/tables/0/rows/0") { skeletonTable(rows = """["a"]""") }
            rejectedTable(DUPLICATE, "/tables/0/rows/1") { skeletonTable(rows = """[["a","b"],["a","b"]]""") }
            rejectedTable(INVALID_VALUE, "/tables/0/rows/0/1") { skeletonTable(rows = """[["a"," SECRETCELL"]]""") }
            rejectedTable(DUPLICATE, "/tables/0/columns/0/id") {
                skeletonTable(columns = """[{"id":"size","unit":"mm"}]""")
            }
            rejectedTable(INVALID_VALUE, "/tables/0/columns/0/unit") {
                skeletonTable(columns = """[{"id":"c","unit":"SECRETCELL"}]""")
            }
        }

        test("a number is refused at every place") {
            val golden = Json.parseToJsonElement(skeletonDocument())
            val changed = withOneNumber(golden)
            changed.size shouldBe 24
            for (document in changed) {
                withClue(document.toString()) {
                    val error = shouldThrow<RulePackageException> { decodeSkeleton(document.toString()) }
                    checkQuiet(error, WRONG_TYPE, "rule skeleton")
                }
            }
        }

        test("values, hashes and salts are unknown fields on every level") {
            for (name in listOf("value", "sha256", "salt")) {
                val extra = "\"$name\":$VALUE"
                val documents =
                    listOf(
                        skeletonDocument(name to VALUE),
                        skeletonDocument("tables" to "[${skeletonTable().dropLast(1)},$extra}]"),
                        skeletonDocument(
                            "tables" to
                                "[${skeletonTable(columns = """[{"id":"c","unit":"mm",$extra}]""")}]",
                        ),
                        skeletonDocument("rules" to "[${skeletonRule().dropLast(1)},$extra}]"),
                    )
                for (text in documents) withClue(name) { skeletonRejected(UNKNOWN_FIELD) { text } }
            }
        }
    })
