package dev.kstep.rules.pack

import dev.kstep.rules.SchemaCheck
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RulePackageSchemaTest :
    FunSpec({
        val schema =
            Json
                .parseToJsonElement(String(resourceBytes(RulePackageFormat.SCHEMA_RESOURCE), Charsets.UTF_8))
                .jsonObject
        val check = SchemaCheck(schema)

        fun errorsOf(text: String) = check.errors(Json.parseToJsonElement(text))

        fun JsonObject.node(vararg path: String): JsonObject = path.fold(this) { o, key -> o.getValue(key).jsonObject }

        fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.content.toInt()

        fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

        test("valid examples satisfy the schema") {
            for (entry in packageExamples("valid")) {
                withClue(entry.name()) { errorsOf(String(entry.file(), Charsets.UTF_8)).shouldBeEmpty() }
            }
        }

        test("invalid examples behave as their 'schemaRejects' says") {
            var checked = 0
            for (entry in packageExamples("invalid")) {
                // null: not a document a validator can judge (duplicate key).
                if (entry.getValue("schemaRejects") is JsonNull) continue
                withClue(entry.name()) {
                    errorsOf(String(entry.file(), Charsets.UTF_8)).isNotEmpty() shouldBe
                        entry
                            .getValue("schemaRejects")
                            .jsonPrimitive.content
                            .toBooleanStrict()
                }
                checked++
            }
            (checked >= 15) shouldBe true
        }

        test("whatever the code accepts at its limits, the schema accepts") {
            val rows = """[{"size":"${"~".repeat(64)}","fit":"a b","diameter":-1e100}]"""
            val text =
                document(
                    "id" to "\"${"a".repeat(64)}\"",
                    "edition" to "\"${"a ".repeat(31)}ab\"",
                    "title" to "\"${"\ud83d\ude00".repeat(128)}\"",
                    "coverage" to "\"a\\n\\t${"b".repeat(4_093)}\"",
                    "jurisdictions" to """["*"]""",
                    "sectors" to "[\"${"s".repeat(64)}\"]",
                    "tables" to "[${table(rows = rows)}]",
                )
            decode(text)
            errorsOf(text).shouldBeEmpty()
        }

        test("limits, units and mandatory fields are those of the code") {
            val properties = schema.node("properties")
            val table = schema.node("\$defs", "table")
            val tableProperties = table.node("properties")
            schema.strings("required").toSet() shouldBe header().keys - "validUntil"
            properties.keys shouldBe header().keys
            table.strings("required") shouldBe listOf("id", "keys", "columns", "rows")
            tableProperties.keys shouldBe setOf("id", "title", "keys", "columns", "rows")
            schema.node("\$defs", "column").strings("required") shouldBe listOf("id", "unit")
            schema.node("\$defs", "column", "properties", "unit").strings("enum") shouldBe
                RuleUnit.entries.map { it.id }
            properties.node("tables").number("maxItems") shouldBe RulePackageLimits.MAX_TABLES
            tableProperties.node("keys").number("maxItems") shouldBe RulePackageLimits.MAX_KEYS
            tableProperties.node("columns").number("maxItems") shouldBe RulePackageLimits.MAX_COLUMNS
            tableProperties.node("rows").number("maxItems") shouldBe RulePackageLimits.MAX_ROWS
            properties.node("jurisdictions").number("maxItems") shouldBe RulePackageLimits.MAX_JURISDICTIONS
            properties.node("sectors").number("maxItems") shouldBe RulePackageLimits.MAX_SECTORS
            schema.node("\$defs", "id").number("maxLength") shouldBe RulePackageLimits.MAX_ID_CHARS
            properties.node("edition").number("maxLength") shouldBe RulePackageLimits.MAX_ID_CHARS
            schema.node("\$defs", "title").number("maxLength") shouldBe RulePackageLimits.MAX_TITLE_CHARS
            properties.node("coverage").number("maxLength") shouldBe RulePackageLimits.MAX_TEXT_CHARS
        }
    })
