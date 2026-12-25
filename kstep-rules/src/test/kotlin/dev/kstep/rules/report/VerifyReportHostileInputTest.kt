package dev.kstep.rules.report

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayInputStream
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

class VerifyReportHostileInputTest :
    FunSpec({
        val minimal = VerifyReportFormat.encode(report(listOf(result(RuleStatus.VIOLATED, reason = "SECRETREASON"))))

        fun rejected(
            kind: VerifyReportErrorKind,
            text: () -> String,
        ): VerifyReportFormatException {
            val error = shouldThrow<VerifyReportFormatException> { VerifyReportFormat.decode(text()) }
            error.kind shouldBe kind
            error.cause.shouldBeNull()
            error.message!!.length shouldBeLessThan 400
            error.message!!.all { it.code in 0x20..0x7E } shouldBe true
            error.message!! shouldNotContain "SECRETREASON"
            return error
        }

        fun withField(value: String): String = minimal.replaceFirst("{", "{\"extra\": $value,")

        fun padded(length: Int): String = minimal + " ".repeat(length - minimal.length)

        test("size limit, exactly and one over").config(timeout = 30.seconds) {
            VerifyReportFormat.decode(padded(ReportLimits.MAX_DOCUMENT_BYTES))
            rejected(VerifyReportErrorKind.TOO_LARGE) { padded(ReportLimits.MAX_DOCUMENT_BYTES + 1) }
            val bytes = padded(ReportLimits.MAX_DOCUMENT_BYTES).toByteArray()
            VerifyReportFormat.read(ByteArrayInputStream(bytes))
            val error =
                shouldThrow<VerifyReportFormatException> {
                    VerifyReportFormat.read(ByteArrayInputStream(bytes + ' '.code.toByte()))
                }
            error.kind shouldBe VerifyReportErrorKind.TOO_LARGE
            // Fewer characters than the limit, more bytes.
            rejected(VerifyReportErrorKind.TOO_LARGE) { withField("\"" + "\u00e4".repeat(4_200_000) + "\"") }
        }

        test("read does not close and refuses invalid UTF-8") {
            var closed = false
            val input =
                object : ByteArrayInputStream(minimal.toByteArray()) {
                    override fun close() {
                        closed = true
                    }
                }
            VerifyReportFormat.read(input)
            closed shouldBe false
            val error =
                shouldThrow<VerifyReportFormatException> {
                    val bytes = minimal.toByteArray()
                    bytes[bytes.indexOf('S'.code.toByte())] = 0xC3.toByte()
                    VerifyReportFormat.read(ByteArrayInputStream(bytes))
                }
            error.kind shouldBe VerifyReportErrorKind.MALFORMED_JSON
        }

        test("nesting depth").config(timeout = 30.seconds) {
            rejected(VerifyReportErrorKind.TOO_DEEP) { "[".repeat(1_000_000) }
            // The document object is level 1.
            VerifyReportFormat.decode(withField("[".repeat(31) + "]".repeat(31)))
            rejected(VerifyReportErrorKind.TOO_DEEP) { withField("[".repeat(32) + "]".repeat(32)) }
        }

        test("number of values and of results").config(timeout = 30.seconds) {
            rejected(VerifyReportErrorKind.LIMIT_EXCEEDED) { withField("[" + "1,".repeat(500_000) + "1]") }
            val entry = "{}"
            val tooMany = "[" + List(10_001) { entry }.joinToString(",") + "]"
            val error =
                rejected(VerifyReportErrorKind.LIMIT_EXCEEDED) {
                    minimal.replaceFirst("\"outOfScope\": []", "\"outOfScope\": $tooMany")
                }
            error.path shouldBe "/outOfScope"
            val one = result(RuleStatus.SATISFIED)
            VerifyReportFormat.decode(VerifyReportFormat.encode(report(List(10_000) { one }))).results.size shouldBe
                10_000
        }

        test("duplicate and escaped keys on every level") {
            rejected(VerifyReportErrorKind.MALFORMED_JSON) {
                minimal.replaceFirst("\"schema\"", "\"asOf\": \"2027-01-01\", \"schema\"")
            }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) {
                minimal.replaceFirst("\"kind\"", "\"id\": \"x\", \"kind\"")
            }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { withField("{\"a\": 1, \"a\": 2}") }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { withField("{\"\\u0061\": 1}") }
        }

        test("literals the parser would tolerate are refused, in known and unknown fields") {
            for (literal in listOf("NaN", "Infinity", "-Infinity")) {
                rejected(VerifyReportErrorKind.NON_FINITE_NUMBER) { withField(literal) }
                rejected(VerifyReportErrorKind.NON_FINITE_NUMBER) {
                    minimal.replaceFirst("\"SECRETREASON\"", literal)
                }
            }
            for (literal in listOf("abc", "01", "1.", ".5", "+1", "0x10", "TRUE", "/* c */ 1", "// c\n1")) {
                rejected(VerifyReportErrorKind.MALFORMED_JSON) { withField(literal) }
            }
            rejected(VerifyReportErrorKind.LIMIT_EXCEEDED) { withField("1".repeat(65)) }
        }

        test("numbers that overflow and numbers as text") {
            val measured = result(RuleStatus.SATISFIED).copy(measurement = Measurement.Values(1.5))
            val text = VerifyReportFormat.encode(report(listOf(measured)))
            val overflow =
                rejected(VerifyReportErrorKind.NON_FINITE_NUMBER) { text.replace("1.5", "1e999") }
            overflow.path shouldBe "/results/0/measurement/value"
            rejected(VerifyReportErrorKind.WRONG_TYPE) { text.replace("1.5", "\"1.5\"") }
        }

        test("syntax errors") {
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { "\ufeff$minimal" }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { "/* c */$minimal" }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { "$minimal{}" }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { "$minimal 1" }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { minimal.dropLast(3) }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { "" }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { "\"SECRETREASON" }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { withField("[1,]") }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { withField("\"a\u0001b\"") }
            rejected(VerifyReportErrorKind.MALFORMED_JSON) { withField("\"\\x\"") }
            rejected(VerifyReportErrorKind.LIMIT_EXCEEDED) { withField("\"" + "a".repeat(24_577) + "\"") }
            rejected(VerifyReportErrorKind.WRONG_TYPE) { "[]" }
        }

        test("unicode tricks in known fields are refused") {
            for (escape in listOf("\\ud800", "\\udc00", "\\u202e", "\\u2028", "\\u0000", "\\u200b")) {
                val error =
                    rejected(VerifyReportErrorKind.INVALID_VALUE) {
                        minimal.replace("SECRETREASON", "SECRETREASON$escape")
                    }
                error.path shouldBe "/results/0/reason"
            }
        }

        test("error paths point at the field, and only unknown words are quoted, masked and short") {
            val unknown =
                rejected(VerifyReportErrorKind.UNKNOWN_VALUE) {
                    minimal.replaceFirst("\"status\": \"violated\"", "\"status\": \"\\u202e${"x".repeat(2000)}\"")
                }
            unknown.path shouldBe "/results/0/status"
            val waived = result(RuleStatus.VIOLATED, waiver = Waiver("w", "me", AS_OF, AS_OF))
            val text = VerifyReportFormat.encode(report(listOf(waived)))
            val error =
                rejected(VerifyReportErrorKind.INVALID_VALUE) {
                    text.replace("\"until\": \"2027-01-15\"", "\"until\": \"2027-01-14\"")
                }
            error.path shouldBe "/results/0/waiver/until"
        }

        test("an optional field must not be null") {
            val error =
                rejected(VerifyReportErrorKind.WRONG_TYPE) {
                    minimal.replaceFirst("\"kind\"", "\"name\": null, \"kind\"")
                }
            error.path shouldBe "/results/0/subject/name"
        }

        test("damaged documents only ever raise the format exception").config(timeout = 60.seconds) {
            val golden = resourceText("/verify-report/valid/full-passed-with-waivers.json")
            val pieces = listOf("", "{", "}", "[", "]", ",", ":", "\"", "\\", "0", "-", "e", "null", "true", " ")
            val random = Random(20261225)
            repeat(20_000) {
                val at = random.nextInt(golden.length)
                val drop = random.nextInt(0, minOf(8, golden.length - at) + 1)
                val damaged = golden.replaceRange(at, at + drop, pieces.random(random))
                try {
                    VerifyReportFormat.decode(damaged)
                } catch (_: VerifyReportFormatException) {
                    // expected
                }
            }
        }

        test("every header field is mandatory") {
            val keys =
                listOf("schema", "tool", "asOf", "inputs", "packages", "results", "outOfScope", "verdict", "notice")
            for (key in keys) {
                val error =
                    rejected(VerifyReportErrorKind.MISSING_FIELD) {
                        minimal.replaceFirst("\"$key\":", "\"gone_$key\":")
                    }
                error.path shouldBe "/$key"
            }
        }
    })
