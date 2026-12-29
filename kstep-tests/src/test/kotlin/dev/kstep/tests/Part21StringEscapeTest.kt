package dev.kstep.tests

import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EncodingException
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21SyntaxException
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.charset.Charset
import kotlin.time.Duration.Companion.seconds

private fun wrap(data: String): String =
    "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
        "FILE_NAME('n','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\nENDSEC;\nDATA;\n" +
        data + "ENDSEC;\nEND-ISO-10303-21;\n"

/** Reads `#1=FOO('<literal>');` raw and returns the decoded string argument. */
private fun decode(literal: String): String {
    val instance = Part21Reader.readRawDocument(wrap("#1=FOO('$literal');\n")).instances.single()
    return ((instance as Part21SimpleInstance).args[0] as Part21Value.Str).text
}

private fun header() = Part21Header("n", "t", listOf("S"))

private fun write(value: String): String =
    Part21Document(header(), listOf(Part21SimpleInstance(1, "FOO", listOf(Part21Value.Str(value))))).render()

private fun roundTrip(value: String): String {
    val text = write(value)
    val instance = Part21Reader.readRawDocument(text).instances.single()
    return ((instance as Part21SimpleInstance).args[0] as Part21Value.Str).text
}

class Part21StringEscapeTest :
    StringSpec({
        "\\X\\ decodes an ISO 8859-1 code point" { decode("Geh\\X\\E4use") shouldBe "Geh\u00E4use" }
        "\\X2\\ decodes UTF-16 units" { decode("\\X2\\00B0\\X0\\") shouldBe "\u00B0" }
        "\\X2\\ accepts a surrogate pair" {
            val s = decode("\\X2\\D83DDE00\\X0\\")
            s.codePointCount(0, s.length) shouldBe 1
            s shouldBe "\uD83D\uDE00"
        }
        "\\X4\\ decodes UCS-4" { decode("\\X4\\0001F600\\X0\\") shouldBe "\uD83D\uDE00" }
        "\\S\\ uses ISO 8859-1 by default" { decode("\\S\\D") shouldBe "\u00C4" }
        "\\PB\\ selects ISO 8859-2 for a following \\S\\" {
            if (Charset.isSupported("ISO-8859-2")) {
                decode("\\PB\\\\S\\!") shouldBe String(byteArrayOf(0xA1.toByte()), Charset.forName("ISO-8859-2"))
            }
        }
        "the code page selection does not leak into the next string" {
            val doc = "#1=FOO('\\PB\\\\S\\!','\\S\\!');\n"
            val args = (Part21Reader.readRawDocument(wrap(doc)).instances.single() as Part21SimpleInstance).args
            (args[1] as Part21Value.Str).text shouldBe "\u00A1"
        }
        "a doubled backslash and a doubled apostrophe" {
            decode("a\\\\b") shouldBe "a\\b"
            decode("O''Brien") shouldBe "O'Brien"
        }
        "lower-case hex digits are tolerated when reading" { decode("\\X\\e4") shouldBe "\u00E4" }
        "mixed ASCII, escapes and apostrophe" { decode("a\\X2\\0410\\X0\\b''c") shouldBe "a\u0410b'c" }
        "header strings are decoded" {
            val source =
                "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
                    "FILE_NAME('Geh\\X\\E4use.step','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\n" +
                    "ENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;\n"
            Part21Reader.readRawDocument(source).header.fileName shouldBe "Geh\u00E4use.step"
        }

        "malformed escape syntax is a Part21SyntaxException with a position and no payload echo" {
            val bad =
                listOf(
                    "\\X\\G1",
                    "\\X\\4",
                    "\\X2\\00B\\X0\\",
                    "\\X2\\\\X0\\",
                    "\\X2\\0041",
                    "\\X2\\0041'",
                    "\\X4\\0041\\X0\\",
                    "\\X4\\",
                    "\\Q\\",
                    "\\N\\",
                    "\\T\\",
                    "\\PZ\\",
                    "\\S\\\u00E4",
                    "\\",
                    "\\X0\\",
                    "\\X2\\0041\\X0",
                )
            for (literal in bad) {
                val e = shouldThrow<Part21SyntaxException> { decode(literal) }
                e.message!! shouldContain "line 8:"
            }
        }

        "unacceptable code points are a Part21EncodingException" {
            for (literal in listOf(
                "\\X2\\D800\\X0\\",
                "\\X2\\DC00\\X0\\",
                "\\X2\\D800D800\\X0\\",
                "\\X4\\00110000\\X0\\",
                "\\X4\\0000D800\\X0\\",
                "\\X\\00",
                "\\X\\1B",
                "\\X\\7F",
                "\\X\\85",
                "\\X2\\0000\\X0\\",
            )) {
                val e = shouldThrow<Part21EncodingException> { decode(literal) }
                e.message!! shouldContain "line 8:"
            }
        }

        "an unavailable code page is a clear error, not a silent fallback" {
            val unsupported = (2..9).firstOrNull { !Charset.isSupported("ISO-8859-$it") }
            if (unsupported != null) {
                val page = 'A' + (unsupported - 1)
                shouldThrow<Part21EncodingException> { decode("\\P$page\\\\S\\!") }
            }
        }

        "a raw non-ASCII or control character is still rejected" {
            shouldThrow<Part21EncodingException> { Part21Reader.readRawDocument(wrap("#1=FOO('\u00E4');\n")) }
            shouldThrow<Part21EncodingException> { Part21Reader.readRawDocument(wrap("#1=FOO('a\tb');\n")) }
        }

        "error messages do not echo a long payload" {
            val e = shouldThrow<Part21SyntaxException> { decode("x".repeat(100_000) + "\\Q\\") }
            e.message!!.length shouldBeLessThan 300
        }

        // The old "reverse solidus is rejected" safety invariant lives on as writer/reader symmetry.
        "the writer is canonical and read(write(x)) == x" {
            write("a\\b") shouldContain "'a\\\\b'"
            write("Geh\u00E4use") shouldContain "'Geh\\X\\E4use'"
            write("\u03A9") shouldContain "'\\X2\\03A9\\X0\\'"
            write("\uD83D\uDE00") shouldContain "'\\X4\\0001F600\\X0\\'"
            write("a\tb") shouldContain "'a\\X\\09b'"
            val samples =
                listOf(
                    "",
                    "plain",
                    "O'Brien",
                    "back\\slash",
                    "\\X2\\0041\\X0\\",
                    "Geh\u00E4use \u00A0 \u00FF",
                    "\u0410\u0420 text \u03A9",
                    "\uD83D\uDE00\uD83D\uDE01x\uD83D\uDE00",
                    "tab\tlf\n",
                    "\u20AC\u20AC'\u20AC",
                    "\uFFFF\uFFFE",
                )
            for (v in samples) roundTrip(v) shouldBe v
        }

        "the writer rejects exactly what the reader rejects" {
            for (bad in listOf(
                "a\uD800b",
                "\uDC00",
                "a\u0000b",
                "\u001B",
                "\u007F",
                "\u0085",
                "\u009F",
                "a\rb",
                "\u202E",
                "\u2066",
                "\u200F",
                "\u061C",
            )) {
                val e = shouldThrow<Part21EncodingException> { write(bad) }
                e.message!! shouldNotContain bad
            }
            // Exhaustive over the Latin-1 range plus the surrogate boundaries: whatever the writer accepts, the reader reads back.
            for (cp in 0..0x2FF) {
                val v = "a" + String(Character.toChars(cp)) + "b"
                val written = runCatching { write(v) }
                if (written.isSuccess) roundTrip(v) shouldBe v
            }
        }

        // OCCT's reader ends a string at an apostrophe followed by blanks and `)` or `,` (ADR-0233).
        "an apostrophe before a delimiter is written as \\X\\27" {
            val expected =
                mapOf(
                    "a')" to "a\\X\\27)",
                    "a',b" to "a\\X\\27,b",
                    "a'   )" to "a\\X\\27   )",
                    "a'')" to "a''\\X\\27)",
                    "')" to "\\X\\27)",
                    "'," to "\\X\\27,",
                    "\\')" to "\\\\\\X\\27)",
                    "\u00C4'),\u03A9'\\,\uD83D\uDE00" to
                        "\\X\\C4\\X\\27),\\X2\\03A9\\X0\\''\\\\,\\X4\\0001F600\\X0\\",
                )
            for ((value, literal) in expected) {
                write(value) shouldContain "#1=FOO('$literal');"
                roundTrip(value) shouldBe value
            }
        }

        "every other apostrophe is still doubled" {
            val expected =
                mapOf(
                    "O'Brien" to "O''Brien",
                    "a'" to "a''",
                    "''" to "''''",
                    "a';b" to "a'';b",
                    "a'(b" to "a''(b",
                    "a'\t)" to "a''\\X\\09)",
                    "a'\n)" to "a''\\X\\0A)",
                    "\\X\\27)" to "\\\\X\\\\27)",
                )
            for ((value, literal) in expected) {
                write(value) shouldContain "#1=FOO('$literal');"
                roundTrip(value) shouldBe value
            }
        }

        "random texts round trip and only the affected apostrophes change" {
            val alphabet =
                listOf(
                    "'",
                    " ",
                    ")",
                    ",",
                    ";",
                    "#4=X(",
                    "\\",
                    "\u00E4",
                    "\u03A9",
                    "\uD83D\uDE00",
                    "\t",
                    "\n",
                    "/*",
                    "a",
                )
            val affected = Regex("'(?= *[),])")
            val random = kotlin.random.Random(233)
            repeat(3000) {
                val value = List(random.nextInt(0, 12)) { alphabet.random(random) }.joinToString("")
                val literal = write(value).substringAfter("#1=FOO('").substringBefore("');\nENDSEC")
                Regex(Regex.escape("\\X\\27")).findAll(literal).count() shouldBe affected.findAll(value).count()
                roundTrip(value) shouldBe value
            }
        }

        "header texts follow the same rule" {
            val header = Part21Header("a',b", "t", listOf("S"), author = listOf("x')"), organization = listOf("y' ,"))
            val text = Part21Document(header, emptyList()).render()
            text shouldContain "'a\\X\\27,b'"
            text shouldContain "'x\\X\\27)'"
            text shouldContain "'y\\X\\27 ,'"
            val read = Part21Reader.readRawDocument(text).header
            read.fileName shouldBe "a',b"
            read.author shouldBe listOf("x')")
            read.organization shouldBe listOf("y' ,")
        }

        "a very long run of blanks and apostrophes stays linear".config(timeout = 60.seconds) {
            val value = "' ".repeat(1_000_000)
            roundTrip(value) shouldBe value
            val blanks = "'" + " ".repeat(1_000_000) + ")"
            roundTrip(blanks) shouldBe blanks
        }
    })
