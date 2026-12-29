package dev.kstep.geometry

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.time.Duration.Companion.seconds

private fun normalize(text: String): String =
    String(StepQuoteNormalizer.normalize(text.toByteArray(Charsets.ISO_8859_1)), Charsets.ISO_8859_1)

private fun unchanged(text: String) {
    val bytes = text.toByteArray(Charsets.ISO_8859_1)
    StepQuoteNormalizer.normalize(bytes) shouldBeSameInstanceAs bytes
}

class StepQuoteNormalizerTest :
    StringSpec({
        "a doubled apostrophe before a delimiter is rewritten, also across blanks and line breaks" {
            normalize("#1=X('a'')');") shouldBe "#1=X('a\\X\\27)');"
            normalize("#1=X('a'',b','c'');#2=Y(''');") shouldBe "#1=X('a\\X\\27,b','c\\X\\27);#2=Y(''');"
            normalize("('5'' , 6'')')") shouldBe "('5\\X\\27 , 6\\X\\27)')"
            normalize("('a''  \n)')") shouldBe "('a\\X\\27  \n)')"
            normalize("('a''\r\n,')") shouldBe "('a\\X\\27\r\n,')"
            normalize("(''')')") shouldBe "('\\X\\27)')"
            normalize("('a'''')')") shouldBe "('a''\\X\\27)')"
        }

        "everything else is the same array instance" {
            unchanged("")
            unchanged("#1=X('O''Brien','a''','',('',''),'b');")
            unchanged("#1=X('a''\t)');")
            unchanged("#1=X('a''(b;c');")
            unchanged("'a''',")
            unchanged("/* ''), it's */ #1=X('a');")
            unchanged("#1=X('/*','*/'); /* '' , */")
        }

        "escapes and directives keep their meaning" {
            normalize("('\\\\'')')") shouldBe "('\\\\\\X\\27)')"
            normalize("('\\X2\\0041\\X0\\'')')") shouldBe "('\\X2\\0041\\X0\\\\X\\27)')"
            normalize("('\\X4\\0001F600\\X0\\'',x')") shouldBe "('\\X4\\0001F600\\X0\\\\X\\27,x')"
            normalize("('\\PB\\'')')") shouldBe "('\\PB\\\\X\\27)')"
            normalize("('\\S\\'''),x')") shouldBe "('\\S\\'\\X\\27),x')"
            unchanged("('\\S\\'')")
            unchanged("('C:\\dir\\')")
            unchanged("('C:\\dir\\',#2,'x')")
            // a lone reverse solidus before a pair: rewriting would change what the text says
            unchanged("('C:\\'')')")
        }

        "unterminated strings and comments and bytes above 0x7F are passed on" {
            unchanged("#1=X('abc")
            unchanged("#1=X('abc''")
            unchanged("/* abc '')")
            unchanged("('a\\")
            unchanged("('a\\S\\")
            normalize("('\u00E4'')') /* '") shouldBe "('\u00E4\\X\\27)') /* '"
        }

        "normalizing twice changes nothing and the result is at most twice as long" {
            val source = "'" + "'')".repeat(1000) + "'"
            val once = StepQuoteNormalizer.normalize(source.toByteArray(Charsets.US_ASCII))
            once.size shouldBeLessThanOrEqual source.length * 2
            StepQuoteNormalizer.normalize(once) shouldBeSameInstanceAs once
        }

        "several megabytes are handled in one linear pass".config(timeout = 60.seconds) {
            val many = "'" + "'')".repeat(2_000_000) + "'"
            normalize(many).length shouldBe many.length + 6_000_000
            unchanged("'a''" + " ".repeat(5_000_000) + "x'")
            unchanged("'" + "'' ".repeat(2_000_000) + "'")
        }

        "the rule for a decoded text" {
            for (text in listOf("a')", "a',b", "a'  )", "a'\r\n,", "')", "a'')")) {
                StepQuoteNormalizer.isAffected(text) shouldBe true
            }
            for (text in listOf("", "O'Brien", "a'", "a'\t)", "a)'x", "a';)", " )", "a'(")) {
                StepQuoteNormalizer.isAffected(text) shouldBe false
            }
        }
    })
