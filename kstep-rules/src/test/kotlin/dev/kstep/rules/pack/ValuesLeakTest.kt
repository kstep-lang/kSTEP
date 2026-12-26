package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldNotBeInstanceOf

class ValuesLeakTest :
    FunSpec({
        test("a value in the wrong place is never repeated") {
            val golden = valuesDocument()
            val leaked = "\"$VALUE\""

            fun replaced(
                old: String,
                new: String,
            ): String {
                check(old in golden) { "not in the document: $old" }
                return golden.replaceFirst(old, new)
            }

            val cases =
                mapOf(
                    "field name" to replaced("\"row\":", "$leaked:1,\"row\":"),
                    "top field name" to replaced("\"schema\":", "$leaked:1,\"schema\":"),
                    "duplicate key" to replaced("\"row\":", "$leaked:1,$leaked:2,\"row\":"),
                    "schema" to replaced("\"rule-values/0\"", leaked),
                    "unit" to replaced("\"unit\":\"mm\"", "\"unit\":$leaked"),
                    "status" to replaced("\"status\":\"verified\"", "\"status\":$leaked"),
                    "entry method" to replaced("\"method\":\"typed\"", "\"method\":$leaked"),
                    "verification method" to replaced("\"method\":\"double-entry\"", "\"method\":$leaked"),
                    "date" to replaced("\"2026-03-02\"", leaked),
                    "acquired" to replaced("\"2026-01-05\"", leaked),
                    "table id" to replaced("\"demo-holes\"", leaked),
                    "column" to replaced("\"column\":\"diameter\"", "\"column\":$leaked"),
                    "key name" to replaced("\"size\"", leaked),
                    "edition" to replaced("\"2026-03\"", "\"$VALUE  x\""),
                    "value as text" to replaced("\"value\":$VALUE", "\"value\":$leaked"),
                    "too precise" to replaced("\"value\":$VALUE", "\"value\":73125.00000000001"),
                    "too large" to replaced("\"value\":$VALUE", "\"value\":73125e200"),
                    "syntax" to replaced("\"value\":$VALUE", "\"value\":$VALUE$VALUE"),
                )
            for ((name, text) in cases) {
                withClue(name) {
                    val error = shouldThrow<RulePackageException> { decodeValues(text) }
                    checkQuiet(error, error.kind, "rule values")
                    error.cause.shouldBeNull()
                }
            }
        }

        test("toString of the model shows neither values nor origin") {
            val values = decodeValues(valuesDocument())
            val skeleton = decodeSkeleton(skeletonDocument())
            val table = values.tables[0]
            val cell = table.cells[0]
            val objects =
                listOf(
                    values,
                    values.source,
                    table,
                    cell,
                    cell.origin!!,
                    cell.verification!!,
                    skeleton,
                    skeleton.tables[0],
                    skeleton.rules[0],
                    skeleton.fill(values),
                )
            for (o in objects) {
                val shown = o.toString()
                withClue(o::class.simpleName) {
                    shown shouldNotContain SECRET
                    shown shouldNotContain "73125.5"
                    shown shouldContain "@"
                }
            }
        }

        // ADR-0210.
        test("a withheld value shows nothing, is not serializable and compares by identity") {
            val cell = decodeValues(valuesDocument()).tables[0].cells[0]
            val value = cell.value!!
            // Control: the number is really there.
            value.number shouldBe VALUE.toDouble()
            val shown =
                listOf(
                    value.toString(),
                    "value $value",
                    listOf(value).toString(),
                    mapOf("d" to value).toString(),
                    (value to value).toString(),
                    IllegalStateException("bad $value").message.orEmpty(),
                )
            for (text in shown) {
                withClue(text) {
                    text shouldContain "(withheld)"
                    text shouldNotContain SECRET
                    text shouldNotContain "73125,5"
                }
            }
            (value as Any).shouldNotBeInstanceOf<java.io.Serializable>()
            val other = decodeValues(valuesDocument()).tables[0].cells[0].value!!
            other.sameNumber(value) shouldBe true
            (other == value) shouldBe false
        }

        test("control: a rule package still quotes an unknown field name") {
            val error = shouldThrow<RulePackageException> { decode(document("t73125" to "1")) }
            error.message!! shouldContain "unknown field 't73125'"
            error.message!!.startsWith("KSTEP-N-006 rule package ") shouldBe true
        }
    })
