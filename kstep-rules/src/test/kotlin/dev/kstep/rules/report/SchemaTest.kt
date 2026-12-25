package dev.kstep.rules.report

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal

/**
 * A small evaluator for exactly the keywords the schema uses (no schema library is a dependency). An unknown
 * keyword is a failure, so the schema cannot grow past what is tested.
 */
private class SchemaCheck(
    private val root: JsonObject,
) {
    private val annotations = setOf("\$schema", "title", "description", "\$defs")

    fun errors(
        value: JsonElement,
        schema: JsonObject = root,
        at: String = "",
    ): List<String> {
        val out = ArrayList<String>()
        for ((keyword, rule) in schema) {
            when (keyword) {
                in annotations, "then", "else" -> Unit
                "\$ref" -> {
                    val name = rule.jsonPrimitive.content.removePrefix("#/\$defs/")
                    out +=
                        errors(
                            value,
                            root
                                .getValue("\$defs")
                                .jsonObject
                                .getValue(name)
                                .jsonObject,
                            at,
                        )
                }
                "type" -> if (!hasType(value, rule.jsonPrimitive.content)) out += "$at type"
                "properties" ->
                    if (value is JsonObject) {
                        for ((key, sub) in rule.jsonObject) {
                            value[key]?.let { out += errors(it, sub.jsonObject, "$at/$key") }
                        }
                    }
                "required" ->
                    if (value is JsonObject) {
                        rule.jsonArray.map { it.jsonPrimitive.content }.filter { it !in value }.forEach {
                            out += "$at required $it"
                        }
                    }
                "items" ->
                    if (value is JsonArray) {
                        value.forEachIndexed { i, e -> out += errors(e, rule.jsonObject, "$at/$i") }
                    }
                "contains" ->
                    if (value is JsonArray && value.none { errors(it, rule.jsonObject, at).isEmpty() }) {
                        out += "$at contains"
                    }
                "enum" -> if (value !in rule.jsonArray) out += "$at enum"
                "const" -> if (value != rule) out += "$at const"
                "pattern" ->
                    if (isString(value) && !Regex(rule.jsonPrimitive.content).containsMatchIn(string(value))) {
                        out += "$at pattern"
                    }
                "minLength" -> if (isString(value) && length(value) < number(rule)) out += "$at minLength"
                "maxLength" -> if (isString(value) && length(value) > number(rule)) out += "$at maxLength"
                "minimum" ->
                    if (hasType(value, "number") &&
                        BigDecimal((value as JsonPrimitive).content) < BigDecimal(number(rule))
                    ) {
                        out += "$at minimum"
                    }
                "maxItems" -> if (value is JsonArray && value.size > number(rule)) out += "$at maxItems"
                "allOf" -> rule.jsonArray.forEach { out += errors(value, it.jsonObject, at) }
                "anyOf" -> if (rule.jsonArray.none { errors(value, it.jsonObject, at).isEmpty() }) out += "$at anyOf"
                "not" -> if (errors(value, rule.jsonObject, at).isEmpty()) out += "$at not"
                "if" -> {
                    val branch = if (errors(value, rule.jsonObject, at).isEmpty()) "then" else "else"
                    schema[branch]?.let { out += errors(value, it.jsonObject, at) }
                }
                else -> error("unknown schema keyword $keyword")
            }
        }
        return out
    }

    private fun isString(value: JsonElement) = value is JsonPrimitive && value !is JsonNull && value.isString

    private fun string(value: JsonElement) = (value as JsonPrimitive).content

    private fun length(value: JsonElement) = string(value).let { it.codePointCount(0, it.length) }

    private fun number(rule: JsonElement) = rule.jsonPrimitive.content.toInt()

    private fun hasType(
        value: JsonElement,
        type: String,
    ): Boolean {
        val literal =
            if (value is JsonPrimitive && value !is JsonNull && !value.isString) value.content else null
        return when (type) {
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "string" -> isString(value)
            "boolean" -> literal == "true" || literal == "false"
            "number" -> literal?.toBigDecimalOrNull() != null
            "integer" -> literal?.toBigDecimalOrNull()?.let { it.stripTrailingZeros().scale() <= 0 } == true
            else -> error("unknown type $type")
        }
    }
}

class SchemaTest :
    FunSpec({
        val schema = Json.parseToJsonElement(resourceText(VerifyReportFormat.SCHEMA_RESOURCE)).jsonObject
        val check = SchemaCheck(schema)

        fun errorsOf(text: String) = check.errors(Json.parseToJsonElement(text))

        test("valid examples and written reports satisfy the schema") {
            for (entry in exampleEntries("valid")) {
                withClue(entry.text("file")) {
                    val text = resourceText("/verify-report/" + entry.text("file"))
                    // 'unknown-fields' carries a null in an unknown field, which the schema allows.
                    errorsOf(text).shouldBeEmpty()
                    errorsOf(VerifyReportFormat.encode(VerifyReportFormat.decode(text))).shouldBeEmpty()
                }
            }
        }

        test("invalid examples behave as their 'schemaRejects' says") {
            var checked = 0
            for (entry in exampleEntries("invalid")) {
                // null: not a JSON document (NaN, duplicate key), so a schema cannot judge it.
                if (entry.getValue("schemaRejects") is JsonNull) continue
                withClue(entry.text("file")) {
                    val errors = errorsOf(resourceText("/verify-report/" + entry.text("file")))
                    errors.isNotEmpty() shouldBe entry.text("schemaRejects").toBooleanStrict()
                }
                checked++
            }
            (checked > 10) shouldBe true
        }

        test("whatever the code accepts at its limits, the schema accepts") {
            val edge =
                RuleResult(
                    rule = "\ud83d\ude00".repeat(128),
                    domain = "a".repeat(128),
                    subject =
                        Subject(
                            kind = "k".repeat(128),
                            id = "\u00a0x",
                            path = "A::B",
                            file = "..a/b c",
                            line = Int.MAX_VALUE,
                        ),
                    status = RuleStatus.SATISFIED,
                    reason = "a\n\tb",
                    measurement = Measurement.Values(-1.0e-300, 1.0e300, -0.0, "u".repeat(32)),
                )
            errorsOf(VerifyReportFormat.encode(report(listOf(edge)))).shouldBeEmpty()
        }

        test("the schema refuses local paths") {
            val report = report(listOf(result(RuleStatus.SATISFIED).copy(subject = Subject("p", "i", path = "A::B"))))
            val text = VerifyReportFormat.encode(report)
            for (bad in listOf("/Users/x", "C:/x", "file:x", "a/../b")) {
                errorsOf(text.replace("A::B", bad)).shouldNotBeEmpty()
            }
        }

        test("enums and length limits are those of the code") {
            val defs = schema.getValue("\$defs").jsonObject

            fun JsonObject.property(name: String) = getValue("properties").jsonObject.getValue(name).jsonObject

            fun JsonObject.enum() = getValue("enum").jsonArray.map { it.jsonPrimitive.content }

            fun JsonObject.max(key: String = "maxLength") = getValue(key).jsonPrimitive.content.toInt()

            val result = defs.getValue("result").jsonObject
            val subject = defs.getValue("subject").jsonObject
            result.property("status").enum() shouldBe RuleStatus.entries.map { it.id }
            schema.property("verdict").enum() shouldBe Verdict.entries.map { it.id }
            result.property("rule").max() shouldBe ReportLimits.MAX_ID_CHARS
            result.property("domain").max() shouldBe ReportLimits.MAX_KIND_CHARS
            result.property("reason").max() shouldBe ReportLimits.MAX_TEXT_CHARS
            subject.property("kind").max() shouldBe ReportLimits.MAX_KIND_CHARS
            subject.property("path").max() shouldBe ReportLimits.MAX_PATH_CHARS
            subject.property("file").max() shouldBe ReportLimits.MAX_PATH_CHARS
            defs
                .getValue("measurement")
                .jsonObject
                .property("unit")
                .max() shouldBe ReportLimits.MAX_UNIT_CHARS
            schema.property("results").max("maxItems") shouldBe ReportLimits.MAX_RESULTS
            schema.property("outOfScope").max("maxItems") shouldBe ReportLimits.MAX_OUT_OF_SCOPE
            schema.property("inputs").max("maxItems") shouldBe ReportLimits.MAX_INPUTS
            schema.property("packages").max("maxItems") shouldBe ReportLimits.MAX_PACKAGES
        }

        test("the evaluator fails on a keyword it does not know") {
            val unknown = Json.parseToJsonElement("{\"maximum\": 1}").jsonObject
            shouldThrow<IllegalStateException> { SchemaCheck(unknown).errors(JsonPrimitive(2)) }
        }
    })
