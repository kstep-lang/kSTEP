package dev.kstep.rules.report

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain

class RequirementTextTest :
    FunSpec({
        test("the hash is SHA-256 of the UTF-8 text") {
            RequirementText.hash("abc") shouldBe "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        }

        test("LF, CRLF and CR give the same hash") {
            val lf = RequirementText.hash("a\nb")
            RequirementText.hash("a\r\nb") shouldBe lf
            RequirementText.hash("a\rb") shouldBe lf
            RequirementText.normalize("a\r\n\rb") shouldBe "a\n\nb"
        }

        test("no trim and no Unicode normalization") {
            val base = RequirementText.hash("a")
            RequirementText.hash(" a") shouldNotBe base
            RequirementText.hash("a\n") shouldNotBe base
            RequirementText.hash("\u00e9") shouldNotBe RequirementText.hash("e\u0301")
        }

        test("unpaired surrogates are refused") {
            shouldThrow<IllegalArgumentException> { RequirementText.hash("a\ud800") }
        }

        test("of normalizes and hashes") {
            val ref = RequirementRef.of("R-1", "a\r\nb", "spec.adoc")
            ref.textHash shouldBe RequirementText.hash("a\nb")
            ref.source shouldBe "spec.adoc"
        }

        test("of refuses bad text and source without quoting the value") {
            val rejected =
                listOf(
                    "SECRET\ud800" to null,
                    "SECRET\u202e" to null,
                    "   " to null,
                    "SECRET" + "x".repeat(ReportLimits.MAX_TEXT_CHARS) to null,
                    "ok" to "/home/SECRET/spec.adoc",
                    "ok" to "C:\\SECRET\\spec.adoc",
                )
            for ((text, source) in rejected) {
                val error = shouldThrow<IllegalArgumentException> { RequirementRef.of("R-1", text, source) }
                error.message.orEmpty() shouldNotContain "SECRET"
            }
        }
    })
