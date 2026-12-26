package dev.kstep.rules.report

import dev.kstep.rules.SchemaCheck
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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
