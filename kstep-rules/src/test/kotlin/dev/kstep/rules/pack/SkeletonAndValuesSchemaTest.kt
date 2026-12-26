package dev.kstep.rules.pack

import dev.kstep.rules.SchemaCheck
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private fun schemaOf(resource: String): JsonObject =
    Json.parseToJsonElement(String(resourceBytes(resource), Charsets.UTF_8)).jsonObject

private fun JsonObject.node(vararg path: String): JsonObject = path.fold(this) { o, key -> o.getValue(key).jsonObject }

private fun JsonObject.max(vararg path: String) =
    node(*path)
        .getValue("maxItems")
        .jsonPrimitive.content
        .toInt()

private fun JsonObject.length(vararg path: String) =
    node(*path)
        .getValue("maxLength")
        .jsonPrimitive.content
        .toInt()

private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

class SkeletonAndValuesSchemaTest :
    FunSpec({
        val skeleton = schemaOf(RuleSkeletonFormat.SCHEMA_RESOURCE)
        val values = schemaOf(RuleValuesFormat.SCHEMA_RESOURCE)
        val schemas = mapOf("rule-skeleton" to skeleton, "rule-values" to values)

        fun errorsOf(
            schema: JsonObject,
            text: String,
        ) = SchemaCheck(schema).errors(Json.parseToJsonElement(text))

        test("examples behave as their index says") {
            for ((folder, schema) in schemas) {
                for (entry in packageExamples("valid", folder)) {
                    withClue("$folder ${entry.name()}") {
                        errorsOf(schema, String(entry.file(folder), Charsets.UTF_8)).shouldBeEmpty()
                    }
                }
                for (entry in packageExamples("invalid", folder)) {
                    if (entry.getValue("schemaRejects") is JsonNull) continue
                    withClue("$folder ${entry.name()}") {
                        errorsOf(schema, String(entry.file(folder), Charsets.UTF_8)).isNotEmpty() shouldBe
                            entry
                                .getValue("schemaRejects")
                                .jsonPrimitive.content
                                .toBooleanStrict()
                    }
                }
            }
        }

        test("the fixtures satisfy the schemas") {
            errorsOf(skeleton, skeletonDocument()).shouldBeEmpty()
            errorsOf(values, valuesDocument()).shouldBeEmpty()
        }

        test("the skeleton schema has no number type") {
            val text = String(resourceBytes(RuleSkeletonFormat.SCHEMA_RESOURCE), Charsets.UTF_8)
            text shouldNotContain "\"number\""
            text shouldNotContain "\"integer\""
        }

        test("limits, enums and mandatory fields are those of the code") {
            skeleton.strings("required").toSet() shouldBe skeletonHeader().keys - "validUntil" - "rules"
            skeleton.node("properties").keys shouldBe skeletonHeader().keys
            skeleton.node("\$defs", "table").strings("required") shouldBe listOf("id", "keys", "columns", "rows")
            skeleton.node("\$defs", "rule").strings("required") shouldBe listOf("id", "clause", "title", "tables")
            skeleton.max("properties", "tables") shouldBe RulePackageLimits.MAX_TABLES
            skeleton.max("properties", "rules") shouldBe RulePackageLimits.MAX_RULES
            skeleton.max("properties", "jurisdictions") shouldBe RulePackageLimits.MAX_JURISDICTIONS
            skeleton.max("properties", "sectors") shouldBe RulePackageLimits.MAX_SECTORS
            skeleton.max("\$defs", "table", "properties", "rows") shouldBe RulePackageLimits.MAX_ROWS
            skeleton.max("\$defs", "table", "properties", "checks") shouldBe RulePackageLimits.MAX_CHECKS
            skeleton.max("\$defs", "names") shouldBe RulePackageLimits.MAX_COLUMNS
            val check = skeleton.node("\$defs", "check", "properties")
            check.node("kind").strings("enum") shouldBe CheckKind.entries.map { it.id }
            check.node("order").strings("enum") shouldBe CellOrder.entries.map { it.id }
            check.node("grid").strings("enum") shouldBe ValueGrid.entries.map { it.id }
            values.strings("required").toSet() shouldBe valuesHeader().keys
            values.node("properties").keys shouldBe valuesHeader().keys
            values.max("properties", "tables") shouldBe RulePackageLimits.MAX_TABLES
            values.max("\$defs", "table", "properties", "cells") shouldBe RulePackageLimits.MAX_CELLS
            values.node("\$defs", "cell", "properties", "status").strings("enum") shouldBe
                CellStatus.entries.map { it.id }
            values.node("\$defs", "origin", "properties", "method").strings("enum") shouldBe
                EntryMethod.entries.map { it.id }
            values.node("\$defs", "verification", "properties", "method").strings("enum") shouldBe
                VerificationMethod.entries.map { it.id }
            values.length("\$defs", "person") shouldBe RulePackageLimits.MAX_ID_CHARS
            for (schema in listOf(skeleton, values)) {
                schema.max("\$defs", "keys") shouldBe RulePackageLimits.MAX_KEYS
                schema.max("\$defs", "columns") shouldBe RulePackageLimits.MAX_COLUMNS
                schema.node("\$defs", "column", "properties", "unit").strings("enum") shouldBe
                    RuleUnit.entries.map { it.id }
                schema.length("\$defs", "id") shouldBe RulePackageLimits.MAX_ID_CHARS
                schema.length("\$defs", "keyCell") shouldBe RulePackageLimits.MAX_ID_CHARS
                schema.length("\$defs", "title") shouldBe RulePackageLimits.MAX_TITLE_CHARS
            }
        }
    })
